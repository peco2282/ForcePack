package com.convallyria.forcepack.velocity;

import com.convallyria.forcepack.api.ForcePackPlatform;
import com.convallyria.forcepack.api.resourcepack.PackFormatResolver;
import com.convallyria.forcepack.api.resourcepack.ResourcePack;
import com.convallyria.forcepack.api.resourcepack.ResourcePackVersion;
import com.convallyria.forcepack.api.schedule.PlatformScheduler;
import com.convallyria.forcepack.api.utils.ClientVersion;
import com.convallyria.forcepack.api.utils.GeyserUtil;
import com.convallyria.forcepack.api.utils.HashingUtil;
import com.convallyria.forcepack.api.verification.ResourcePackURLData;
import com.convallyria.forcepack.velocity.command.Commands;
import com.convallyria.forcepack.velocity.config.VelocityConfig;
import com.convallyria.forcepack.velocity.fallback.FallbackHandler;
import com.convallyria.forcepack.velocity.fallback.FallbackPlanner;
import com.convallyria.forcepack.velocity.handler.PackHandler;
import com.convallyria.forcepack.velocity.listener.ResourcePackListener;
import com.convallyria.forcepack.velocity.resourcepack.VelocityResourcePack;
import com.convallyria.forcepack.velocity.schedule.VelocityScheduler;
import com.convallyria.forcepack.webserver.ForcePackWebServer;
import com.convallyria.forcepack.webserver.downloader.WebServerDependencyDownloader;
import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bstats.velocity.Metrics;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Plugin(
        id = "forcepack",
        name = "ForcePack",
        version = "1.3.76-SNAPSHOT",
        description = "Force players to use your server resource pack.",
        url = "https://www.convallyria.com",
        dependencies = {
            @Dependency(id = "viaversion", optional = true),
            @Dependency(id = "viabackwards", optional = true),
            @Dependency(id = "viarewind", optional = true)
        },
        authors = {"SamB440"}
)
public class ForcePackVelocity implements ForcePackPlatform {

    public static final String EMPTY_SERVER_NAME = "ForcePack-Empty-Server";
    public static final String GLOBAL_SERVER_NAME = "ForcePack-Global-Server";

    private final ProxyServer server;
    private final Logger logger;
    private final Commands commands;
    private final Path dataDirectory;
    private final Metrics.Factory metricsFactory;
    private final CommandManager commandManager;
    private final VelocityScheduler scheduler;

    private ForcePackWebServer webServer;

    public Optional<ForcePackWebServer> getWebServer() {
        return Optional.ofNullable(webServer);
    }
    public final Set<UUID> temporaryExemptedPlayers = new HashSet<>();

    @Inject
    public ForcePackVelocity(PluginContainer container, ProxyServer server, Logger logger, @DataDirectory Path dataDirectory, Metrics.Factory metricsFactory, CommandManager commandManager) {
        this.server = server;
        this.logger = logger;
        this.commands = new Commands(this, container);
        this.dataDirectory = dataDirectory;
        this.metricsFactory = metricsFactory;
        this.commandManager = commandManager;
        this.scheduler = new VelocityScheduler(this);
    }

    private VelocityConfig config;
    private PackHandler packHandler;
    private FallbackHandler fallbackHandler;
    private final Set<ResourcePack> globalResourcePacks = new LinkedHashSet<>();
    private final Set<ResourcePack> resourcePacks = new LinkedHashSet<>();
    /**
     * Group resource packs are stored as templates and resolved against a server name on demand,
     * so servers registered after loading (e.g. dynamically added by other plugins) are matched as well.
     */
    private final List<GroupPackTemplate> groupPackTemplates = new CopyOnWriteArrayList<>();
    private final Map<String, Set<ResourcePack>> resolvedGroupPacks = new ConcurrentHashMap<>();

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        getLogger().info("Enabling ForcePack (velocity)...");
        GeyserUtil.isGeyserInstalledHere = server.getPluginManager().getPlugin("geyser").isPresent();
        this.reloadConfig();

        final VelocityConfig webServerConfig = getConfig().getConfig("web-server");
        if (webServerConfig != null && webServerConfig.getBoolean("enabled")) {
            try {
                getLogger().info("Enabling web server...");
                getLogger().info("Downloading required dependencies, this might take a while! Subsequent startups will be faster.");
                WebServerDependencyDownloader.download(this, getDataDirectory(), this::log);
                getLogger().info("Finished downloading required dependencies.");
                final String configIp = webServerConfig.getString("server-ip", "localhost");
                final String serverIp = !configIp.equals("localhost") ? configIp : ForcePackWebServer.getIp();
                this.webServer = new ForcePackWebServer(dataDirectory, webServerConfig.getString("protocol", "http://"), serverIp, webServerConfig.getInt("port", 8080), webServerConfig.getBoolean("port-on-url", true));
                getLogger().info("Started web server.");
            } catch (IOException e) {
                getLogger().error("Error starting web server: {}", e.getMessage());
                getLogger().error("It is highly likely you need to open a port or change it in the config. Please see the config for further information.");
                return;
            }
        }

        this.fallbackHandler = new FallbackHandler(this);
        this.packHandler = new PackHandler(this);
        this.loadResourcePacks(null);
        this.registerListeners();
        metricsFactory.make(this, 13678);
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (webServer != null) webServer.shutdown();
    }

    private void createConfig() {
        final Path dirPath = Path.of(dataDirectory + File.separator);
        final File dirFile = dirPath.toFile();
        if (!dirFile.exists()) {
            dirFile.mkdirs();
            try {
                final Path configPath = Path.of(dataDirectory + File.separator + "config.toml");
                Files.copy(this.getClass().getResourceAsStream("/config.toml"), configPath);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    public void reloadConfig() {
        this.createConfig();
        this.config = new VelocityConfig(this);
    }

    private void registerListeners() {
        final EventManager eventManager = server.getEventManager();
        eventManager.register(this, new ResourcePackListener(this));

        if (!getConfig().getBoolean("disable-commands-until-loaded", false)) return;
        eventManager.register(this, CommandExecuteEvent.class, event -> {
            if (event.getCommandSource() instanceof Player) {
                Player player = (Player) event.getCommandSource();
                final String command = event.getCommand();
                if (getConfig().getStringList("exclude-commands").contains(command)) return;
                if (packHandler.isWaiting(player)) {
                    log("Stopping command '%s' because player has not loaded all their resource packs yet.", command);
                    event.setResult(CommandExecuteEvent.CommandResult.denied());
                }
            }
        });
    }

    public void loadResourcePacks(@Nullable Player player) {
        // Clear for reloads
        resourcePacks.clear();
        globalResourcePacks.clear();
        groupPackTemplates.clear();
        resolvedGroupPacks.clear();

        getWebServer().ifPresent(ForcePackWebServer::clearHostedPacks);

        this.checkUnload();
        this.checkGlobal();

        final boolean verifyPacks = getConfig().getBoolean("verify-resource-packs");
        final VelocityConfig groups = getConfig().getConfig("groups");
        if (groups != null) {
            addResourcePacks(player, "groups");
        }

        addResourcePacks(player, "servers");

        if (fallbackHandler != null) fallbackHandler.reload();

        if (!verifyPacks) {
            logger.info("Loaded {} resource packs without verification.", resourcePacks.size() + groupPackTemplates.size());
            return;
        }

        final ConsoleCommandSource consoleSender = this.getServer().getConsoleCommandSource();
        Component loadedMsg = Component.text("Loaded " + (resourcePacks.size() + groupPackTemplates.size()) + " verified resource packs.").color(NamedTextColor.GREEN);
        consoleSender.sendMessage(loadedMsg);
        if (player != null) player.sendMessage(loadedMsg);
    }

    private void addResourcePacks(@Nullable Player player, String rootName) {
        final boolean verifyPacks = getConfig().getBoolean("verify-resource-packs");
        final boolean groups = rootName.equals("groups");
        final String typeName = groups ? "group" : "server";
        VelocityConfig root = groups ? getConfig().getConfig("groups") : getConfig().getConfig("servers");
        for (String name : root.getKeys()) {
            log("Checking %s - %s", typeName, name);
            final VelocityConfig serverConfig = root.getConfig(name);
            final Map<String, VelocityConfig> configs = new LinkedHashMap<>();
            // Add the default fallback
            configs.put("default", serverConfig.getConfig("resourcepack"));
            final VelocityConfig versionConfig = serverConfig.getConfig("version");
            if (versionConfig != null) {
                log("Detected versioned resource packs for %s", name);
                for (String versionId : versionConfig.getKeys()) {
                    configs.put(versionId, versionConfig.getConfig(versionId).getConfig("resourcepack"));
                    log("Added version config %s for %s", versionId, name);
                }
            }

            configs.forEach((id, config) -> {
                if (config == null) {
                    log("Invalid resource pack config found for %s. You probably forgot to rename something!", id);
                    return;
                }

                this.registerResourcePack(serverConfig, config, id, name, typeName, groups, verifyPacks, player);
            });
        }
    }

    private void registerResourcePack(VelocityConfig rootServerConfig, VelocityConfig resourcePack, String id, String name, String typeName, boolean groups, boolean verifyPacks, @Nullable Player player) {
        List<String> urls = resourcePack.getStringList("urls");
        if (urls.isEmpty()) {
           urls = List.of(resourcePack.getString("url", ""));
        }

        List<String> hashes = resourcePack.getStringList("hashes");
        if (hashes.isEmpty()) {
            hashes = List.of(resourcePack.getString("hash", ""));
        }

        final boolean generateHash = resourcePack.getBoolean("generate-hash", false);
        if (!generateHash && urls.size() != hashes.size()) {
            getLogger().error("There are not the same amount of URLs and hashes! Please provide a hash for every resource pack URL! ({}, {})", id, name);
            getLogger().error("Hint: Enabling generate-hash will auto-generate missing hashes");
        }

        for (int i = 0; i < urls.size(); i++) {
            final String url = urls.get(i);
            final String hash = i >= hashes.size() ? null : hashes.get(i);
            this.handleRegister(rootServerConfig, resourcePack, name, id, typeName, url, hash, groups, verifyPacks, player);
        }
    }

    private void handleRegister(VelocityConfig rootServerConfig, VelocityConfig resourcePack, String name, String id, String typeName, String url, @Nullable String hash, boolean groups, boolean verifyPacks, @Nullable Player player) {
        final ConsoleCommandSource consoleSender = this.getServer().getConsoleCommandSource();
        if (url.isEmpty()) {
            logger.error("No URL found for {}. Did you set up the config correctly?", name);
        }

        AtomicInteger sizeInMB = new AtomicInteger();

        url = this.checkLocalHostUrl(url);
        url = FallbackPlanner.expand(url, hash);
        this.checkValidEnding(url);
        this.checkForRehost(url, name);

        ResourcePackURLData data = this.tryGenerateHash(resourcePack, url, hash, sizeInMB);
        if (data != null) hash = data.getUrlHash();

        if (getConfig().getBoolean("enable-mc-164316-fix", false)) {
            url = url + "#" + hash;
        }

        if (verifyPacks) {
            try {
                Consumer<Integer> consumer = (size) -> {
                    getLogger().info("Performing version size check for {} ({})...", name, id);
                    for (ClientVersion clientVersion : ClientVersion.values()) {
                        String sizeStr = clientVersion.getDisplay() + " (" + clientVersion.getMaxSizeMB() + " MB): ";
                        if (clientVersion.getMaxSizeMB() < size) {
                            logger.info("{}Unsupported.", sizeStr);
                        } else {
                            logger.info("{}Supported.", sizeStr);
                        }
                    }

                    sizeInMB.set(size);
                };

                if (data == null) {
                    data = HashingUtil.performPackCheck(url, hash);
                }

                consumer.accept(data.getSize());

                if (hash == null || !hash.equalsIgnoreCase(data.getUrlHash())) {
                    this.getLogger().error("-----------------------------------------------");
                    this.getLogger().error("Your hash does not match the URL file provided!");
                    this.getLogger().error("Target {}: {} ({})", typeName, name, id);
                    this.getLogger().error("The URL hash returned: {}", data.getUrlHash());
                    this.getLogger().error("Your config hash returned: {}", data.getConfigHash());
                    this.getLogger().error("Please provide a correct SHA-1 hash!");
                    this.getLogger().error("-----------------------------------------------");
                    return;
                } else {
                    Component hashMsg = Component.text("Hash verification complete for " + typeName + " " + name + " (" + id + ").").color(NamedTextColor.GREEN);
                    consoleSender.sendMessage(hashMsg);
                    if (player != null) player.sendMessage(hashMsg);
                }
            } catch (Exception e) {
                this.getLogger().error("Please provide a correct SHA-1 hash/url!", e);
            }
        }

        ResourcePackVersion version = null;
        try {
            version = getVersionFromId(id);
        } catch (IllegalArgumentException ignored) {}

        if (groups) {
            // Don't resolve against server.getAllServers() here: servers registered later on
            // (e.g. by VelocityServerHelper) would never receive the pack. Resolve lazily instead.
            final boolean exact = rootServerConfig.getBoolean("exact-match");
            final GroupPackTemplate template = new GroupPackTemplate(name, rootServerConfig.getStringList("servers"), exact, url, hash, sizeInMB.get(), version);
            groupPackTemplates.add(template);
            log("Added resource pack for group %s", name);
            // Log the servers that currently match, for debugging purposes
            for (RegisteredServer registeredServer : server.getAllServers()) {
                final String serverInfoName = registeredServer.getServerInfo().getName();
                if (template.matches(serverInfoName)) {
                    log("Group %s currently matches server %s", name, serverInfoName);
                }
            }
        } else {
            resourcePacks.add(new VelocityResourcePack(this, name, url, hash, sizeInMB.get(), null, version));
        }
    }

    private Set<ResourcePack> getGroupPacksForServer(String serverName) {
        if (groupPackTemplates.isEmpty()) return Collections.emptySet();
        // Internal pseudo-servers are never part of a group
        if (serverName.equals(EMPTY_SERVER_NAME) || serverName.startsWith(GLOBAL_SERVER_NAME)) return Collections.emptySet();
        return resolvedGroupPacks.computeIfAbsent(serverName, name -> {
            final Set<ResourcePack> packs = new LinkedHashSet<>();
            for (GroupPackTemplate template : groupPackTemplates) {
                if (!template.matches(name)) continue;
                final VelocityResourcePack pack = template.create(this, name);
                packs.add(pack);
                log("Resolved resource pack of group %s for server %s (%s)", template.group, name, pack.getUUID().toString());
            }
            return Collections.unmodifiableSet(packs);
        });
    }

    private static final class GroupPackTemplate {
        private final String group;
        private final List<String> servers;
        private final boolean exact;
        private final String url;
        private final String hash;
        private final int sizeInMB;
        private final @Nullable ResourcePackVersion version;

        private GroupPackTemplate(String group, List<String> servers, boolean exact, String url, String hash, int sizeInMB, @Nullable ResourcePackVersion version) {
            this.group = group;
            this.servers = List.copyOf(servers);
            this.exact = exact;
            this.url = url;
            this.hash = hash;
            this.sizeInMB = sizeInMB;
            this.version = version;
        }

        private boolean matches(String serverInfoName) {
            for (String serverName : servers) {
                final boolean matches = exact ?
                        serverInfoName.equals(serverName) :
                        serverInfoName.contains(serverName);
                if (matches) return true;
            }
            return false;
        }

        private VelocityResourcePack create(ForcePackVelocity plugin, String serverInfoName) {
            return new VelocityResourcePack(plugin, serverInfoName, url, hash, sizeInMB, group, version);
        }
    }

    private void checkUnload() {
        final VelocityConfig unloadPack = getConfig().getConfig("unload-pack");
        final boolean enableUnload = unloadPack.getBoolean("enable");
        if (enableUnload) {
            String url = unloadPack.getString("url", "");

            url = this.checkLocalHostUrl(url);
            this.checkValidEnding(url);
            this.checkForRehost(url, "unload-pack");

            String hash = unloadPack.getString("hash");

            ResourcePackURLData data = this.tryGenerateHash(unloadPack, url, hash, new AtomicInteger(0));
            if (data != null) hash = data.getUrlHash();

            final VelocityResourcePack resourcePack = new VelocityResourcePack(this, EMPTY_SERVER_NAME, url, hash, 0, null, null);
            resourcePacks.add(resourcePack);
        }
    }

    private void checkGlobal() {
        final VelocityConfig globalPack = getConfig().getConfig("global-pack");
        if (globalPack == null) return;

        final boolean enableGlobal = globalPack.getBoolean("enable");
        if (!enableGlobal) return;

        final Map<ResourcePackVersion, VelocityConfig> configs = new LinkedHashMap<>();

        final VelocityConfig versionConfig = globalPack.getConfig("version");
        if (versionConfig != null) {
            log("Detected versioned resource packs for global pack");
            for (String versionId : versionConfig.getKeys()) {
                try {
                    configs.put(getVersionFromId(versionId), versionConfig.getConfig(versionId));
                    log("Added version config %s for global pack", versionId);
                } catch (IllegalArgumentException e) {
                    logger.error(e.getMessage());
                }
            }
        }

        // Register the default only if it has data associated with it
        if (globalPack.getString("url") != null || !globalPack.getStringList("urls").isEmpty()) {
            // Add the default fallback
            configs.put(null, globalPack);
            log("Registered default global pack");
        }

        configs.forEach((id, config) -> {
            List<String> urls = config.getStringList("urls");
            if (urls.isEmpty()) {
                urls = List.of(config.getString("url", ""));
            }

            List<String> hashes = config.getStringList("hashes");
            if (hashes.isEmpty()) {
                hashes = List.of(config.getString("hash", ""));
            }

            final boolean generateHash = config.getBoolean("generate-hash", false);
            if (!generateHash && urls.size() != hashes.size()) {
                getLogger().error("[global-pack] There are not the same amount of URLs and hashes! Please provide a hash for every resource pack URL! ({})", id);
                getLogger().error("Hint: Enabling generate-hash will auto-generate missing hashes");
            }

            for (int i = 0; i < urls.size(); i++) {
                final String url = urls.get(i);
                final String hash = i >= hashes.size() ? null : hashes.get(i);
                this.registerGlobalResourcePack(config, id, url, hash);
            }
        });
    }

    private void registerGlobalResourcePack(VelocityConfig globalPack, @Nullable ResourcePackVersion version, String url, String hash) {
        url = this.checkLocalHostUrl(url);
        url = FallbackPlanner.expand(url, hash);
        this.checkValidEnding(url);
        this.checkForRehost(url, "global-pack");

        ResourcePackURLData data = this.tryGenerateHash(globalPack, url, hash, new AtomicInteger(0));
        if (data != null) hash = data.getUrlHash();

        if (getConfig().getBoolean("enable-mc-164316-fix", false)) {
            url = url + "#" + hash;
        }

        final VelocityResourcePack resourcePack = new VelocityResourcePack(this, GLOBAL_SERVER_NAME + "-" + url, url, hash, 0, null, version);
        resourcePacks.add(resourcePack);
        globalResourcePacks.add(resourcePack);
    }

    private String checkLocalHostUrl(String url) {
        if (url.startsWith("forcepack://")) { // Localhost
            final File generatedFilePath = new File(getDataDirectory() + File.separator + url.replace("forcepack://", ""));
            log("Using local resource pack host for " + url + " (" + generatedFilePath + ")");
            if (getWebServer().isEmpty()) {
                getLogger().error("Unable to locally host resource pack '{}' because the web server is not active!", url);
                return url;
            }
            webServer.addHostedPack(generatedFilePath);
            url = webServer.getHostedEndpoint(url);
        }
        return url;
    }

    private void checkValidEnding(String url) {
        if (!isValidEnding(url)) {
            getLogger().error("Your URL has an invalid or unknown format. " +
                    "URLs must have no redirects and use the .zip extension. If you are using Dropbox, change dl=0 to dl=1.");
            getLogger().error("ForcePack will still load in the event this check is incorrect. Please make an issue or pull request if this is so.");
        }
    }

    private void checkForRehost(String url, String section) {
        if (isDefaultHost(url)) {
            getLogger().warn("[{}] You are using a default resource pack provided by the plugin. " +
                    " It's highly recommended you re-host this pack using the webserver or on a CDN such as https://mc-packs.net for faster load times. " +
                    "Leaving this as default potentially sends a lot of requests to my personal web server, which isn't ideal!", section);
            getLogger().warn("ForcePack will still load and function like normally.");
        }

        getBlacklistedSite(url).ifPresent(blacklistedSite -> {
            getLogger().error("Invalid resource pack site used! '{}' cannot be used for hosting resource packs!", blacklistedSite);
        });
    }

    @Nullable
    private ResourcePackURLData tryGenerateHash(VelocityConfig resourcePack, String url, String hash, AtomicInteger sizeInMB) {
        if (resourcePack.getBoolean("generate-hash", false)) {
            getLogger().info("Auto-generating resource pack hash.");
            getLogger().info("Downloading resource pack for hash generation...");
            try {
                ResourcePackURLData data = HashingUtil.performPackCheck(url, hash);
                getLogger().info("Size of resource pack: {} MB", data.getSize());
                sizeInMB.set(data.getSize());
                getLogger().info("Auto-generated resource pack hash: {}", data.getUrlHash());
                return data;
            } catch (Exception e) {
                getLogger().error("Unable to auto-generate resource pack hash, reverting to config setting", e);
            }
        }
        return null;
    }

    public ProxyServer getServer() {
        return server;
    }

    public Logger getLogger() {
        return logger;
    }

    public Path getDataDirectory() {
        return dataDirectory;
    }

    public VelocityConfig getConfig() {
        return config;
    }

    @Override
    public Set<ResourcePack> getResourcePacks() {
        // Include group packs for every currently registered server (including dynamically added ones)
        final Set<ResourcePack> packs = new LinkedHashSet<>();
        for (RegisteredServer registeredServer : server.getAllServers()) {
            packs.addAll(getGroupPacksForServer(registeredServer.getServerInfo().getName()));
        }
        packs.addAll(resourcePacks);
        return Collections.unmodifiableSet(packs);
    }

    @Override
    public PlatformScheduler<?> getScheduler() {
        return scheduler;
    }

    @Override
    public boolean exemptNextResourcePackSend(UUID uuid) {
        return temporaryExemptedPlayers.add(uuid);
    }

    @Override
    public Set<ResourcePack> getPacksForVersion(int protocolVersion) {
        throw new IllegalStateException("Use getPacksByServerAndVersion for Velocity");
    }

    public Optional<Set<ResourcePack>> getPacksByServerAndVersion(final String server, final ProtocolVersion version) {
        final int protocolVersion = version.getProtocol();
        final double packFormat = PackFormatResolver.getPackFormat(protocolVersion);
        // Group packs come first to preserve the previous load order (groups are loaded before servers)
        final Set<ResourcePack> candidates = new LinkedHashSet<>(getGroupPacksForServer(server));
        candidates.addAll(resourcePacks);
        return searchForValidPacks(candidates, server, version, packFormat).or(() -> searchForValidPacks(globalResourcePacks, GLOBAL_SERVER_NAME, version, packFormat));
    }

    private Optional<Set<ResourcePack>> searchForValidPacks(Set<ResourcePack> packs, String serverName, final ProtocolVersion protocolVersion, double packVersion) {
        log("Searching for a resource pack with pack version %f", packVersion);

        Set<ResourcePack> validPacks = new LinkedHashSet<>(packs.size());
        boolean hasVersionOverride = false;
        for (ResourcePack resourcePack : packs.stream().filter(pack -> {
            boolean matches = pack.getServer().equals(serverName) || (serverName.equals(GLOBAL_SERVER_NAME) && pack.getServer().contains(GLOBAL_SERVER_NAME));
            if (!matches) log("Filtering out %s: %s != %s", pack.getUUID().toString(), pack.getServer(), serverName);
            return matches;
        }).collect(Collectors.toList())) {
            final Optional<ResourcePackVersion> version = resourcePack.getVersion();
            log("Trying resource pack %s (%s)", resourcePack.getURL(), version.map(resourcePackVersion -> resourcePackVersion.min() + "-" + resourcePackVersion.max()).orElse("none"));

            final boolean inVersion = version.isEmpty() || version.get().inVersion(packVersion);
            if (!inVersion) continue;

            if (version.isPresent()) {
                hasVersionOverride = true;
            }

            validPacks.add(resourcePack);
            log("Added resource pack %s", resourcePack.getURL());
        }

        if (!validPacks.isEmpty()) {
            log("Found valid resource packs (%d)", validPacks.size());
            // If we found version-specific resource packs, use those instead of the fallback.
            // This must happen before reducing to a single pack below, otherwise the fallback
            // ("all") pack could be chosen over a version-specific override (see issue #120).
            if (hasVersionOverride) {
                validPacks = validPacks.stream().filter(pack -> pack.getVersion().isPresent()).collect(Collectors.toCollection(LinkedHashSet::new));
            }

            // If the player is on a version older than 1.20.3, only one pack can be applied.
            if (protocolVersion.getProtocol() < 765 && validPacks.size() > 1) {
                final ResourcePack chosen = validPacks.iterator().next();
                validPacks = new LinkedHashSet<>();
                validPacks.add(chosen);
            }

            log("Found valid resource packs (filtered to: %d)", validPacks.size());

            for (ResourcePack validPack : validPacks) {
                log("Chosen resource pack %s", validPack.getURL());
            }
            return Optional.of(validPacks);
        }

        log("No valid resource packs found");
        return Optional.empty();
    }

    /**
     * Returns the handler that re-sends failed resource packs from fallback mirrors.
     * It is created before the {@link PackHandler}.
     */
    public FallbackHandler getFallbackHandler() {
        return fallbackHandler;
    }

    /**
     * A loaded resource pack hash and the config section it was defined in
     * ({@code global-pack}, {@code groups.<name>} or {@code servers.<name>}).
     */
    public record LoadedPack(String hash, @Nullable VelocityConfig section) {
    }

    /**
     * Returns every loaded resource pack (excluding the unload pack) with its config section.
     */
    public List<LoadedPack> getLoadedPacks() {
        final List<LoadedPack> packs = new ArrayList<>();
        final VelocityConfig servers = getConfig().getConfig("servers");
        for (ResourcePack pack : resourcePacks) {
            if (EMPTY_SERVER_NAME.equals(pack.getServer())) continue;
            packs.add(new LoadedPack(pack.getHash(), servers == null ? null : servers.getConfig(pack.getServer())));
        }
        final VelocityConfig globalPack = getConfig().getConfig("global-pack");
        for (ResourcePack pack : globalResourcePacks) {
            packs.add(new LoadedPack(pack.getHash(), globalPack));
        }
        final VelocityConfig groups = getConfig().getConfig("groups");
        for (GroupPackTemplate template : groupPackTemplates) {
            packs.add(new LoadedPack(template.hash, groups == null ? null : groups.getConfig(template.group)));
        }
        packs.removeIf(pack -> pack.hash() == null || pack.hash().isEmpty());
        return packs;
    }

    public PackHandler getPackHandler() {
        return packHandler;
    }

    private MiniMessage miniMessage;

    public MiniMessage getMiniMessage() {
        if (miniMessage != null) return this.miniMessage;
        return this.miniMessage = MiniMessage.miniMessage();
    }

    @Override
    public void log(String info, Object... format) {
        if (this.getConfig().getBoolean("debug")) this.getLogger().info(String.format(info, format));
    }
}
