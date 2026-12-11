package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.velocity.config.VelocityConfig;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable settings of the {@code [fallback]} config section.
 */
public final class FallbackSettings {

    /**
     * Statuses that can never trigger a fallback. A declined pack was refused by the player,
     * so sending it again would only loop.
     */
    public static final Set<String> EXCLUDED_STATUSES = Set.of("DECLINED");

    public static final List<String> DEFAULT_STATUSES = List.of("FAILED_DOWNLOAD", "INVALID_URL");

    private static final FallbackSettings DISABLED = new FallbackSettings(false, Set.copyOf(DEFAULT_STATUSES), List.of(), List.of(), false);

    private final boolean enabled;
    private final Set<String> statuses;
    private final List<String> mirrors;
    private final List<String> commands;
    private final boolean verifyMirrors;

    private FallbackSettings(boolean enabled, Set<String> statuses, List<String> mirrors, List<String> commands, boolean verifyMirrors) {
        this.enabled = enabled;
        this.statuses = statuses;
        this.mirrors = mirrors;
        this.commands = commands;
        this.verifyMirrors = verifyMirrors;
    }

    public static FallbackSettings disabled() {
        return DISABLED;
    }

    /**
     * Creates settings from raw values. Status names are upper-cased and {@link #EXCLUDED_STATUSES} are dropped.
     * Blank mirror templates are ignored.
     */
    public static FallbackSettings of(boolean enabled, Collection<String> statuses, List<String> mirrors, List<String> commands, boolean verifyMirrors) {
        final Set<String> normalised = new LinkedHashSet<>();
        for (String status : statuses) {
            if (status == null) continue;
            final String name = status.trim().toUpperCase(Locale.ROOT);
            if (name.isEmpty() || EXCLUDED_STATUSES.contains(name)) continue;
            normalised.add(name);
        }

        final List<String> cleanMirrors = new ArrayList<>();
        for (String mirror : mirrors) {
            if (mirror == null || mirror.isBlank()) continue;
            cleanMirrors.add(mirror.trim());
        }

        return new FallbackSettings(enabled,
                Collections.unmodifiableSet(normalised),
                Collections.unmodifiableList(cleanMirrors),
                List.copyOf(commands),
                verifyMirrors);
    }

    /**
     * Reads the settings from a {@code [fallback]} section. A missing section means fallback is disabled.
     */
    public static FallbackSettings from(@Nullable VelocityConfig section) {
        return merge(DISABLED, section);
    }

    /**
     * Overrides {@code base} with the keys present in {@code override} (e.g. {@code groups.<name>.fallback}).
     * Keys missing from {@code override} keep the value of {@code base}.
     */
    public static FallbackSettings merge(FallbackSettings base, @Nullable VelocityConfig override) {
        if (override == null) return base;
        return of(override.get("enabled") != null ? override.getBoolean("enabled", base.enabled) : base.enabled,
                override.get("statuses") != null ? override.getStringList("statuses") : base.statuses,
                override.get("mirrors") != null ? override.getStringList("mirrors") : base.mirrors,
                override.get("commands") != null ? override.getStringList("commands") : base.commands,
                override.get("verify-mirrors") != null ? override.getBoolean("verify-mirrors", base.verifyMirrors) : base.verifyMirrors);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Set<String> getStatuses() {
        return statuses;
    }

    public boolean appliesTo(String status) {
        return enabled && statuses.contains(status.toUpperCase(Locale.ROOT));
    }

    public List<String> getMirrors() {
        return mirrors;
    }

    public List<String> getCommands() {
        return commands;
    }

    public boolean isVerifyMirrors() {
        return verifyMirrors;
    }

    @Override
    public String toString() {
        return "FallbackSettings[enabled=" + enabled + ", statuses=" + statuses + ", mirrors=" + mirrors
                + ", commands=" + commands + ", verifyMirrors=" + verifyMirrors + "]";
    }
}
