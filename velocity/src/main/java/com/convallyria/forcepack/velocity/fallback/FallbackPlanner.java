package com.convallyria.forcepack.velocity.fallback;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.List;
import java.util.Optional;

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
