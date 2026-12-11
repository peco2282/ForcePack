package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.api.utils.HashingUtil;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * フォールバック用ミラーが、各パックを正しいハッシュで配信しているかを確認する。
 *
 * <p>{@code verify-mirrors = true} のとき、読み込み時とリロード時に {@link FallbackHandler} から非同期で呼ばれる。
 * 問題が見つかっても例外は投げず、結果を {@link Result} として返すだけにしている（起動を止めないため）。</p>
 */
public final class MirrorVerifier {

    private MirrorVerifier() {
    }

    /**
     * URL の内容をダウンロードし、その SHA-1 ハッシュを返す処理。テストでは差し替えられる。
     */
    @FunctionalInterface
    public interface HashFetcher {

        /**
         * @param url ダウンロードする URL
         * @return 内容の SHA-1 ハッシュ（16 進数）
         * @throws Exception ダウンロードに失敗した場合（403 など）
         */
        String fetch(String url) throws Exception;
    }

    /**
     * 検証の対象：パックのハッシュと、そのパックに適用されるミラーのテンプレート。
     *
     * @param hash    パックの SHA-1 ハッシュ
     * @param mirrors ミラー URL のテンプレート（上書きを反映済みのもの）
     */
    public record Target(String hash, List<String> mirrors) {
    }

    /**
     * ミラー URL 1 つ分の検証結果。
     *
     * @param url        確認した URL（プレースホルダ置換後）
     * @param hash       期待するハッシュ
     * @param actualHash ミラーが返したファイルのハッシュ。ダウンロードできなかった場合は null
     * @param error      ダウンロード時のエラー。成功した場合は null
     */
    public record Result(String url, String hash, @Nullable String actualHash, @Nullable String error) {

        /**
         * @return ダウンロードに成功し、ハッシュが一致したか（大文字・小文字は区別しない）
         */
        public boolean ok() {
            return error == null && actualHash != null && actualHash.equalsIgnoreCase(hash);
        }

        /**
         * @return 失敗した理由（ログ用）
         */
        public String reason() {
            if (error != null) return error;
            return "hash mismatch (mirror served " + actualHash + ")";
        }
    }

    /**
     * HTTP(S) でダウンロードする {@link HashFetcher} を返す。{@code verify-resource-packs} と同じ手段を使う。
     *
     * @return HTTP(S) 用の {@link HashFetcher}
     */
    public static HashFetcher http() {
        return HashingUtil::getHashFromUrl;
    }

    /**
     * すべての対象の、すべてのミラーを確認する。
     * 同じ URL とハッシュの組み合わせは 1 回だけ確認し、ハッシュが空の対象は飛ばす。
     * 1 つのミラーで失敗しても、残りの確認は続ける。
     *
     * @param targets 検証の対象
     * @param fetcher ダウンロードとハッシュ計算を行う処理
     * @return 確認した順の結果
     */
    public static List<Result> verify(Collection<Target> targets, HashFetcher fetcher) {
        final Set<String> seen = new LinkedHashSet<>();
        final List<Result> results = new ArrayList<>();
        for (Target target : targets) {
            final String hash = target.hash();
            if (hash == null || hash.isEmpty()) continue;
            for (String template : target.mirrors()) {
                final String url = FallbackPlanner.expand(template, hash);
                if (!seen.add(url + '\n' + hash.toLowerCase(Locale.ROOT))) continue;
                try {
                    results.add(new Result(url, hash, fetcher.fetch(url), null));
                } catch (Exception e) {
                    results.add(new Result(url, hash, null, e.toString()));
                }
            }
        }
        return results;
    }
}
