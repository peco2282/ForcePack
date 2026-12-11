package com.convallyria.forcepack.velocity.fallback;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 次にどのミラー URL で送り直すかを決める、純粋なロジック。
 *
 * <p>Velocity API に依存しないので、単体テストでそのまま動かせる。
 * 実際の送信やログ出力は {@link FallbackHandler} が行う。</p>
 */
public final class FallbackPlanner {

    private FallbackPlanner() {
    }

    /**
     * 指定した回のフォールバックで送る URL を返す。
     *
     * @param settings     フォールバックの設定
     * @param hash         パックの SHA-1 ハッシュ
     * @param attemptIndex これまでに使ったミラーの数（最初のフォールバックは 0）
     * @param mc164316Fix  ルート設定 {@code enable-mc-164316-fix} の値。true なら URL の末尾に {@code #<hash>} を付ける
     * @return 送る URL。設定が無効、またはミラーを使い切った場合は empty
     */
    public static Optional<String> nextUrl(FallbackSettings settings, String hash, int attemptIndex, boolean mc164316Fix) {
        if (!settings.isEnabled()) return Optional.empty();
        final List<String> mirrors = settings.getMirrors();
        if (attemptIndex < 0 || attemptIndex >= mirrors.size()) return Optional.empty();

        String url = expand(mirrors.get(attemptIndex), hash);
        if (mc164316Fix) {
            url = url + "#" + hash;
        }
        return Optional.of(url);
    }

    /**
     * 受け取ったステータスに対して、ミラーから送り直すかどうかを決める。
     * 送り直す場合は、{@code attempts} から次のミラーを原子的に確保する。
     *
     * @param settings    そのパックに適用される設定（上書きを反映済みのもの）
     * @param status      クライアントが返したステータス名
     * @param hash        パックの SHA-1 ハッシュ
     * @param player      プレイヤーの UUID
     * @param pack        パックの UUID
     * @param attempts    試行回数の記録
     * @param mc164316Fix ルート設定 {@code enable-mc-164316-fix} の値
     * @return 行う送り直し。既存の actions（kick など）に任せるべき場合は empty
     */
    public static Optional<Plan> plan(FallbackSettings settings, String status, String hash, UUID player, UUID pack,
                                      FallbackAttempts attempts, boolean mc164316Fix) {
        if (!settings.appliesTo(status)) return Optional.empty();
        final int total = settings.getMirrors().size();
        if (total == 0) return Optional.empty();

        final int index = attempts.claim(player, pack, total);
        if (index < 0) return Optional.empty();
        return nextUrl(settings, hash, index, mc164316Fix).map(url -> new Plan(url, index + 1, total));
    }

    /**
     * ミラーからの送り直し 1 回分。
     *
     * @param url     送る URL
     * @param attempt 何回目のフォールバックか（1 始まり）
     * @param total   ミラーの数
     */
    public record Plan(String url, int attempt, int total) {
    }

    /**
     * URL テンプレートのハッシュ用プレースホルダを置き換える。
     * リソースパックの URL と同じ規則（{@code {hash}} {@code {HASH}} {@code {hash_lower}} {@code %hash%} {@code %HASH%}）に従う。
     *
     * @param template URL テンプレート
     * @param hash     パックの SHA-1 ハッシュ
     * @return 置き換えた URL。ハッシュが null または空の場合はテンプレートをそのまま返す
     */
    public static String expand(String template, @Nullable String hash) {
        if (hash == null || hash.isEmpty()) return template;
        return template.replace("{hash}", hash)
                .replace("{HASH}", hash.toUpperCase())
                .replace("{hash_lower}", hash.toLowerCase())
                .replace("%hash%", hash)
                .replace("%HASH%", hash.toUpperCase());
    }
}
