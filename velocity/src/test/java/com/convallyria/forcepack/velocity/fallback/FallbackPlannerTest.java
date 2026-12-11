package com.convallyria.forcepack.velocity.fallback;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FallbackPlanner} のプレースホルダ置換と、ミラー URL の選び方のテスト。
 */
class FallbackPlannerTest {

    private static final String HASH = "7c02F87a303ad0717494d5d7ff71d3006fbd9ee0";

    private static FallbackSettings settings(boolean enabled, String... mirrors) {
        return FallbackSettings.of(enabled, FallbackSettings.DEFAULT_STATUSES, List.of(mirrors), List.of(), false);
    }

    @Test
    void expandReplacesEveryPlaceholder() {
        assertEquals("a/" + HASH, FallbackPlanner.expand("a/{hash}", HASH));
        assertEquals("a/" + HASH.toUpperCase(), FallbackPlanner.expand("a/{HASH}", HASH));
        assertEquals("a/" + HASH.toLowerCase(), FallbackPlanner.expand("a/{hash_lower}", HASH));
        assertEquals("a/" + HASH, FallbackPlanner.expand("a/%hash%", HASH));
        assertEquals("a/" + HASH.toUpperCase(), FallbackPlanner.expand("a/%HASH%", HASH));
        assertEquals("https://m/" + HASH + "/" + HASH.toUpperCase() + ".zip",
                FallbackPlanner.expand("https://m/{hash}/%HASH%.zip", HASH));
    }

    @Test
    void expandLeavesTemplateWhenHashMissing() {
        assertEquals("a/{hash}", FallbackPlanner.expand("a/{hash}", null));
        assertEquals("a/{hash}", FallbackPlanner.expand("a/{hash}", ""));
    }

    @Test
    void noMirrorsMeansNoUrl() {
        final FallbackSettings s = settings(true);
        assertFalse(FallbackPlanner.nextUrl(s, HASH, 0, false).isPresent());
    }

    @Test
    void singleMirror() {
        final FallbackSettings s = settings(true, "https://m1/{hash}.zip");
        assertEquals(Optional.of("https://m1/" + HASH + ".zip"), FallbackPlanner.nextUrl(s, HASH, 0, false));
        assertFalse(FallbackPlanner.nextUrl(s, HASH, 1, false).isPresent());
        assertFalse(FallbackPlanner.nextUrl(s, HASH, -1, false).isPresent());
    }

    @Test
    void multipleMirrorsInOrder() {
        final FallbackSettings s = settings(true, "https://m1/{hash}.zip", "https://m2/{hash}.zip");
        assertEquals(Optional.of("https://m1/" + HASH + ".zip"), FallbackPlanner.nextUrl(s, HASH, 0, false));
        assertEquals(Optional.of("https://m2/" + HASH + ".zip"), FallbackPlanner.nextUrl(s, HASH, 1, false));
        assertFalse(FallbackPlanner.nextUrl(s, HASH, 2, false).isPresent());
    }

    @Test
    void mc164316FixAppendsHash() {
        final FallbackSettings s = settings(true, "https://m1/{hash}.zip");
        assertEquals(Optional.of("https://m1/" + HASH + ".zip#" + HASH), FallbackPlanner.nextUrl(s, HASH, 0, true));
        assertEquals(Optional.of("https://m1/" + HASH + ".zip"), FallbackPlanner.nextUrl(s, HASH, 0, false));
    }

    @Test
    void disabledNeverReturnsUrl() {
        final FallbackSettings s = settings(false, "https://m1/{hash}.zip");
        assertFalse(FallbackPlanner.nextUrl(s, HASH, 0, false).isPresent());
        assertFalse(FallbackPlanner.nextUrl(FallbackSettings.disabled(), HASH, 0, false).isPresent());
        assertFalse(FallbackPlanner.nextUrl(FallbackSettings.from(null), HASH, 0, true).isPresent());
    }

    @Test
    void blankMirrorsAreIgnored() {
        final FallbackSettings s = settings(true, " ", "https://m1/{hash}.zip");
        assertEquals(Optional.of("https://m1/" + HASH + ".zip"), FallbackPlanner.nextUrl(s, HASH, 0, false));
        assertTrue(FallbackPlanner.nextUrl(s, HASH, 1, false).isEmpty());
    }
}
