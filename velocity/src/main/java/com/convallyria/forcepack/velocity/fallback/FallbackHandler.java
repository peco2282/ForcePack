package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.api.resourcepack.ResourcePack;
import com.convallyria.forcepack.api.utils.HashingUtil;
import com.convallyria.forcepack.api.verification.ResourcePackURLData;
import com.convallyria.forcepack.velocity.ForcePackVelocity;
import com.convallyria.forcepack.velocity.config.VelocityConfig;
import com.convallyria.forcepack.velocity.resourcepack.VelocityResourcePack;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent;
import com.velocitypowered.api.proxy.Player;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Re-sends a resource pack from a mirror URL when the client fails to download it.
 * The pack ID and hash are kept, so the existing waiting / configuration phase handling carries on unchanged.
 */
public final class FallbackHandler {

    private final ForcePackVelocity plugin;
    private final FallbackAttempts attempts = new FallbackAttempts();
    private volatile FallbackSettings settings = FallbackSettings.disabled();

    public FallbackHandler(final ForcePackVelocity plugin) {
        this.plugin = plugin;
        plugin.getServer().getEventManager().register(plugin, DisconnectEvent.class, event -> clear(event.getPlayer()));
    }

    /**
     * Re-reads the {@code [fallback]} section and its per group / server overrides.
     * Called whenever resource packs are (re)loaded.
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

        if (root.isVerifyMirrors() && !root.getMirrors().isEmpty()) {
            verifyMirrors(root, plugin.getLoadedPackHashes());
        }
    }

    /**
     * Returns the effective settings for a pack whose config section is {@code packRoot}
     * ({@code global-pack}, {@code groups.<name>} or {@code servers.<name>}).
     */
    public FallbackSettings getSettings(@Nullable VelocityConfig packRoot) {
        return FallbackSettings.merge(settings, packRoot == null ? null : packRoot.getConfig("fallback"));
    }

    /**
     * All {@code fallback} sections of the config, keyed by their path: the root one first, then the overrides.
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

    private void verifyMirrors(FallbackSettings settings, Collection<String> hashes) {
        plugin.getServer().getScheduler().buildTask(plugin, () -> {
            int ok = 0;
            int failed = 0;
            for (String hash : hashes) {
                for (String template : settings.getMirrors()) {
                    final String url = FallbackPlanner.expand(template, hash);
                    try {
                        final ResourcePackURLData data = HashingUtil.performPackCheck(url, hash);
                        if (data.getUrlHash() != null && data.getUrlHash().equalsIgnoreCase(hash)) {
                            ok++;
                        } else {
                            failed++;
                            plugin.getLogger().warn("Fallback mirror {} does not serve {} correctly: hash mismatch ({})", url, hash, data.getUrlHash());
                        }
                    } catch (Exception e) {
                        failed++;
                        plugin.getLogger().warn("Fallback mirror {} does not serve {} correctly: {}", url, hash, e.toString());
                    }
                }
            }
            plugin.getLogger().info("Fallback mirror verification finished: {} ok, {} failed.", ok, failed);
        }).schedule();
    }

    /**
     * Tries to re-send the pack from the next mirror.
     *
     * @return true if the pack was re-sent; the caller must then skip the configured actions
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

    public void reset(Player player, UUID packId) {
        attempts.reset(player.getUniqueId(), packId);
    }

    public void clear(Player player) {
        attempts.clear(player.getUniqueId());
    }
}
