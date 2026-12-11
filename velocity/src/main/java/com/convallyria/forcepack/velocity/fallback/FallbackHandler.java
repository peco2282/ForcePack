package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.api.resourcepack.ResourcePack;
import com.convallyria.forcepack.velocity.ForcePackVelocity;
import com.convallyria.forcepack.velocity.config.VelocityConfig;
import com.convallyria.forcepack.velocity.resourcepack.VelocityResourcePack;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent;
import com.velocitypowered.api.proxy.Player;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * リソースパックのダウンロードに失敗したとき、同じパックをミラーの URL から送り直す。
 *
 * <p>パックの UUID とハッシュはそのままで URL だけを差し替えるので、{@code PackHandler} の待機状態や
 * 設定フェーズの保留は変わらずに続く。ミラーを使い切ったときだけ、既存の actions（kick など）に処理を任せる。</p>
 *
 * <p>{@link ForcePackVelocity} が {@code PackHandler} より先に 1 つだけ生成し、
 * {@code ResourcePackListener#onPackStatus} から {@link #tryFallback} が呼ばれる。</p>
 */
public final class FallbackHandler {

    private final ForcePackVelocity plugin;
    private final FallbackAttempts attempts = new FallbackAttempts();
    /** ルートの {@code [fallback]} の設定。{@link #reload()} で作り直す。 */
    private volatile FallbackSettings settings = FallbackSettings.disabled();

    /**
     * ハンドラを作り、切断時に試行回数を消すためのリスナーを登録する。
     *
     * @param plugin プラグイン本体
     */
    public FallbackHandler(final ForcePackVelocity plugin) {
        this.plugin = plugin;
        plugin.getServer().getEventManager().register(plugin, DisconnectEvent.class, event -> clear(event.getPlayer()));
    }

    /**
     * {@code [fallback]} と、グループ・サーバーごとの上書きを読み直す。
     * リソースパックを読み込むたび（起動時とリロード時）に呼ばれる。
     *
     * <p>あわせて、各セクションの {@code statuses} を検証して警告を出し、
     * {@code verify-mirrors} が有効なパックについてはミラーの検証を非同期で始める。</p>
     */
    public void reload() {
        final FallbackSettings root = FallbackSettings.from(plugin.getConfig().getConfig("fallback"));
        this.settings = root;

        final Map<String, VelocityConfig> sections = fallbackSections();
        boolean anyEnabled = false;
        for (Map.Entry<String, VelocityConfig> entry : sections.entrySet()) {
            final String label = entry.getKey();
            final VelocityConfig section = entry.getValue();
            if (section.get("statuses") != null) {
                validateStatuses(label, section.getStringList("statuses"));
            }

            final FallbackSettings effective = label.equals("fallback") ? root : FallbackSettings.merge(root, section);
            if (!effective.isEnabled()) continue;
            anyEnabled = true;
            if (effective.getMirrors().isEmpty()) {
                plugin.getLogger().warn("[{}] fallback is enabled but no mirrors are configured, so failed downloads will not be retried.", label);
            } else {
                plugin.getLogger().info("[{}] resource pack fallback enabled with {} mirror(s) for statuses {}.", label, effective.getMirrors().size(), effective.getStatuses());
            }
        }

        if (!anyEnabled) {
            plugin.log("Resource pack fallback is disabled.");
            return;
        }

        final List<MirrorVerifier.Target> targets = new ArrayList<>();
        for (ForcePackVelocity.LoadedPack pack : plugin.getLoadedPacks()) {
            final FallbackSettings effective = getSettings(pack.section());
            if (effective.isEnabled() && effective.isVerifyMirrors() && !effective.getMirrors().isEmpty()) {
                targets.add(new MirrorVerifier.Target(pack.hash(), effective.getMirrors()));
            }
        }
        if (!targets.isEmpty()) {
            verifyMirrors(targets);
        }
    }

    /**
     * パックに適用される設定を返す。ルートの {@code [fallback]} に、そのパックのセクションの
     * {@code fallback} テーブルを上書きしたもの。
     *
     * @param packRoot パックを定義したセクション（{@code global-pack}・{@code groups.<name>}・{@code servers.<name>}）。
     *                 null の場合はルートの設定をそのまま返す
     * @return そのパックに適用される設定
     */
    public FallbackSettings getSettings(@Nullable VelocityConfig packRoot) {
        return FallbackSettings.merge(settings, packRoot == null ? null : packRoot.getConfig("fallback"));
    }

    /**
     * 設定ファイル中のすべての {@code fallback} セクションを、パスをキーにして返す。
     * ルートのものが先頭で、そのあとに上書き用のセクションが続く。
     */
    private Map<String, VelocityConfig> fallbackSections() {
        final Map<String, VelocityConfig> sections = new LinkedHashMap<>();
        final VelocityConfig config = plugin.getConfig();
        putIfPresent(sections, "fallback", config.getConfig("fallback"));
        final VelocityConfig globalPack = config.getConfig("global-pack");
        if (globalPack != null) putIfPresent(sections, "global-pack.fallback", globalPack.getConfig("fallback"));
        for (String rootName : List.of("groups", "servers")) {
            final VelocityConfig parent = config.getConfig(rootName);
            if (parent == null) continue;
            for (String name : parent.getKeys()) {
                final VelocityConfig child = parent.getConfig(name);
                if (child == null) continue;
                putIfPresent(sections, rootName + "." + name + ".fallback", child.getConfig("fallback"));
            }
        }
        return sections;
    }

    private static void putIfPresent(Map<String, VelocityConfig> sections, String key, @Nullable VelocityConfig section) {
        if (section != null) sections.put(key, section);
    }

    /**
     * {@code statuses} に書かれた値を確認し、{@code DECLINED} や存在しないステータス名があれば警告を出す。
     */
    private void validateStatuses(String label, List<String> configured) {
        final Set<String> known = Arrays.stream(PlayerResourcePackStatusEvent.Status.values())
                .map(Enum::name)
                .collect(Collectors.toSet());
        for (String raw : configured) {
            final String name = raw.trim().toUpperCase(Locale.ROOT);
            if (FallbackSettings.EXCLUDED_STATUSES.contains(name)) {
                plugin.getLogger().warn("[{}] status {} is ignored: a pack the player declined is never re-sent.", label, name);
            } else if (!known.contains(name)) {
                plugin.getLogger().warn("[{}] unknown status '{}'. Valid values: {}", label, raw, known);
            }
        }
    }

    /**
     * ミラーの検証を非同期で行い、問題があれば警告を出す。プロキシの起動やリロードは待たせない。
     */
    private void verifyMirrors(List<MirrorVerifier.Target> targets) {
        plugin.getServer().getScheduler().buildTask(plugin, () -> {
            final List<MirrorVerifier.Result> results = MirrorVerifier.verify(targets, MirrorVerifier.http());
            int failed = 0;
            for (MirrorVerifier.Result result : results) {
                if (result.ok()) continue;
                failed++;
                plugin.getLogger().warn("Fallback mirror {} does not serve {} correctly: {}", result.url(), result.hash(), result.reason());
            }
            plugin.getLogger().info("Fallback mirror verification finished: {} ok, {} failed.", results.size() - failed, failed);
        }).schedule();
    }

    /**
     * 次のミラーからパックを送り直してみる。
     *
     * <p>送り直したときは、debug 設定に関係なく info ログを 1 行出し、{@code commands} を実行する。</p>
     *
     * @param player プレイヤー
     * @param status クライアントが返したステータス
     * @param pack   対象のパック
     * @param root   パックを定義したセクション（上書きの解決に使う）
     * @return 送り直した場合は true。このとき呼び出し側は actions・kick・待機の解除を行ってはいけない
     */
    public boolean tryFallback(Player player, PlayerResourcePackStatusEvent.Status status, ResourcePack pack, @Nullable VelocityConfig root) {
        if (!(pack instanceof VelocityResourcePack)) return false;
        if (!player.isActive()) return false;

        final FallbackSettings settings = getSettings(root);
        final boolean mc164316Fix = plugin.getConfig().getBoolean("enable-mc-164316-fix", false);
        final FallbackPlanner.Plan plan = FallbackPlanner.plan(settings, status.name(), pack.getHash(),
                player.getUniqueId(), pack.getUUID(), attempts, mc164316Fix).orElse(null);
        if (plan == null) {
            if (settings.appliesTo(status.name())) {
                plugin.log("No fallback mirror left for %s (pack %s), running configured actions.", player.getUsername(), pack.getUUID());
            }
            return false;
        }

        plugin.getLogger().info("Fallback {}/{} for {} (pack {}, status {}): {}", plan.attempt(), plan.total(), player.getUsername(), pack.getUUID(), status, plan.url());

        final CommandSource console = plugin.getServer().getConsoleCommandSource();
        for (String cmd : settings.getCommands()) {
            plugin.getServer().getCommandManager().executeAsync(console, cmd
                    .replace("[player]", player.getUsername())
                    .replace("[url]", plan.url())
                    .replace("[attempt]", String.valueOf(plan.attempt()))
                    .replace("[hash]", pack.getHash()));
        }

        ((VelocityResourcePack) pack).setResourcePack(player.getUniqueId(), plan.url());
        return true;
    }

    /**
     * 1 つのパックの試行回数を消す。そのパックの結果が確定したときに呼ぶ。
     *
     * @param player プレイヤー
     * @param packId パックの UUID
     */
    public void reset(Player player, UUID packId) {
        attempts.reset(player.getUniqueId(), packId);
    }

    /**
     * プレイヤーの試行回数をすべて消す。切断時と、新しく送信を始めるとき（サーバー移動など）に呼ぶ。
     *
     * @param player プレイヤー
     */
    public void clear(Player player) {
        attempts.clear(player.getUniqueId());
    }
}
