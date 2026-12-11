package com.convallyria.forcepack.velocity.fallback;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure logic deciding which mirror URL to send next. Has no dependency on the Velocity API.
 */
public final class FallbackPlanner {

    private FallbackPlanner() {
    }

    /**
     * Returns the URL to send for the given fallback attempt, or empty once every mirror has been used.
     *
     * @param settings      the fallback settings
     * @param hash          the SHA-1 hash of the pack
     * @param attemptIndex  how many mirrors have already been used (0 for the first fallback)
     * @param mc164316Fix   the value of {@code enable-mc-164316-fix}; when true, {@code #<hash>} is appended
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
     * Decides whether a pack status should be answered by re-sending the pack from a mirror,
     * and if so claims the next mirror in {@code attempts}.
     *
     * @return the re-send to perform, or empty when the configured actions should run as before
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
     * A re-send from a mirror.
     *
     * @param url     the URL to send
     * @param attempt the fallback attempt, starting at 1
     * @param total   the number of mirrors
     */
    public record Plan(String url, int attempt, int total) {
    }

    /**
     * Replaces the hash placeholders in a URL template, following the same rules as the resource pack URLs.
     * When the hash is null or empty, the template is returned unchanged.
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
