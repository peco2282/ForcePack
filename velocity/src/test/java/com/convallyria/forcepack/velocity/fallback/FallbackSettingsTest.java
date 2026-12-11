package com.convallyria.forcepack.velocity.fallback;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FallbackSettings#of} での値の正規化（ステータス名の大文字化、{@code DECLINED} の除外など）のテスト。
 */
class FallbackSettingsTest {

    @Test
    void missingSectionIsDisabled() {
        final FallbackSettings s = FallbackSettings.from(null);
        assertFalse(s.isEnabled());
        assertFalse(s.appliesTo("FAILED_DOWNLOAD"));
        assertTrue(s.getMirrors().isEmpty());
    }

    @Test
    void disabledNeverApplies() {
        final FallbackSettings s = FallbackSettings.of(false, List.of("FAILED_DOWNLOAD"), List.of("https://m/{hash}.zip"), List.of(), false);
        assertFalse(s.appliesTo("FAILED_DOWNLOAD"));
    }

    @Test
    void declinedIsAlwaysExcluded() {
        final FallbackSettings s = FallbackSettings.of(true, List.of("FAILED_DOWNLOAD", "DECLINED", "declined"), List.of("https://m/{hash}.zip"), List.of(), false);
        assertEquals(Set.of("FAILED_DOWNLOAD"), s.getStatuses());
        assertFalse(s.appliesTo("DECLINED"));
        assertTrue(s.appliesTo("FAILED_DOWNLOAD"));
    }

    @Test
    void statusNamesAreNormalised() {
        final FallbackSettings s = FallbackSettings.of(true, List.of(" failed_download ", "INVALID_URL", ""), List.of(), List.of(), false);
        assertEquals(Set.of("FAILED_DOWNLOAD", "INVALID_URL"), s.getStatuses());
        assertTrue(s.appliesTo("invalid_url"));
        assertFalse(s.appliesTo("DISCARDED"));
    }

    @Test
    void valuesAreKept() {
        final FallbackSettings s = FallbackSettings.of(true, FallbackSettings.DEFAULT_STATUSES,
                List.of("https://a/{hash}.zip", "https://b/{hash}.zip"), List.of("say [player]"), true);
        assertEquals(List.of("https://a/{hash}.zip", "https://b/{hash}.zip"), s.getMirrors());
        assertEquals(List.of("say [player]"), s.getCommands());
        assertTrue(s.isVerifyMirrors());
    }
}
