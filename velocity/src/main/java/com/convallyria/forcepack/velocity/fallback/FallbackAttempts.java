package com.convallyria.forcepack.velocity.fallback;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * プレイヤーごと・パックごとに、使ったミラーの数を記録する。
 *
 * <p>{@code PlayerResourcePackStatusEvent} は複数のスレッドから同時に届くため、スレッドセーフに作ってある。
 * 回数の更新は {@link ConcurrentHashMap#compute} で原子的に行い、同じミラーを二重に使わない。</p>
 */
public final class FallbackAttempts {

    /** プレイヤー → パック → 使ったミラーの数 */
    private final Map<UUID, Map<UUID, Integer>> attempts = new ConcurrentHashMap<>();

    /**
     * パックの次のミラーを原子的に確保する。
     *
     * @param player プレイヤーの UUID
     * @param pack   パックの UUID
     * @param total  使えるミラーの数
     * @return 確保したミラーの番号（0 始まり）。すべて使い切っている場合は -1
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
     * @param player プレイヤーの UUID
     * @param pack   パックの UUID
     * @return そのパックで使ったミラーの数
     */
    public int used(UUID player, UUID pack) {
        final Map<UUID, Integer> packs = attempts.get(player);
        if (packs == null) return 0;
        return packs.getOrDefault(pack, 0);
    }

    /**
     * 1 つのパックの記録を消す。そのパックの結果が確定したとき（成功・最後の失敗など）に呼ぶ。
     *
     * @param player プレイヤーの UUID
     * @param pack   パックの UUID
     */
    public void reset(UUID player, UUID pack) {
        attempts.computeIfPresent(player, (k, packs) -> {
            packs.remove(pack);
            return packs.isEmpty() ? null : packs;
        });
    }

    /**
     * プレイヤーの記録をすべて消す。切断時と、新しく送信を始めるとき（サーバー移動など）に呼ぶ。
     *
     * @param player プレイヤーの UUID
     */
    public void clear(UUID player) {
        attempts.remove(player);
    }

    /**
     * @return 記録が 1 件もないか
     */
    public boolean isEmpty() {
        return attempts.isEmpty();
    }
}
