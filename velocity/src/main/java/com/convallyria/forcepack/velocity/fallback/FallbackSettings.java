package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.velocity.config.VelocityConfig;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * {@code [fallback]} セクションの設定を表す不変の値オブジェクト。
 *
 * <p>ルートの {@code [fallback]} に加えて、{@code global-pack.fallback}・{@code groups.<name>.fallback}・
 * {@code servers.<name>.fallback} による上書きを {@link #merge(FallbackSettings, VelocityConfig)} で合成できる。</p>
 *
 * <p>インスタンスは {@link #of} を通して作られ、ステータス名は大文字にそろえられ、
 * {@link #EXCLUDED_STATUSES} と空のミラーは取り除かれる。</p>
 */
public final class FallbackSettings {

    /**
     * 設定に書かれていてもフォールバックの対象にしないステータス。
     * {@code DECLINED} はプレイヤー自身が拒否したものなので、送り直すと拒否と再送が無限に続いてしまう。
     */
    public static final Set<String> EXCLUDED_STATUSES = Set.of("DECLINED");

    /**
     * {@code statuses} が書かれていないときに使うステータス。
     */
    public static final List<String> DEFAULT_STATUSES = List.of("FAILED_DOWNLOAD", "INVALID_URL");

    /** 無効の設定。セクションがないときに使う。上書きで有効にされたときのために、ステータスは既定値を持たせておく。 */
    private static final FallbackSettings DISABLED = new FallbackSettings(false, Set.copyOf(DEFAULT_STATUSES), List.of(), List.of(), false);

    private final boolean enabled;
    private final Set<String> statuses;
    private final List<String> mirrors;
    private final List<String> commands;
    private final boolean verifyMirrors;

    private FallbackSettings(boolean enabled, Set<String> statuses, List<String> mirrors, List<String> commands, boolean verifyMirrors) {
        this.enabled = enabled;
        this.statuses = statuses;
        this.mirrors = mirrors;
        this.commands = commands;
        this.verifyMirrors = verifyMirrors;
    }

    /**
     * 無効の設定を返す。
     *
     * @return フォールバックを一切行わない設定
     */
    public static FallbackSettings disabled() {
        return DISABLED;
    }

    /**
     * 生の値から設定を作る。
     *
     * <p>ステータス名は前後の空白を除いて大文字にし、空のものと {@link #EXCLUDED_STATUSES} は除く。
     * 空白だけのミラーも除く。</p>
     *
     * @param enabled       フォールバックを有効にするか
     * @param statuses      フォールバックの対象にするステータス名
     * @param mirrors       ミラー URL のテンプレート（上から順に試す）
     * @param commands      送り直すたびに実行するコンソールコマンド
     * @param verifyMirrors 読み込み時にミラーを検証するか
     * @return 作成した設定
     */
    public static FallbackSettings of(boolean enabled, Collection<String> statuses, List<String> mirrors, List<String> commands, boolean verifyMirrors) {
        final Set<String> normalised = new LinkedHashSet<>();
        for (String status : statuses) {
            if (status == null) continue;
            final String name = status.trim().toUpperCase(Locale.ROOT);
            if (name.isEmpty() || EXCLUDED_STATUSES.contains(name)) continue;
            normalised.add(name);
        }

        final List<String> cleanMirrors = new ArrayList<>();
        for (String mirror : mirrors) {
            if (mirror == null || mirror.isBlank()) continue;
            cleanMirrors.add(mirror.trim());
        }

        return new FallbackSettings(enabled,
                Collections.unmodifiableSet(normalised),
                Collections.unmodifiableList(cleanMirrors),
                List.copyOf(commands),
                verifyMirrors);
    }

    /**
     * {@code [fallback]} セクションから設定を読み込む。
     *
     * @param section {@code [fallback]} セクション。null（セクションがない）の場合は無効の設定を返す
     * @return 読み込んだ設定。書かれていないキーは既定値になる
     */
    public static FallbackSettings from(@Nullable VelocityConfig section) {
        return merge(DISABLED, section);
    }

    /**
     * {@code base} を、{@code override} に書かれているキーだけで上書きした設定を返す。
     * {@code override} に書かれていないキーは {@code base} の値をそのまま使う。
     *
     * @param base     元になる設定（通常はルートの {@code [fallback]}）
     * @param override 上書きするセクション（例: {@code groups.<name>.fallback}）。null なら {@code base} をそのまま返す
     * @return 合成した設定
     */
    public static FallbackSettings merge(FallbackSettings base, @Nullable VelocityConfig override) {
        if (override == null) return base;
        return of(override.get("enabled") != null ? override.getBoolean("enabled", base.enabled) : base.enabled,
                override.get("statuses") != null ? override.getStringList("statuses") : base.statuses,
                override.get("mirrors") != null ? override.getStringList("mirrors") : base.mirrors,
                override.get("commands") != null ? override.getStringList("commands") : base.commands,
                override.get("verify-mirrors") != null ? override.getBoolean("verify-mirrors", base.verifyMirrors) : base.verifyMirrors);
    }

    /**
     * @return フォールバックが有効か
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * @return フォールバックの対象にするステータス名（大文字、{@code DECLINED} を含まない）
     */
    public Set<String> getStatuses() {
        return statuses;
    }

    /**
     * 指定したステータスでフォールバックを行うかどうかを返す。
     *
     * @param status ステータス名（大文字・小文字は問わない）
     * @return 有効で、かつ対象のステータスなら true
     */
    public boolean appliesTo(String status) {
        return enabled && statuses.contains(status.toUpperCase(Locale.ROOT));
    }

    /**
     * @return ミラー URL のテンプレート（試す順）
     */
    public List<String> getMirrors() {
        return mirrors;
    }

    /**
     * @return 送り直すたびに実行するコンソールコマンド
     */
    public List<String> getCommands() {
        return commands;
    }

    /**
     * @return 読み込み時にミラーを検証するか
     */
    public boolean isVerifyMirrors() {
        return verifyMirrors;
    }

    @Override
    public String toString() {
        return "FallbackSettings[enabled=" + enabled + ", statuses=" + statuses + ", mirrors=" + mirrors
                + ", commands=" + commands + ", verifyMirrors=" + verifyMirrors + "]";
    }
}
