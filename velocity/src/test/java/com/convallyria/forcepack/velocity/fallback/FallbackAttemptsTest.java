package com.convallyria.forcepack.velocity.fallback;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FallbackAttempts} の試行回数の管理のテスト。複数スレッドから同時に確保しても、同じミラーを二重に使わないことも確認する。
 */
class FallbackAttemptsTest {

    private final UUID player = UUID.randomUUID();
    private final UUID pack = UUID.randomUUID();

    @Test
    void claimsMirrorsInOrderUntilExhausted() {
        final FallbackAttempts attempts = new FallbackAttempts();
        assertEquals(0, attempts.claim(player, pack, 2));
        assertEquals(1, attempts.claim(player, pack, 2));
        assertEquals(-1, attempts.claim(player, pack, 2));
        assertEquals(-1, attempts.claim(player, pack, 2));
        assertEquals(2, attempts.used(player, pack));
    }

    @Test
    void noMirrorsNeverClaims() {
        final FallbackAttempts attempts = new FallbackAttempts();
        assertEquals(-1, attempts.claim(player, pack, 0));
        assertTrue(attempts.isEmpty());
    }

    @Test
    void packsAndPlayersAreIndependent() {
        final FallbackAttempts attempts = new FallbackAttempts();
        final UUID otherPack = UUID.randomUUID();
        final UUID otherPlayer = UUID.randomUUID();
        assertEquals(0, attempts.claim(player, pack, 1));
        assertEquals(0, attempts.claim(player, otherPack, 1));
        assertEquals(0, attempts.claim(otherPlayer, pack, 1));
        assertEquals(-1, attempts.claim(player, pack, 1));
    }

    @Test
    void resetForgetsOnePack() {
        final FallbackAttempts attempts = new FallbackAttempts();
        final UUID otherPack = UUID.randomUUID();
        attempts.claim(player, pack, 1);
        attempts.claim(player, otherPack, 1);
        attempts.reset(player, pack);
        assertEquals(0, attempts.used(player, pack));
        assertEquals(1, attempts.used(player, otherPack));
        attempts.reset(player, otherPack);
        assertTrue(attempts.isEmpty());
    }

    @Test
    void clearForgetsEveryPackOfThePlayer() {
        final FallbackAttempts attempts = new FallbackAttempts();
        attempts.claim(player, pack, 1);
        attempts.claim(player, UUID.randomUUID(), 1);
        attempts.clear(player);
        assertTrue(attempts.isEmpty());
        assertEquals(0, attempts.claim(player, pack, 1));
    }

    @Test
    void concurrentClaimsNeverHandOutTheSameMirrorTwice() throws Exception {
        final int mirrors = 5;
        final int threads = 16;
        for (int round = 0; round < 200; round++) {
            final FallbackAttempts attempts = new FallbackAttempts();
            final ExecutorService pool = Executors.newFixedThreadPool(threads);
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return attempts.claim(player, pack, mirrors);
                }));
            }
            start.countDown();

            final List<Integer> claimed = new ArrayList<>();
            for (Future<Integer> future : futures) {
                final int index = future.get(10, TimeUnit.SECONDS);
                if (index >= 0) claimed.add(index);
            }
            pool.shutdownNow();

            Collections.sort(claimed);
            assertEquals(List.of(0, 1, 2, 3, 4), claimed);
            assertEquals(mirrors, attempts.used(player, pack));
        }
    }
}
