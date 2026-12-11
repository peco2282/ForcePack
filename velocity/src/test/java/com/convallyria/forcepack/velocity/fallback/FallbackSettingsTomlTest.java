package com.convallyria.forcepack.velocity.fallback;

import com.convallyria.forcepack.velocity.config.VelocityConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 実際の TOML を、プラグインが config.toml を読むのと同じ方法で読み込み、
 * {@link FallbackSettings#from} と {@link FallbackSettings#merge}（グループ・サーバーごとの上書き）を確認するテスト。
 */
class FallbackSettingsTomlTest {

    private static VelocityConfig parse(String toml) {
        final CommentedConfig config = TomlFormat.instance().createParser().parse(toml);
        return new VelocityConfig(config, new File("config.toml"));
    }

    private static final String ROOT = String.join("\n",
            "enable-mc-164316-fix = true",
            "[fallback]",
            "    enabled = true",
            "    statuses = [ \"FAILED_DOWNLOAD\", \"INVALID_URL\" ]",
            "    mirrors = [ \"https://root/{hash}.zip\" ]",
            "    verify-mirrors = true",
            "    commands = [ \"say [player]\" ]",
            "[global-pack]",
            "    enable = true",
            "    [global-pack.fallback]",
            "        mirrors = [ \"https://global/{hash}.zip\" ]",
            "[groups]",
            "    [groups.lobby]",
            "        servers = [ \"lobby\" ]",
            "        [groups.lobby.fallback]",
            "            enabled = false",
            "    [groups.survival]",
            "        servers = [ \"survival\" ]",
            "        [groups.survival.fallback]",
            "            statuses = [ \"FAILED_DOWNLOAD\", \"DECLINED\" ]",
            "            mirrors = [ \"https://a/{hash}.zip\", \"https://b/{hash}.zip\" ]",
            "            commands = []",
            "    [groups.plain]",
            "        servers = [ \"plain\" ]",
            "[servers]",
            "    [servers.hub]",
            "        [servers.hub.fallback]",
            "            verify-mirrors = false",
            "");

    @Test
    void readsRootSection() {
        final FallbackSettings s = FallbackSettings.from(parse(ROOT).getConfig("fallback"));
        assertTrue(s.isEnabled());
        assertEquals(Set.of("FAILED_DOWNLOAD", "INVALID_URL"), s.getStatuses());
        assertEquals(List.of("https://root/{hash}.zip"), s.getMirrors());
        assertEquals(List.of("say [player]"), s.getCommands());
        assertTrue(s.isVerifyMirrors());
    }

    @Test
    void missingKeysUseDefaults() {
        final FallbackSettings s = FallbackSettings.from(parse("[fallback]\n    enabled = true\n").getConfig("fallback"));
        assertTrue(s.isEnabled());
        assertEquals(Set.copyOf(FallbackSettings.DEFAULT_STATUSES), s.getStatuses());
        assertTrue(s.getMirrors().isEmpty());
        assertTrue(s.getCommands().isEmpty());
        assertFalse(s.isVerifyMirrors());
    }

    @Test
    void configWithoutFallbackSectionIsDisabled() {
        final VelocityConfig config = parse("debug = false\n[servers]\n    [servers.hub]\n        x = 1\n");
        final FallbackSettings s = FallbackSettings.from(config.getConfig("fallback"));
        assertFalse(s.isEnabled());
        assertFalse(s.appliesTo("FAILED_DOWNLOAD"));
        assertSame(s, FallbackSettings.merge(s, config.getConfig("servers").getConfig("hub").getConfig("fallback")));
    }

    @Test
    void overrideReplacesOnlyTheKeysItSets() {
        final VelocityConfig config = parse(ROOT);
        final FallbackSettings root = FallbackSettings.from(config.getConfig("fallback"));

        final FallbackSettings global = FallbackSettings.merge(root, config.getConfig("global-pack").getConfig("fallback"));
        assertTrue(global.isEnabled());
        assertEquals(List.of("https://global/{hash}.zip"), global.getMirrors());
        assertEquals(root.getStatuses(), global.getStatuses());
        assertEquals(root.getCommands(), global.getCommands());

        final FallbackSettings survival = FallbackSettings.merge(root, config.getConfig("groups").getConfig("survival").getConfig("fallback"));
        assertTrue(survival.isEnabled());
        assertEquals(Set.of("FAILED_DOWNLOAD"), survival.getStatuses(), "DECLINED is dropped from overrides too");
        assertEquals(List.of("https://a/{hash}.zip", "https://b/{hash}.zip"), survival.getMirrors());
        assertTrue(survival.getCommands().isEmpty());
        assertTrue(survival.isVerifyMirrors());

        final FallbackSettings hub = FallbackSettings.merge(root, config.getConfig("servers").getConfig("hub").getConfig("fallback"));
        assertFalse(hub.isVerifyMirrors());
        assertEquals(root.getMirrors(), hub.getMirrors());
    }

    @Test
    void overrideCanDisable() {
        final VelocityConfig config = parse(ROOT);
        final FallbackSettings root = FallbackSettings.from(config.getConfig("fallback"));
        final FallbackSettings lobby = FallbackSettings.merge(root, config.getConfig("groups").getConfig("lobby").getConfig("fallback"));
        assertFalse(lobby.isEnabled());
        assertFalse(lobby.appliesTo("FAILED_DOWNLOAD"));
    }

    @Test
    void overrideCanEnableWhenRootIsMissing() {
        final VelocityConfig config = parse(String.join("\n",
                "[groups]",
                "    [groups.lobby]",
                "        [groups.lobby.fallback]",
                "            enabled = true",
                "            mirrors = [ \"https://m/{hash}.zip\" ]",
                ""));
        final FallbackSettings root = FallbackSettings.from(config.getConfig("fallback"));
        final FallbackSettings lobby = FallbackSettings.merge(root, config.getConfig("groups").getConfig("lobby").getConfig("fallback"));
        assertTrue(lobby.appliesTo("FAILED_DOWNLOAD"));
        assertTrue(lobby.appliesTo("INVALID_URL"));
        assertEquals(List.of("https://m/{hash}.zip"), lobby.getMirrors());
    }

    @Test
    void packWithoutOverrideUsesRoot() {
        final VelocityConfig config = parse(ROOT);
        final FallbackSettings root = FallbackSettings.from(config.getConfig("fallback"));
        assertSame(root, FallbackSettings.merge(root, config.getConfig("groups").getConfig("plain").getConfig("fallback")));
        assertSame(root, FallbackSettings.merge(root, null));
    }

    @Test
    void defaultConfigShipsDisabled() throws Exception {
        final String toml = new String(FallbackSettingsTomlTest.class.getResourceAsStream("/config.toml").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        final FallbackSettings s = FallbackSettings.from(parse(toml).getConfig("fallback"));
        assertFalse(s.isEnabled());
        assertEquals(Set.of("FAILED_DOWNLOAD", "INVALID_URL"), s.getStatuses());
        assertEquals(List.of("https://packs.example.com/{hash}.zip"), s.getMirrors());
    }
}
