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
 * Checks that fallback mirrors serve each pack with the correct SHA-1 hash.
 */
public final class MirrorVerifier {

    private MirrorVerifier() {
    }

    /**
     * Downloads a URL and returns the SHA-1 hash of its content.
     */
    @FunctionalInterface
    public interface HashFetcher {
        String fetch(String url) throws Exception;
    }

    /**
     * A pack hash and the mirror templates that apply to it.
     */
    public record Target(String hash, List<String> mirrors) {
    }

    /**
     * The result of checking one mirror URL.
     *
     * @param actualHash the hash the mirror served, or null if it could not be downloaded
     * @param error      the download error, or null
     */
    public record Result(String url, String hash, @Nullable String actualHash, @Nullable String error) {

        public boolean ok() {
            return error == null && actualHash != null && actualHash.equalsIgnoreCase(hash);
        }

        /**
         * Why the check failed, for the log.
         */
        public String reason() {
            if (error != null) return error;
            return "hash mismatch (mirror served " + actualHash + ")";
        }
    }

    /**
     * Fetches over HTTP(S), the same way {@code verify-resource-packs} does.
     */
    public static HashFetcher http() {
        return HashingUtil::getHashFromUrl;
    }

    /**
     * Checks every mirror of every target. Each (URL, hash) pair is only checked once.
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
