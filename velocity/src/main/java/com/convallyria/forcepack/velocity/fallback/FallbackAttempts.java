package com.convallyria.forcepack.velocity.fallback;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts how many mirrors have been used, per player and per pack. Thread-safe:
 * pack statuses arrive from several event executor threads at once.
 */
public final class FallbackAttempts {

    /** player -> pack -> number of mirrors already used */
    private final Map<UUID, Map<UUID, Integer>> attempts = new ConcurrentHashMap<>();

    /**
     * Atomically claims the next mirror for a pack.
     *
     * @param total the number of mirrors available
     * @return the index of the claimed mirror (0-based), or -1 if every mirror has already been used
     */
    public int claim(UUID player, UUID pack, int total) {
        if (total <= 0) return -1;
        final int[] claimed = {-1};
        attempts.computeIfAbsent(player, k -> new ConcurrentHashMap<>())
                .compute(pack, (k, used) -> {
                    final int n = used == null ? 0 : used;
                    if (n >= total) return used;
                    claimed[0] = n;
                    return n + 1;
                });
        return claimed[0];
    }

    /**
     * @return how many mirrors have been used for the pack
     */
    public int used(UUID player, UUID pack) {
        final Map<UUID, Integer> packs = attempts.get(player);
        if (packs == null) return 0;
        return packs.getOrDefault(pack, 0);
    }

    /**
     * Forgets the attempts of one pack.
     */
    public void reset(UUID player, UUID pack) {
        attempts.computeIfPresent(player, (k, packs) -> {
            packs.remove(pack);
            return packs.isEmpty() ? null : packs;
        });
    }

    /**
     * Forgets every attempt of a player.
     */
    public void clear(UUID player) {
        attempts.remove(player);
    }

    public boolean isEmpty() {
        return attempts.isEmpty();
    }
}
