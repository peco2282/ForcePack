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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Re-sends a resource pack from a mirror URL when the client fails to download it.
 * The pack ID and hash are kept, so the existing waiting / configuration phase handling carries on unchanged.
 */
public final class FallbackHandler {

    private final ForcePackVelocity plugin;
    /** player -> pack -> number of mirrors already used */
    private final Map<UUID, Map<UUID, Integer>> attempts = new ConcurrentHashMap<>();
    private volatile FallbackSettings settings = FallbackSettings.disabled();

    public FallbackHandler(final ForcePackVelocity plugin) {
        this.plugin = plugin;
        plugin.getServer().getEventManager().register(plugin, DisconnectEvent.class, event -> clear(event.getPlayer()));
    }

    /**
     * Re-reads the {@code [fallback]} section. Called whenever resource packs are (re)loaded.
     */
    public void reload() {
        final VelocityConfig section = plugin.getConfig().getConfig("fallback");
        final FallbackSettings loaded = FallbackSettings.from(section);
        this.settings = loaded;
        if (section == null || !loaded.isEnabled()) {
            plugin.log("Resource pack fallback is disabled.");
            return;
        }

        validateStatuses(section.getStringList("statuses"));
        if (loaded.getMirrors().isEmpty()) {
            plugin.getLogger().warn("[fallback] is enabled but no mirrors are configured, so failed downloads will not be retried.");
        } else {
            plugin.getLogger().info("Resource pack fallback enabled with {} mirror(s) for statuses {}.", loaded.getMirrors().size(), loaded.getStatuses());
        }

        if (loaded.isVerifyMirrors() && !loaded.getMirrors().isEmpty()) {
            verifyMirrors(loaded, plugin.getLoadedPackHashes());
        }
    }

    private void validateStatuses(List<String> configured) {
        final Set<String> known = Arrays.stream(PlayerResourcePackStatusEvent.Status.values())
                .map(Enum::name)
                .collect(Collectors.toSet());
        for (String raw : configured) {
            final String name = raw.trim().toUpperCase(Locale.ROOT);
            if (FallbackSettings.EXCLUDED_STATUSES.contains(name)) {
                plugin.getLogger().warn("[fallback] status {} is ignored: a pack the player declined is never re-sent.", name);
            } else if (!known.contains(name)) {
                plugin.getLogger().warn("[fallback] unknown status '{}'. Valid values: {}", raw, known);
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
        final FallbackSettings settings = this.settings;
        if (!settings.appliesTo(status.name())) return false;
        if (!(pack instanceof VelocityResourcePack)) return false;
        if (!player.isActive()) return false;

        final int total = settings.getMirrors().size();
        if (total == 0) return false;

        // Claim the next attempt atomically, so concurrent statuses never send the same mirror twice
        final int[] claimed = {-1};
        attempts.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>())
                .compute(pack.getUUID(), (k, used) -> {
                    final int n = used == null ? 0 : used;
                    if (n >= total) return used;
                    claimed[0] = n;
                    return n + 1;
                });
        if (claimed[0] < 0) {
            plugin.log("All %d fallback mirror(s) used for %s (pack %s), running configured actions.", total, player.getUsername(), pack.getUUID());
            return false;
        }

        final boolean mc164316Fix = plugin.getConfig().getBoolean("enable-mc-164316-fix", false);
        final String url = FallbackPlanner.nextUrl(settings, pack.getHash(), claimed[0], mc164316Fix).orElse(null);
        if (url == null) return false;

        final int attempt = claimed[0] + 1;
        plugin.getLogger().info("Fallback {}/{} for {} (pack {}, status {}): {}", attempt, total, player.getUsername(), pack.getUUID(), status, url);

        final CommandSource console = plugin.getServer().getConsoleCommandSource();
        for (String cmd : settings.getCommands()) {
            plugin.getServer().getCommandManager().executeAsync(console, cmd
                    .replace("[player]", player.getUsername())
                    .replace("[url]", url)
                    .replace("[attempt]", String.valueOf(attempt))
                    .replace("[hash]", pack.getHash()));
        }

        ((VelocityResourcePack) pack).setResourcePack(player.getUniqueId(), url);
        return true;
    }

    public void reset(Player player, UUID packId) {
        attempts.computeIfPresent(player.getUniqueId(), (k, packs) -> {
            packs.remove(packId);
            return packs.isEmpty() ? null : packs;
        });
    }

    public void clear(Player player) {
        attempts.remove(player.getUniqueId());
    }
}
