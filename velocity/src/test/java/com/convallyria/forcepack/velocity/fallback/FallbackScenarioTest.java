package com.convallyria.forcepack.velocity.fallback;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Follows the scenarios of the design document (section 5) through {@link FallbackPlanner#plan}.
 */
class FallbackScenarioTest {

    private static final String HASH_A = "7c02f87a303ad0717494d5d7ff71d3006fbd9ee0";
    private static final String HASH_B = "0123456789abcdef0123456789abcdef01234567";

    private final UUID player = UUID.randomUUID();
    private final UUID packA = UUID.randomUUID();
    private final UUID packB = UUID.randomUUID();
    private final FallbackAttempts attempts = new FallbackAttempts();

    private static FallbackSettings enabled(String... mirrors) {
        return FallbackSettings.of(true, FallbackSettings.DEFAULT_STATUSES, List.of(mirrors), List.of(), false);
    }

    private Optional<FallbackPlanner.Plan> plan(FallbackSettings s, String status, String hash, UUID pack) {
        return FallbackPlanner.plan(s, status, hash, player, pack, attempts, false);
    }

    @Test
    void noFallbackSectionKeepsCurrentBehaviour() { // #1
        final FallbackSettings s = FallbackSettings.from(null);
        for (String status : List.of("ACCEPTED", "DOWNLOADED", "SUCCESSFUL", "FAILED_DOWNLOAD", "INVALID_URL", "DECLINED", "DISCARDED", "FAILED_RELOAD")) {
            assertFalse(plan(s, status, HASH_A, packA).isPresent(), status);
        }
        assertTrue(attempts.isEmpty(), "attempts must not be touched while disabled");
    }

    @Test
    void disabledSectionKeepsCurrentBehaviour() { // #1
        final FallbackSettings s = FallbackSettings.of(false, FallbackSettings.DEFAULT_STATUSES, List.of("https://m/{hash}.zip"), List.of(), false);
        assertFalse(plan(s, "FAILED_DOWNLOAD", HASH_A, packA).isPresent());
        assertTrue(attempts.isEmpty());
    }

    @Test
    void successfulAndIntermediateStatusesNeverUseMirrors() { // #2
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        for (String status : List.of("ACCEPTED", "DOWNLOADED", "SUCCESSFUL")) {
            assertFalse(plan(s, status, HASH_A, packA).isPresent(), status);
        }
        assertTrue(attempts.isEmpty());
    }

    @Test
    void primaryFailsThenFirstMirrorIsSent() { // #3
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        final FallbackPlanner.Plan plan = plan(s, "FAILED_DOWNLOAD", HASH_A, packA).orElseThrow();
        assertEquals("https://m/" + HASH_A + ".zip", plan.url());
        assertEquals(1, plan.attempt());
        assertEquals(1, plan.total());
    }

    @Test
    void everyMirrorFailsThenActionsRun() { // #4, #7
        final FallbackSettings s = enabled("https://m1/{hash}.zip", "https://m2/{hash}.zip");
        assertEquals("https://m1/" + HASH_A + ".zip", plan(s, "FAILED_DOWNLOAD", HASH_A, packA).orElseThrow().url());
        assertEquals("https://m2/" + HASH_A + ".zip", plan(s, "FAILED_DOWNLOAD", HASH_A, packA).orElseThrow().url());
        assertFalse(plan(s, "FAILED_DOWNLOAD", HASH_A, packA).isPresent(), "mirrors exhausted: configured actions must run");
    }

    @Test
    void twoFailingPacksAreCountedSeparately() { // #5
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        assertEquals("https://m/" + HASH_A + ".zip", plan(s, "FAILED_DOWNLOAD", HASH_A, packA).orElseThrow().url());
        assertEquals("https://m/" + HASH_B + ".zip", plan(s, "FAILED_DOWNLOAD", HASH_B, packB).orElseThrow().url());
    }

    @Test
    void onlyTheFailingPackIsResent() { // #6
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        assertFalse(plan(s, "SUCCESSFUL", HASH_A, packA).isPresent());
        attempts.reset(player, packA);
        assertTrue(plan(s, "FAILED_DOWNLOAD", HASH_B, packB).isPresent());
        assertEquals(0, attempts.used(player, packA));
        assertEquals(1, attempts.used(player, packB));
    }

    @Test
    void reconnectStartsAgainFromPrimary() { // #8
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        assertTrue(plan(s, "FAILED_DOWNLOAD", HASH_A, packA).isPresent());
        assertFalse(plan(s, "FAILED_DOWNLOAD", HASH_A, packA).isPresent());
        attempts.clear(player); // DisconnectEvent / new send on server switch
        assertTrue(plan(s, "FAILED_DOWNLOAD", HASH_A, packA).isPresent());
    }

    @Test
    void declinedIsNeverResent() { // #9
        final FallbackSettings s = FallbackSettings.of(true, List.of("FAILED_DOWNLOAD", "DECLINED"), List.of("https://m/{hash}.zip"), List.of(), false);
        assertFalse(plan(s, "DECLINED", HASH_A, packA).isPresent());
        assertTrue(attempts.isEmpty());
    }

    @Test
    void invalidUrlIsResentByDefault() {
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        assertTrue(plan(s, "INVALID_URL", HASH_A, packA).isPresent());
    }

    @Test
    void statusesNotConfiguredAreIgnored() { // #14 (DISCARDED is left to the actions)
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        assertFalse(plan(s, "DISCARDED", HASH_A, packA).isPresent());
        assertFalse(plan(s, "FAILED_RELOAD", HASH_A, packA).isPresent());
    }

    @Test
    void mc164316FixFollowsRootSetting() { // #12
        final FallbackSettings s = enabled("https://m/{hash}.zip");
        assertEquals("https://m/" + HASH_A + ".zip#" + HASH_A,
                FallbackPlanner.plan(s, "FAILED_DOWNLOAD", HASH_A, player, packA, attempts, true).orElseThrow().url());
        assertEquals("https://m/" + HASH_B + ".zip",
                FallbackPlanner.plan(s, "FAILED_DOWNLOAD", HASH_B, player, packB, attempts, false).orElseThrow().url());
    }

    @Test
    void enabledWithoutMirrorsNeverResends() {
        final FallbackSettings s = enabled();
        assertFalse(plan(s, "FAILED_DOWNLOAD", HASH_A, packA).isPresent());
        assertTrue(attempts.isEmpty());
    }
}
