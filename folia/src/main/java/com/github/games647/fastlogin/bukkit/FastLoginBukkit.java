/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.core.message.ChangePremiumMessage;
import com.github.games647.fastlogin.core.message.DeletePremiumMessage;
import com.github.games647.fastlogin.core.shared.PendingRelayStore;
import com.github.games647.fastlogin.core.shared.ProxyForwardedUuid;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.geyser.GeyserImpl;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;

import com.comphenix.protocol.ProtocolLibrary;
import com.github.games647.fastlogin.bukkit.compat.AuthMePremiumIntegrator;
import com.github.games647.fastlogin.bukkit.compat.AuthMeVersionDetector;
import com.github.games647.fastlogin.bukkit.command.FlpCommand;
import com.github.games647.fastlogin.bukkit.listener.ConnectionListener;
import com.github.games647.fastlogin.bukkit.listener.FloodgatePreLoginListener;
import com.github.games647.fastlogin.bukkit.listener.protocollib.ProtocolLibListener;
import com.github.games647.fastlogin.bukkit.listener.protocolsupport.ProtocolSupportListener;
import com.github.games647.fastlogin.bukkit.listener.UpdateNotifyListener;
import com.github.games647.fastlogin.core.CommonUtil;
import com.github.games647.fastlogin.core.PremiumStatus;
import com.github.games647.fastlogin.core.UpdateChecker;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.hooks.bedrock.BedrockService;
import com.github.games647.fastlogin.core.hooks.bedrock.FloodgateService;
import com.github.games647.fastlogin.core.hooks.bedrock.GeyserService;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.core.shared.PlatformPlugin;

/**
 * Folia-adapted version of FastLoginBukkit.
 *
 * Uses FoliaScheduler (regionized schedulers) instead of BukkitScheduler.
 * Folia is based on Paper, so Paper-specific features (PaperCacheListener)
 * are always enabled.
 */
public class FastLoginBukkit extends JavaPlugin implements PlatformPlugin<CommandSender> {

    private final ConcurrentMap<String, BukkitLoginSession> loginSession = CommonUtil.buildCache(
            Duration.ofMinutes(1), -1
    );

    private final Map<UUID, PremiumStatus> premiumPlayers = new ConcurrentHashMap<>();
    /** Claim nonces already admitted in the current freshness window. */
    private static final com.github.games647.fastlogin.protocol.IdentityClaimReplayCache
            IDENTITY_CLAIM_REPLAY_CACHE =
            new com.github.games647.fastlogin.protocol.IdentityClaimReplayCache(
                    com.github.games647.fastlogin.protocol.IdentityClaimReplayCache.DEFAULT_CAPACITY,
                    com.github.games647.fastlogin.protocol.IdentityClaim.MAX_AGE_MILLIS
                            + com.github.games647.fastlogin.protocol.IdentityClaim.MAX_CLOCK_SKEW_MILLIS);
    private final LegacyAdmissions legacyAdmissions = new LegacyAdmissions();
    // Paper retains the socket object through join. Spigot consumes its name within PlayerLoginEvent.
    private final Cache<InetSocketAddress, String> pendingKicks = CacheBuilder.newBuilder()
            .weakKeys().maximumSize(10000).expireAfterWrite(2, TimeUnit.MINUTES).build();
    private final Cache<String, String> pendingKicksByName = CacheBuilder.newBuilder()
            .maximumSize(10000).expireAfterWrite(2, TimeUnit.MINUTES).build();
    private final Map<UUID, FloodgateState> playerFloodgateState = new ConcurrentHashMap<>();

    /**
     * Signed forwarding checks cached premium properties against the pre-login UUID.
     * With premiumUuid disabled, Paper can reuse a premium profile for an offline player
     * with the same name and UUID. Legacy forwarding uses its connection snapshot instead.
     */
    // Weak keys compare socket objects by identity, including when a reconnect reuses a port.
    private final Cache<InetSocketAddress, UUID> preLoginAttestations = CacheBuilder.newBuilder()
            .weakKeys().maximumSize(10000).expireAfterWrite(2, TimeUnit.MINUTES).build();
    private final ProxyBedrockPreLogin proxyBedrockPreLogin = new ProxyBedrockPreLogin(this);

    public ProxyBedrockPreLogin getProxyBedrockPreLogin() {
        return proxyBedrockPreLogin;
    }

    public boolean hasBackendFloodgate() {
        return getFloodgateService() != null;
    }

    /**
     * How long an administrator's {@code /flp cracked} keeps suppressing premium marking for the
     * affected player, see {@link #crackedOverrides}.
     */
    private static final long CRACKED_OVERRIDE_TTL_MILLIS = 30_000L;

    /**
     * Names an administrator explicitly switched to cracked, with the instant it happened.
     *
     * <p>A login that was already in flight keeps a premium marking running on an async task; that
     * task can reach {@link #applyPremiumAtConfigure} <em>after</em> {@code /flp cracked} deleted
     * the record, and would then re-create it — with the Mojang UUID and no password, leaving the
     * player unable to log in or to register. The command therefore wins for a short window, which
     * only has to outlive a single login.
     */
    private final ConcurrentMap<String, Long> crackedOverrides = new ConcurrentHashMap<>();
    private final Logger logger;

    private void debugLog(String message, Object... arguments) {
        if (core.isDebug()) {
            logger.info(message, arguments);
        }
    }

    private volatile boolean serverStarted;
    private BungeeManager bungeeManager;
    private final FoliaScheduler scheduler;

    // the pending-relay retry chains are self-re-chaining virtual
    // threads the platform scheduler cannot cancel — they must stop themselves
    // when the plugin disables (a reload would otherwise accumulate chains of
    // dead plugin instances)
    private final AtomicBoolean relayChainsRunning = new AtomicBoolean(true);

    // give up relaying after ~5 minutes (1s interval) and keep the
    // entry queued instead of retrying forever
    private static final int MAX_RELAY_ATTEMPTS = 300;
    private FastLoginCore<Player, CommandSender, FastLoginBukkit> core;
    private FloodgateService floodgateService;
    private GeyserService geyserService;

    private PremiumPlaceholder premiumPlaceholder;
    private SkinsRestorerCompat skinsRestorerCompat;

    private volatile AuthMeIntegration authMe;

    // Durable queue for proxy relay messages that could not be sent because
    // no player was online to serve as the plugin-message carrier.
    private PendingRelayStore pendingRelayStore;

    public PendingRelayStore getPendingRelayStore() {
        return pendingRelayStore;
    }

    public FastLoginBukkit() {
        this.logger = CommonUtil.initializeLoggerService(getLogger());
        this.scheduler = new FoliaScheduler(this, logger);
    }

    @Override
    public void onEnable() {
        BackendAuthCore providers = new BackendAuthCore(this);
        core = providers;
        core.load();

        if (getServer().getOnlineMode()) {
            logger.error("Server has to be in offline mode");
            setEnabled(false);
            return;
        }

        if (!initializeFloodgate()) {
            setEnabled(false);
            // setEnabled(false) invokes onDisable synchronously —
            // without this return the rest of onEnable would keep initializing
            // listeners/commands on a plugin Bukkit considers disabled
            return;
        }

        bungeeManager = new BungeeManager(this);
        bungeeManager.initialize();

        // Restore the durable relay queue after a restart and resume delivery.
        pendingRelayStore = new PendingRelayStore(getPluginFolder(), logger);
        if (pendingRelayStore.load()) {
            if (bungeeManager.isEnabled()) {
                logger.info("Restored {} pending toggle(s), {} pending delete(s) and {} pending"
                        + " premium notice(s) from disk; resuming relay",
                    pendingRelayStore.toggles().size(), pendingRelayStore.deletes().size(),
                    pendingRelayStore.premiumNotices().size());
                pendingRelayStore.toggles().keySet().forEach(this::scheduleToggleRelay);
                pendingRelayStore.deletes().forEach(this::scheduleDeleteRelay);
            } else {
                logger.warn("Discarding {} pending relay(s): proxy support is disabled",
                    pendingRelayStore.toggles().size() + pendingRelayStore.deletes().size()
                        + pendingRelayStore.premiumNotices().size());
                pendingRelayStore.clearAll();
            }
        }

        PluginManager pluginManager = getServer().getPluginManager();
        if (!bungeeManager.isEnabled()) {
            if (!core.setupDatabase()) {
                setEnabled(false);
                return;
            }
        }

        // Preserve the startup window for dependent plugins to self-register. Packet
        // listeners must capture the selected hook before the admission gate opens.
        Runnable selectProvider = () -> {
            if (providers.select(pluginManager, bungeeManager.isEnabled())
                    && (bungeeManager.isEnabled() || registerPacketListener(pluginManager))) {
                markInitialized();
            }
        };
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> selectProvider.run(), 5L);

        ConnectionListener connectionListener = new ConnectionListener(this);
        pluginManager.registerEvents(connectionListener, this);

        // PlayerLoginEvent is Spigot-only: any listener disables Paper's configure API
        // through HorriblePlayerLoginEventHack. Folia is Paper-based, even without a proxy.
        // Startup is checked in async pre-login; pending login/kick delivery remains at join time.
        org.bukkit.event.player.PlayerLoginEvent.getHandlerList().unregister(connectionListener);
        logger.info("Unregistered PlayerLoginEvent listener to avoid HorriblePlayerLoginEventHack");

        registerPaperConfigureListener();

        // Capture proxy Bedrock declarations before the optional backend Floodgate
        // compatibility listener, so backend policy cannot override declared policy.
        registerBedrockListeners(pluginManager);

        // Folia startup/admission checks run here instead of PlayerLoginEvent.
        // Folia is based on Paper - register PaperCacheListener to set skin during
        // AsyncPlayerPreLoginEvent before profile.complete(true) pulls from filledProfileCache.
        // forwardSkin is checked inside the listener — when false, skin setting is skipped.
        pluginManager.registerEvents(
                new com.github.games647.fastlogin.bukkit.listener.PaperCacheListener(this), this);

        // intentionally not mirrored from the bukkit module: that change adds a
        // pre-login pre-create fallback for platforms WITHOUT a configuration phase (Spigot).
        // Folia is Paper-based and therefore always has the configuration phase, where
        // applyPremiumAtConfigure() already pre-creates the AuthMe record before AuthMe's join
        // handler can open its dialog - the fallback would be dead code here.

        registerCommands();

        if (pluginManager.isPluginEnabled("PlaceholderAPI")) {
            premiumPlaceholder = new PremiumPlaceholder(this);
            premiumPlaceholder.register();
        }

        skinsRestorerCompat = new SkinsRestorerCompat(this);

        scheduleUpdateCheck();

        // The Folia module does not package or start the web panel. The premium
        // toggle listeners it needs are not region-thread safe. Do not stay
        // silent though: tell admins the web.* config keys have no effect here.
        if (core != null && core.getConfig() != null
                && core.getConfig().getBoolean("web.enabled", false)) {
            logger.warn("web.enabled=true has no effect on Folia - the web "
                    + "management panel is not available on this platform yet");
        }
    }

    private void registerCommands() {
        Optional.ofNullable(getCommand("flp")).ifPresent(c -> {
            FlpCommand flpCommand = new FlpCommand(this);
            c.setExecutor(flpCommand);
            c.setTabCompleter(flpCommand);
            logger.info("Registered /flp command (FlpCommand executor)");
        });
        if (getCommand("flp") == null) {
            logger.warn("Command /flp is not registered — plugin.yml 'commands: flp' missing "
                + "or the plugin was disabled before command registration");
        }
    }

    private void scheduleUpdateCheck() {
        UpdateChecker checker = core.getUpdateChecker();
        if (checker == null) {
            return;
        }

        // hours -> seconds (this API takes a TimeUnit, unlike the
        // bukkit tick-based one)
        long intervalSeconds = core.getUpdateCheckInterval() * 60L * 60L;

        // initial check after 3 seconds
        Bukkit.getAsyncScheduler().runDelayed(this, task -> {
            if (checker.checkForUpdates()) {
                String msg = core.getMessage("update-available");
                if (msg != null) {
                    logger.warn(msg.replace("%new%", checker.getLatestVersion())
                            .replace("%current%", checker.getCurrentVersion()));
                }
            }

            // schedule periodic re-check
            Bukkit.getAsyncScheduler().runAtFixedRate(this, t -> {
                if (checker.checkForUpdates()) {
                    String m = core.getMessage("update-available");
                    if (m != null) {
                        logger.warn(m.replace("%new%", checker.getLatestVersion())
                                .replace("%current%", checker.getCurrentVersion()));
                    }
                }
            }, intervalSeconds, intervalSeconds, java.util.concurrent.TimeUnit.SECONDS);
        }, 60L, java.util.concurrent.TimeUnit.SECONDS);

        getServer().getPluginManager().registerEvents(new UpdateNotifyListener(this), this);
    }

    private boolean registerPacketListener(PluginManager pluginManager) {
        AntiBotService antiBotService = core.getAntiBotService();
        if (pluginManager.isPluginEnabled("ProtocolSupport")) {
            pluginManager.registerEvents(new ProtocolSupportListener(this, antiBotService), this);
        } else if (pluginManager.isPluginEnabled("ProtocolLib")) {
            ProtocolLibListener.register(this, antiBotService, core.getConfig().getBoolean("verifyClientKeys"));
        } else {
            logger.warn("Either ProtocolLib or ProtocolSupport have to be installed if you don't use BungeeCord");
            return false;
        }
        return true;
    }

    void startAuthMe() {
        AuthMeVersionDetector version = new AuthMeVersionDetector();
        AuthMeIntegration integration = new AuthMeIntegration(this, version,
                new AuthMePremiumIntegrator(this, version));
        integration.start();
        authMe = integration;
        if (bungeeManager.isEnabled()) {
            pendingRelayStore.premiumNotices().keySet().forEach(this::schedulePremiumRelay);
        }
    }

    void nextGlobalTick(Runnable action) {
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> action.run(), 1L);
    }

    public void reassertAuthMeTakeover(String reason) {
        AuthMeIntegration selected = authMe;
        if (selected != null) {
            selected.reassert(reason);
        }
    }

    public boolean prepareVerifiedAccount(String name, BukkitLoginSession session) {
        AuthMeIntegration selected = authMe;
        return selected == null || selected.prepareStandalone(name, session);
    }

    public void prepareCrackedAccount(String name, boolean known) {
        AuthMeIntegration selected = authMe;
        if (selected != null) {
            selected.accounts.ensureNotPremium(name, known);
        }
    }

    public void clearPremiumAccount(String name) {
        AuthMeIntegration selected = authMe;
        if (selected != null) {
            selected.accounts.clearPlayerPremium(name);
        }
    }

    public boolean markConfirmedAccount(Player player, UUID uuid) {
        AuthMeIntegration selected = authMe;
        return selected != null && selected.markAfterLogin(player, uuid);
    }

    private boolean initializeFloodgate() {
        // a plugin being present is not the same as being enabled —
        // a disabled (or not yet initialized) Geyser/floodgate leaves
        // getInstance() null and would NPE here, taking the whole plugin down.
        // Check the enabled state and degrade gracefully instead.
        if (getServer().getPluginManager().isPluginEnabled("Geyser-Spigot")) {
            GeyserImpl geyser = GeyserImpl.getInstance();
            if (geyser != null) {
                geyserService = new GeyserService(geyser, core);
            } else {
                logger.warn("Geyser-Spigot is enabled but GeyserImpl is not initialized"
                        + " — skipping Geyser service integration");
            }
        }

        if (getServer().getPluginManager().isPluginEnabled("floodgate")) {
            FloodgateApi floodgateApi = FloodgateApi.getInstance();
            if (floodgateApi == null) {
                logger.warn("floodgate is enabled but FloodgateApi is not initialized"
                        + " — skipping Floodgate service integration");
                return true;
            }
            floodgateService = new FloodgateService(floodgateApi, core);

            // Check Floodgate config values and return
            return floodgateService.isValidFloodgateConfigString("autoLoginFloodgate")
                    && floodgateService.isValidFloodgateConfigString("allowFloodgateNameConflict");
        }

        return true;
    }

    @Override
    public void onDisable() {
        stopAuthentication();
        loginSession.clear();
        premiumPlayers.clear();
        playerFloodgateState.clear();
        pendingKicks.invalidateAll();
        pendingKicksByName.invalidateAll();
        preLoginAttestations.invalidateAll();

        // stop scheduling before closing shared resources
        scheduler.shutdown();
        // stop the self-chaining relay retry tasks
        relayChainsRunning.set(false);
        // in-flight storage tasks may still be writing — let them finish
        // before core.close() shuts the database pool down underneath them
        if (core != null && scheduler.awaitQuiescence(Duration.ofSeconds(10))) {
            core.close();
        } else if (core != null) {
            // A worker may itself be waiting for the server thread. Let disable return first.
            FastLoginCore<?, ?, ?> closing = core;
            Thread drain = new Thread(() -> {
                while (!scheduler.awaitQuiescence(Duration.ofMinutes(1))) {
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                closing.close();
            }, "FastLoginPlus-StorageClose");
            drain.setDaemon(true);
            drain.start();
        }

        if (bungeeManager != null) {
            bungeeManager.cleanup();
        }

        if (premiumPlaceholder != null && getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                premiumPlaceholder.unregister();
            } catch (Exception | NoSuchMethodError exception) {
                logger.error("Failed to unregister placeholder", exception);
            }
        }

        if (getServer().getPluginManager().isPluginEnabled("ProtocolLib")) {
            ProtocolLibrary.getProtocolManager().getAsynchronousManager().unregisterAsyncHandlers(this);
        }
    }

    public FastLoginCore<Player, CommandSender, FastLoginBukkit> getCore() {
        return core;
    }

    /**
     * Whether FLP has taken over AuthMe's packet verification. Standalone startup enables
     * premium; proxy startup preserves the stored flag until a trusted policy arrives.
     *
     * @return true if the AuthMe 6.0 takeover succeeded at startup
     */
    public boolean isPremiumTakeoverActive() {
        AuthMeIntegration selected = authMe;
        return selected != null && selected.ownsCommands();
    }

    public ConcurrentMap<String, BukkitLoginSession> getLoginSessions() {
        return loginSession;
    }

    public BukkitLoginSession getSession(InetSocketAddress address) {
        String id = getSessionId(address);
        return loginSession.get(id);
    }

    public String getSessionId(InetSocketAddress address) {
        return address.getAddress().getHostAddress() + ':' + address.getPort();
    }

    public void putSession(InetSocketAddress address, BukkitLoginSession session) {
        String id = getSessionId(address);
        loginSession.put(id, session);
    }

    public void removeSession(InetSocketAddress address) {
        String id = getSessionId(address);
        loginSession.remove(id);
    }

    public Map<UUID, PremiumStatus> getPremiumPlayers() {
        return premiumPlayers;
    }

    public Map<UUID, FloodgateState> getPlayerFloodgateState() {
        return playerFloodgateState;
    }

    public @NotNull PremiumStatus getStatus(@NotNull UUID onlinePlayer) {
        return premiumPlayers.getOrDefault(onlinePlayer, PremiumStatus.UNKNOWN);
    }

    public boolean isServerFullyStarted() {
        return serverStarted;
    }

    void stopAuthentication() {
        serverStarted = false;
        authMe = null;
    }

    private void markInitialized() {
        this.serverStarted = true;
    }

    public BungeeManager getBungeeManager() {
        return bungeeManager;
    }

    @Override
    public Path getPluginFolder() {
        return getDataFolder().toPath();
    }

    @Override
    public Logger getLog() {
        return logger;
    }

    @Override
    public FoliaScheduler getScheduler() {
        return scheduler;
    }

    @Override
    public void sendMessage(CommandSender receiver, String message) {
        receiver.sendMessage(message);
    }

    @Override
    public boolean isPluginInstalled(String name) {
        return Bukkit.getServer().getPluginManager().getPlugin(name) != null;
    }

    public FloodgateService getFloodgateService() {
        return floodgateService;
    }

    public GeyserService getGeyserService() {
        return geyserService;
    }

    public SkinsRestorerCompat getSkinsRestorerCompat() {
        return skinsRestorerCompat;
    }

    public AuthMeVersionDetector getAuthMeVersionDetector() {
        AuthMeIntegration selected = authMe;
        return selected == null ? null : selected.version;
    }

    public AuthMePremiumIntegrator getAuthMePremiumIntegrator() {
        AuthMeIntegration selected = authMe;
        return selected == null ? null : selected.accounts;
    }

    @Override
    public BedrockService<?> getBedrockService() {
        if (floodgateService != null) {
            return floodgateService;
        }
        return geyserService;
    }

    void registerBedrockListeners(PluginManager pluginManager) {
        pluginManager.registerEvents(
                new com.github.games647.fastlogin.bukkit.listener.ProxyBedrockPreLoginListener(this), this);
        if (hasBackendFloodgate()) {
            pluginManager.registerEvents(new FloodgatePreLoginListener(this), this);
        }
    }

    private void registerPaperConfigureListener() {
        logger.info("Attempting to register Paper configure listener...");
        try {
            Class<?> rawClass = Class.forName(
                "io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent");
            @SuppressWarnings("unchecked")
            Class<? extends org.bukkit.event.Event> eventClass =
                (Class<? extends org.bukkit.event.Event>) rawClass;
            Bukkit.getPluginManager().registerEvent(
                eventClass,
                new org.bukkit.event.Listener() { },
                EventPriority.LOWEST,
                (listener, event) -> onPlayerConfigure(event),
                this
            );
            logger.info("Registered Paper configure-phase listener for autoRegister");
        } catch (ClassNotFoundException e) {
            logger.info("Paper configure event not available — skipping");
        } catch (Exception e) {
            logger.warn("Failed to register Paper configure listener", e);
        }
    }

    private boolean handleProxyBedrockConfigure(Object event) {
        try {
            Object connection = event.getClass().getMethod("getConnection").invoke(event);
            Object profile = connection.getClass().getMethod("getProfile").invoke(connection);
            String name = (String) profile.getClass().getMethod("getName").invoke(profile);
            UUID uuid = (UUID) profile.getClass().getMethod("getId").invoke(profile);
            java.net.SocketAddress raw = (java.net.SocketAddress) connection.getClass()
                    .getMethod("getAddress").invoke(connection);
            java.net.SocketAddress client = (java.net.SocketAddress) connection.getClass()
                    .getMethod("getClientAddress").invoke(connection);
            return proxyBedrockPreLogin.configure(profile, name, uuid, raw, client);
        } catch (ReflectiveOperationException failure) {
            debugLog("Could not read proxy Bedrock configure profile (errorType={})",
                    failure.getClass().getSimpleName());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private void onPlayerConfigure(Object event) {
        if (bungeeManager.isEnabled() && handleProxyBedrockConfigure(event)) {
            return;
        }
        if (!runsProxyPremiumPath(bungeeManager.isEnabled(), getConfig().getBoolean("autoRegister"))) {
            return;
        }

        String playerName;
        java.util.UUID connectionUuid;
        java.net.InetSocketAddress address;
        // Retained for AuthMe 6.0.1's dialog session lookup — its pending responses
        // are keyed by a session id resolved from the connection object itself.
        final Object connection;
        // the proxy's verified Mojang UUID, forwarded as a GameProfile property.
        // Null when absent — cracked login, Floodgate, BungeeCord (no injection point) or an
        // older proxy.
        UUID forwardedPremiumUuid = null;
        com.github.games647.fastlogin.protocol.IdentityClaim.Facts identityFacts = null;
        com.github.games647.fastlogin.protocol.IdentityClaim identityDeclaration = null;
        try {
            connection = event.getClass().getMethod("getConnection").invoke(event);
            Object profile = connection.getClass().getMethod("getProfile").invoke(connection);
            playerName = (String) profile.getClass().getMethod("getName").invoke(profile);
            connectionUuid = (java.util.UUID) profile.getClass().getMethod("getId").invoke(profile);
            address = (java.net.InetSocketAddress) connection.getClass()
                .getMethod("getClientAddress").invoke(connection);
            forwardedPremiumUuid = readForwardedPremiumUuid(profile);
            UUID preLoginAttestation = address == null ? null : preLoginAttestations.asMap().remove(address);
            if (bungeeManager.isSignedForwarding()) {
                identityDeclaration = readIdentityDeclaration(profile, playerName, connectionUuid);
            } else {
                LegacyAdmissions.Snapshot admission = legacyAdmissions.consume(address, playerName, connectionUuid);
                if (admission == null) {
                    trustsPremiumAttestation(playerName, null, forwardedPremiumUuid != null
                            || usesForwardedUuidAttestation(null, connectionUuid, playerName));
                    return;
                }
                identityDeclaration = admission.claim;
                preLoginAttestation = admission.attestation;
            }
            if (identityDeclaration != null && forwardedPremiumUuid != null
                    && !forwardedPremiumUuid.equals(identityDeclaration.getVerifiedMojangUuid())) {
                logger.warn("Refusing conflicting premium attestation for {}", playerName);
                return;
            }
            identityFacts = identityDeclaration == null ? null : identityDeclaration.getFacts();
            // an attestation only counts when this very login already carried it,
            // before Paper's profile cache could have supplied a stale profile.
            UUID configureAttestation = forwardedPremiumUuid;
            forwardedPremiumUuid = resolveAttestedUuid(configureAttestation, preLoginAttestation);
            if (configureAttestation != null && forwardedPremiumUuid == null) {
                logger.warn("Ignoring premium attestation for {} — it was not present on this "
                        + "login's pre-login profile; refusing a possible profile-cache replay",
                        playerName);
            }
        } catch (Exception e) {
            logger.warn("Failed to extract player info from configure event", e);
            return;
        }

        synchronizeAuthMePremiumPolicy(identityFacts);

        final boolean trustedAttestation = trustsPremiumAttestation(playerName, identityDeclaration,
                forwardedPremiumUuid != null
                        || usesForwardedUuidAttestation(null, connectionUuid, playerName));
        if (!trustedAttestation) {
            forwardedPremiumUuid = null;
        }

        // Explicit OFFLINE wins over attestation, lookup and pending-toggle shortcuts.
        if (identityDeclaration != null && identityDeclaration.getDecision()
                == com.github.games647.fastlogin.protocol.IdentityClaim.Decision.OFFLINE) {
            allowsIdentityLogin(playerName, false, identityFacts, connection, address, null, connectionUuid);
            return;
        }

        // Pending toggles — cracked skips, premium allows despite UUID mismatch.
        // Cracked: the queued relay STAYS pending and is delivered by the retry
        // task once any player reaches the PLAY phase.
        Boolean pendingActivate = pendingRelayStore.getToggle(playerName);
        final boolean isPendingPremium = pendingRelayStore.isRecentPremiumToggle(
                playerName, PendingRelayStore.PENDING_PREMIUM_RELAXATION_MILLIS);
        if (pendingActivate != null && !pendingActivate) {
            // The queued cracked toggle must still reach the proxy (its DB is
            // still premium) — do NOT consume the entry here.  Only skip the
            // AuthMe autoRegister; the message is delivered later by the retry
            // task (remove-if-present guards against double-send).
            debugLog("Skipping autoRegister for {}: pending cracked toggle (relay stays queued)",
                    playerName);
            // defensive: make sure a relay task exists for the still-queued entry
            scheduleToggleRelay(playerName);
            return;
        }

        // fast path. The proxy attested this connection as premium and forwarded
        // the Mojang UUID on the GameProfile, which the backend decoded in the login phase.
        // Run the whole auto-register synchronously: no Mojang lookup to wait for, so AuthMe's
        // HIGHEST handler cannot show a dialog first. The UUID-equality guard below does not
        // apply: a mismatch is the entire point of premiumUuid:false, and the attestation came
        // from authenticated forwarding or the validated legacy declaration, not from a name lookup.
        if (forwardedPremiumUuid != null) {
            debugLog("Proxy attested {} as premium ({}) in the configure phase",
                    playerName, forwardedPremiumUuid);
            applyPremiumAtConfigure(playerName, forwardedPremiumUuid, connectionUuid,
                    connection, address, isPendingPremium, identityFacts);
            return;
        }

        // with premiumUuid: true the proxy keeps the Mojang UUID and therefore attaches
        // no attestation property (see the Velocity ConnectListener), so the attestation is the
        // UUID itself, but its v4 shape is only a signal after the transport/declaration gate.
        // Mark the record synchronously here, exactly like the
        // property path above: the asynchronous Mojang lookup below is what used to let AuthMe's
        // HIGHEST handler open its preJoin dialog before the record existed, which the player saw
        // as the dialog staying on screen for the length of that lookup. The same structural
        // signal already drives the pre-login path on Spigot, where this phase does not exist.
        if (trustedAttestation
                && usesForwardedUuidAttestation(forwardedPremiumUuid, connectionUuid, playerName)) {
            debugLog("Proxy forwarded the Mojang UUID {} for {} in the configure phase — "
                    + "marking the AuthMe record synchronously (no Mojang lookup needed)",
                    connectionUuid, playerName);
            applyPremiumAtConfigure(playerName, connectionUuid, connectionUuid,
                    connection, address, isPendingPremium, identityFacts);
            return;
        }

        // No connection-bound premium evidence. Wait for the validated play-phase action.

    }

    /**
     * Reads the proxy-attested Mojang UUID off the forwarded GameProfile.
     *
     * <p>Read reflectively: this module compiles against spigot-api, while the
     * profile and its properties are Paper types. Returns null unless the property is present
     * and holds a version-4 UUID — a malformed or non-v4 value is treated as "not attested",
     * falling back to the Mojang-lookup path, exactly as if the property were absent.</p>
     *
     * <p>Both proxies write {@link ForwardingAttributes#PREMIUM_UUID_LEGACY}: Paper rebuilds a
     * legacy-forwarded profile through a {@code \w{0,16}} name filter, and the underscore spelling
     * is also read verbatim on modern forwarding. The hyphenated
     * {@link ForwardingAttributes#PREMIUM_UUID} is still accepted for older proxies.</p>
     *
     * @param profile the Paper player profile from the configure event
     * @return the attested premium UUID, or null if the proxy attested nothing
     */
    private java.util.UUID readForwardedPremiumUuid(Object profile) {
        try {
            Object props = profile.getClass().getMethod("getProperties").invoke(profile);
            for (Object property : (java.util.Collection<?>) props) {
                String name = (String) property.getClass().getMethod("getName").invoke(property);
                if (!ForwardingAttributes.isPremiumUuidProperty(name)) {
                    continue;
                }
                String value = (String) property.getClass().getMethod("getValue").invoke(property);
                java.util.UUID uuid = java.util.UUID.fromString(value);
                // a real Mojang UUID is version 4; anything else is not an attestation
                return uuid.version() == 4 ? uuid : null;
            }
        } catch (Exception ignored) {
            // reflective read failed — treat as absent and fall back
        }
        return null;
    }


    /**
     * Whether the configuration phase can mark the player as premium from the UUID the connection
     * carries, without the asynchronous Mojang lookup.
     * <p>
     * This is the configuration-phase counterpart of the pre-login path used on platforms without
     * a configuration phase: the property the proxy attaches is only present when it rewrote the
     * UUID ({@code premiumUuid: false}), while with {@code premiumUuid: true} the forwarded Mojang
     * UUID is the attestation. Callers only reach it when the property was absent.
     *
     * @param forwardedPremiumUuid the attestation read from the profile, null when absent
     * @param connectionUuid       the UUID the connection carries
     * @param playerName           the connecting player's name
     * @return true when the synchronous path may be taken from the connection UUID
     */
    static boolean usesForwardedUuidAttestation(UUID forwardedPremiumUuid, UUID connectionUuid,
                                                String playerName) {
        return forwardedPremiumUuid == null
                && ProxyForwardedUuid.isForwardedMojangUuid(connectionUuid, playerName);
    }

    private boolean trustsPremiumAttestation(String playerName,
            com.github.games647.fastlogin.protocol.IdentityClaim declaration, boolean hasAttestation) {
        if (bungeeManager.isSignedForwarding() || declaration != null) {
            return true;
        }
        if (hasAttestation) {
            logger.warn("Ignoring premium attestation for {}: unsigned forwarding has no validated "
                    + "flp_identity bound to this connection with an allowed proxy ID; "
                    + "name lookup cannot authenticate it, waiting for a trusted late message", playerName);
        }
        return false;
    }

    /**
     * Marks the player as premium in AuthMe and seeds the login session, all inside the
     * configuration phase so AuthMe's preJoin dialogs are closed before they are created.
     * Shared by the profile-attestation fast path and the async Mojang-lookup path.
     *
     * @param playerName the connecting player's name
     * @param premiumUuid the verified Mojang UUID to stamp
     * @param connectionUuid the UUID the connection actually carries
     * @param connection the Paper connection object, for AuthMe's dialog session lookup
     * @param address the client address the session is keyed by
     * @param isPendingPremium whether a premium toggle is queued for relay
     * @param facts the proxy's declared identity facts, or null when none were declared
     */
    private void applyPremiumAtConfigure(String playerName, java.util.UUID premiumUuid,
                                         java.util.UUID connectionUuid, Object connection,
                                         java.net.InetSocketAddress address,
                                         boolean isPendingPremium,
                                         com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts) {
        // the proxy attested this connection as premium: it refutes any pending
        // same-name cracked suspicion for the name, even if the decision below
        // then rejects the login
        getCore().resetVerificationState(playerName);

        // Login-method decision: the account state plus the declared facts
        // decide, never the attestation alone. A missing or untrusted declaration
        // leaves the consent unknown, which never unlocks a password account.
        if (!allowsPremiumLogin(playerName, facts, connection, address, premiumUuid, connectionUuid)) {
            return;
        }

        // an administrator's /flp cracked wins over a premium marking that is still in
        // flight. Skipping here is what stops the async task from re-creating the record the
        // command just deleted.
        if (hasCrackedOverride(playerName)) {
            debugLog("Skipping premium marking for {}: an administrator switched this player "
                    + "to cracked", playerName);
            return;
        }

        AuthMeIntegration selected = authMe;
        if (selected != null) {
            selected.prepareConfigure(playerName, premiumUuid, connectionUuid, connection);
        }

        BukkitLoginSession session = newPremiumSession(playerName, premiumUuid, facts);
        session.setConnectionUuid(connectionUuid);
        putSession(address, session);

        if (isPendingPremium) {
            Player carrier = Bukkit.getPlayerExact(playerName);
            if (carrier == null) {
                // Player not in the player list yet — the entry stays
                // queued and is delivered by the retry relay task once
                // any player reaches the PLAY phase.
                scheduleToggleRelay(playerName);
            } else {
                // Folia: EntityScheduler — kickPlayer/sendPluginMessage
                // must run on the player's own region thread.
                carrier.getScheduler().run(FastLoginBukkit.this, task -> {
                    if (carrier.isOnline() && bungeeManager.isEnabled()) {
                        // Read the CURRENT queued value at send time — the
                        // entry may have been overwritten by a newer toggle
                        // command, or already relayed by a retry task, since
                        // the configure phase ran.
                        Boolean pendingValue = pendingRelayStore.removeToggle(playerName);
                        if (pendingValue == null) {
                            return;
                        }
                        ChangePremiumMessage msg = new ChangePremiumMessage(
                                playerName, pendingValue, false);
                        bungeeManager.sendPluginMessage(carrier, msg);
                        if (getConfig().getBoolean("kick-toggle")) {
                            logger.info(
                                    "Relayed pending {} toggle for {} and kicking",
                                    pendingValue ? "premium" : "cracked", playerName);
                            carrier.kickPlayer(core.getMessage(
                                    pendingValue ? "add-premium" : "remove-premium"));
                        } else {
                            logger.info(
                                    "Relayed pending {} toggle for {} (kick disabled)",
                                    pendingValue ? "premium" : "cracked", playerName);
                        }
                    }
                }, null);
            }
        }
    }

    /**
     * Reads the proxy's identity facts from the forwarded profile (the early
     * channel). Trust depends on the chain: signature-protected forwarding
     * (Velocity modern forwarding) proves the declaration already, while legacy
     * forwarding (BungeeCord) is unsigned, so its claims must carry this proxy's
     * ID token and pass the proxy allowlist. Invalid claims provide no facts.
     * Unsigned v4 connections additionally require a valid claim at admission.
     *
     * @param profile        the forwarded profile
     * @param playerName     the logging-in player's name
     * @param connectionUuid the connection UUID the claim must bind to
     * @return the full declaration, or null when nothing trustworthy was declared
     */
    private com.github.games647.fastlogin.protocol.IdentityClaim readIdentityDeclaration(
            Object profile, String playerName, java.util.UUID connectionUuid) {
        try {
            SpigotProfileReader.Snapshot snapshot = SpigotProfileReader.readProfile(profile, "profile");
            return validateIdentityDeclaration(snapshot.claims, snapshot.signatures, playerName, connectionUuid);
        } catch (Exception untrustworthy) {
            return null;
        }
    }

    private com.github.games647.fastlogin.protocol.IdentityClaim validateIdentityDeclaration(
            java.util.List<String> values, java.util.List<String> signatures, String playerName,
            UUID connectionUuid) {
        try {
            com.github.games647.fastlogin.protocol.IdentityClaim claim =
                    com.github.games647.fastlogin.protocol.IdentityClaim.parseExactlyOne(
                            values, playerName, connectionUuid);
            if (!bungeeManager.isSignedForwarding()) {
                if (signatures.size() != 1) {
                    return null;
                }
                boolean verified = false;
                for (UUID proxyId : bungeeManager.getAllowedProxyIds()) {
                    verified |= com.github.games647.fastlogin.protocol.IdentityClaim.verifySignature(
                            values.get(0), signatures.get(0), proxyId);
                }
                if (!verified) {
                    return null;
                }
                // Legacy forwarding has no transport authentication, so a claim
                // without the freshness fields could be replayed indefinitely.
                if (!claim.hasFreshness()) {
                    logger.warn("Refusing identity claim for {}: legacy forwarding requires a fresh claim. "
                            + "Update the proxy.", playerName);
                    return null;
                }
            }
            if (claim.hasFreshness() && !claim.isFresh(System.currentTimeMillis())) {
                logger.warn("Refusing stale identity claim for {}", playerName);
                return null;
            }
            return claim;
        } catch (Exception untrustworthy) {
            // No claim, a malformed one, or one bound to another profile supplies no facts.
            return null;
        }
    }

    /**
     * Pure admission decision for the UUID branch AuthMe trusts as premium.
     *
     * @param proxyMode whether this server is a proxy backend
     * @param signedForwarding whether forwarding authenticates the connection
     * @param connectionUuid the UUID carried by this connection
     * @param trustedClaim whether exactly one connection-bound claim passed validation
     * @return whether the connection must be refused before AuthMe handles it
     */
    static boolean isUntrustedPremiumConnection(boolean proxyMode, boolean signedForwarding,
            UUID connectionUuid, boolean trustedClaim) {
        return proxyMode && !signedForwarding && connectionUuid != null
                && connectionUuid.version() == 4 && !trustedClaim;
    }

    /**
     * Admits each legacy claim once, including claims bound to an offline UUID.
     *
     * @param profile the current connection's forwarded profile
     * @param playerName the logging-in name
     * @param connectionUuid the connection UUID
     * @return whether admission must be refused
     */
    public boolean isUntrustedPremiumConnection(Object profile, String playerName, UUID connectionUuid) {
        return isUntrustedPremiumConnection(profile, playerName, connectionUuid, null);
    }

    public boolean isUntrustedPremiumConnection(Object profile, String playerName, UUID connectionUuid,
                                                java.net.InetSocketAddress address) {
        legacyAdmissions.clear(address);
        if (Boolean.TRUE.equals(proxyBedrockPreLogin.admit(playerName, connectionUuid, address))) {
            return false;
        }
        if (!bungeeManager.isEnabled() || bungeeManager.isSignedForwarding()) {
            return false;
        }
        com.github.games647.fastlogin.protocol.IdentityClaim claim =
                readIdentityDeclaration(profile, playerName, connectionUuid);
        if (rejectUntrustedPremiumConnection(playerName, connectionUuid, claim)) {
            return true;
        }
        if (claim == null) {
            return false;
        }
        UUID attested = readForwardedPremiumUuid(profile);
        if (attested != null && !attested.equals(claim.getVerifiedMojangUuid())) {
            logger.warn("Refusing conflicting premium attestation for {}", playerName);
            return true;
        }
        if (!IDENTITY_CLAIM_REPLAY_CACHE.register(claim.getNonce(), System.currentTimeMillis())) {
            logger.warn("Refusing replayed identity claim for {}", playerName);
            return true;
        }
        legacyAdmissions.remember(address, claim, attested);
        return false;
    }

    private boolean rejectUntrustedPremiumConnection(String playerName, UUID connectionUuid,
            com.github.games647.fastlogin.protocol.IdentityClaim claim) {
        // A valid signature must also prove this connection's premium identity.
        boolean trustedClaim = claim != null
                && claim.getDecision()
                        == com.github.games647.fastlogin.protocol.IdentityClaim.Decision.PREMIUM_VERIFIED
                && connectionUuid != null
                && connectionUuid.equals(claim.getVerifiedMojangUuid());
        boolean rejected = isUntrustedPremiumConnection(bungeeManager.isEnabled(),
                bungeeManager.isSignedForwarding(), connectionUuid, trustedClaim);
        if (rejected) {
            logger.warn("Refusing login for {} with connection UUID {}: no signature matched any of the {} "
                    + "loaded proxy IDs, or the signed claim did not prove this connection's premium identity. "
                    + "Restart the backend if allowed-proxies.txt changed.",
                    playerName, connectionUuid, bungeeManager.getAllowedProxyIds().size());
        }
        return rejected;
    }

    /**
     * Whether the premium path runs for proxy-forwarded logins (the configure
     * phase on Paper, the pre-login pre-create on Spigot). Behind a proxy the
     * login policy arrives with the identity facts, so this server's local
     * autoRegister copy never gates the path — config.yml marks that copy
     * "ignored here" and only standalone deployments read it. The local value is
     * a parameter only to keep that contract visible and pinned where it is
     * decided.
     *
     * @param proxyMode           whether this server is a proxy backend
     * @param localAutoRegister   this server's local autoRegister copy (deliberately ignored)
     * @return true when the premium path handles this login
     */
    static boolean runsProxyPremiumPath(boolean proxyMode, boolean localAutoRegister) {
        return proxyMode;
    }

    /**
     * The login-method decision behind the configure-phase premium grant:
     * the account state plus the declared facts, never the attestation alone.
     *
     * @param playerName the logging-in player's name
     * @param facts      the declared facts, or null when none were declared
     * @return true when the premium path may handle this login
     */
    private boolean allowsPremiumLogin(String playerName,
            com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts) {
        return allowsPremiumLogin(playerName, facts, null, null);
    }

    private boolean allowsPremiumLogin(String playerName,
            com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts,
            Object connection, java.net.InetSocketAddress address) {
        return allowsPremiumLogin(playerName, facts, connection, address, null, null);
    }

    private boolean allowsPremiumLogin(String playerName,
            com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts,
            Object connection, java.net.InetSocketAddress address, UUID verifiedPremiumUuid, UUID connectionUuid) {
        return allowsIdentityLogin(playerName, true, facts, connection, address, verifiedPremiumUuid, connectionUuid);
    }

    /**
     * Synchronizes only policy facts already validated by a proxy channel.
     * Paper/Folia call this before AuthMe's configure handler. Bukkit's Spigot deployment can
     * additionally use its live PlayerLoginEvent profile; late trusted messages remain a fallback.
     *
     * @param facts trusted declared facts, or null/undeclared for a legacy proxy
     */
    public void synchronizeAuthMePremiumPolicy(
            com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts) {
        AuthMeIntegration selected = authMe;
        if (facts != null && facts.policyDeclared() && selected != null
                && bungeeManager != null && bungeeManager.isEnabled()) {
            selected.accounts.applyProxyAutoLogin(facts.autoLogin());
        }
    }

    private boolean allowsIdentityLogin(String playerName, boolean verified,
            com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts,
            Object connection, java.net.InetSocketAddress address, UUID verifiedPremiumUuid, UUID connectionUuid) {
        com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState account;
        try {
            com.github.games647.fastlogin.core.hooks.AuthPlugin<Player> authPlugin = core.getAuthPluginHook();
            account = authPlugin == null
                    ? com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.NONE
                    : com.github.games647.fastlogin.core.shared.LoginMethodDecider.inspectAccount(
                            authPlugin, playerName, verified ? verifiedPremiumUuid : null);
        } catch (Exception readError) {
            account = com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.READ_FAILURE;
            logger.warn("Could not read the account state of {}; keeping the password lock",
                    playerName, readError);
        }
        com.github.games647.fastlogin.protocol.IdentityClaim.Facts declared = facts == null
                ? com.github.games647.fastlogin.protocol.IdentityClaim.Facts.defaults() : facts;
        boolean autoLogin = com.github.games647.fastlogin.core.shared.LoginMethodDecider.resolvePolicyValue(
                declared.policyDeclared(), declared.autoLogin(),
                () -> getConfig().getBoolean("autoLogin"));
        boolean autoRegisterUnknown =
                com.github.games647.fastlogin.core.shared.LoginMethodDecider.resolvePolicyValue(
                        declared.policyDeclared(), declared.autoRegisterUnknown(),
                        () -> getConfig().getBoolean("auto-register-unknown"));
        com.github.games647.fastlogin.core.shared.LoginMethodDecider.Outcome outcome =
                com.github.games647.fastlogin.core.shared.LoginMethodDecider.decide(
                        verified, account, declared.consent(), autoLogin, autoRegisterUnknown);
        if (outcome == com.github.games647.fastlogin.core.shared.LoginMethodDecider.Outcome.REJECT) {
            String reason = core.getMessage("ownership-conflict");
            if (connection != null) {
                disconnectConfiguration(playerName, connection, reason);
            } else {
                denyLogin(playerName, reason);
            }
            return false;
        }
        if (outcome != com.github.games647.fastlogin.core.shared.LoginMethodDecider.Outcome.AUTO_REGISTER_LOGIN
                && outcome != com.github.games647.fastlogin.core.shared.LoginMethodDecider.Outcome.AUTO_LOGIN) {
            debugLog("Keeping the auth plugin's own login flow for {} (decision {})",
                    playerName, outcome);
            if (verified && facts != null
                    && account == com.github.games647.fastlogin.core.shared.LoginMethodDecider
                            .AccountState.PASSWORD_ACCOUNT) {
                queuePasswordNotice(address, playerName, "premium-password-login");
                debugLog("Queued premium-password-login for {} (address={})", playerName, address);
            } else if (outcome == com.github.games647.fastlogin.core.shared.LoginMethodDecider.Outcome.PASSWORD
                    && verified && !autoLogin
                    && account == com.github.games647.fastlogin.core.shared.LoginMethodDecider
                            .AccountState.PREMIUM_OWNED) {
                AuthMeIntegration selected = authMe;
                if (selected != null) {
                    selected.handlePasswordPolicy(playerName, verifiedPremiumUuid, connectionUuid,
                            connection, address, facts != null);
                } else if (facts != null) {
                    queuePasswordNotice(address, playerName, "premium-policy-disabled");
                }
            }
            return false;
        }
        return true;
    }

    /**
     * Refuses a login on platforms without a configuration connection.
     *
     * @param playerName the player to refuse
     * @param message    the localized reason
     */
    void denyLogin(String playerName, String message) {
        pendingKicksByName.put(playerName.toLowerCase(java.util.Locale.ROOT), message);
    }

    /**
     * Takes a name-keyed pending kick message for a platform login event.
     *
     * @param playerName the joining player's name
     * @return the kick message, or null when this player may stay
     */
    public String takePendingKick(String playerName) {
        return pendingKicksByName.asMap().remove(playerName.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Drops per-connection login state when the connection ends.
     *
     * @param address the client socket address, or null
     * @param playerName the disconnecting player's name
     */
    public void clearConnectionLoginState(InetSocketAddress address, String playerName) {
        if (address != null) {
            pendingKicks.invalidate(address);
            preLoginAttestations.invalidate(address);
        }
        if (playerName != null) {
            pendingKicksByName.invalidate(playerName.toLowerCase(java.util.Locale.ROOT));
        }
    }

    private final com.google.common.cache.Cache<java.net.InetSocketAddress, String> passwordNotices =
            com.google.common.cache.CacheBuilder.newBuilder().maximumSize(10000)
                    .expireAfterWrite(2, java.util.concurrent.TimeUnit.MINUTES).build();

    /** Fallback key for platforms that reach login before a socket address exists (Spigot). */
    private final com.google.common.cache.Cache<String, String> passwordNoticesByName =
            com.google.common.cache.CacheBuilder.newBuilder().maximumSize(10000)
                    .expireAfterWrite(2, java.util.concurrent.TimeUnit.MINUTES).build();

    void clearPasswordNotice(java.net.InetSocketAddress address, String playerName) {
        if (address != null) {
            passwordNotices.invalidate(address);
        }
        passwordNoticesByName.invalidate(playerName.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Queues the explanation for delivery at join. The client socket address carries the port and
     * is only readable once the connection is attached; a platform without a configuration phase
     * reaches login before that, so the player name is the fallback key.
     *
     * @param address the client address, or null when it is not readable yet
     * @param playerName the connecting player name
     * @param key the message key to deliver
     */
    void queuePasswordNotice(java.net.InetSocketAddress address, String playerName, String key) {
        if (address != null) {
            passwordNotices.put(address, key);
        } else {
            passwordNoticesByName.put(playerName.toLowerCase(java.util.Locale.ROOT), key);
        }
    }

    private String takePasswordNotice(org.bukkit.entity.Player player) {
        java.net.InetSocketAddress address = player.getAddress();
        String notice = address == null ? null : passwordNotices.asMap().remove(address);
        return notice != null ? notice
                : passwordNoticesByName.asMap().remove(player.getName().toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Sends the explanation at most once for this player connection.
     *
     * @param player the player on its owning thread
     */
    public void sendPasswordNotice(Player player) {
        String key = "flp-password-notice";
        if (!player.hasMetadata(key)) {
            player.setMetadata(key, new org.bukkit.metadata.FixedMetadataValue(this, true));
            core.sendLocaleMessage("premium-password-login", player);
        }
    }

    /**
     * Explains policy-disabled premium recovery at most once per connection.
     *
     * @param player the player on its owning thread
     */
    public void sendPremiumPolicyNotice(Player player) {
        String key = "flp-premium-policy-notice";
        if (!player.hasMetadata(key)) {
            player.setMetadata(key, new org.bukkit.metadata.FixedMetadataValue(this, true));
            core.sendLocaleMessage("premium-policy-disabled", player);
        }
    }

    /**
     * Consumes configure-phase work on the joining player's owning thread.
     *
     * @param player the joining player
     * @return whether the player may continue to the auth flow
     */
    public boolean deliverPendingLogin(Player player) {
        InetSocketAddress address = player.getAddress();
        String denied = address == null ? null : pendingKicks.asMap().remove(address);
        if (denied != null) {
            player.kickPlayer(denied);
            return false;
        }
        String notice = takePasswordNotice(player);
        debugLog("Pending login notice for {} at {}: {}", player.getName(), player.getAddress(), notice);
        if ("premium-policy-disabled".equals(notice)) {
            sendPremiumPolicyNotice(player);
        } else if (notice != null) {
            sendPasswordNotice(player);
        }
        return true;
    }

    void disconnectConfiguration(String playerName, Object connection, String reason) {
        try {
            Class<?> component = Class.forName("net.kyori.adventure.text.Component");
            Class<?> serializer = Class.forName("net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer");
            Object legacy = serializer.getMethod("legacySection").invoke(null);
            Object message = serializer.getMethod("deserialize", String.class).invoke(legacy, reason);
            Class.forName("io.papermc.paper.connection.PlayerConnection")
                    .getMethod("disconnect", component).invoke(connection, message);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logger.error("Could not disconnect the configuration connection for {}; deferring rejection to join",
                    playerName, failure);
            try {
                Object address = connection.getClass().getMethod("getClientAddress").invoke(connection);
                if (address instanceof InetSocketAddress) {
                    pendingKicks.put((InetSocketAddress) address, reason);
                    return;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Never transfer this denial to another connection with the same name.
            }
            logger.error("Cannot associate deferred rejection for {} with a client socket", playerName);
        }
    }

    /**
     * Seeds the login session for a granted premium login. The facts may be
     * absent (no early channel, or a claim that did not pass validation): the
     * session then keeps the conservative defaults instead of failing.
     *
     * @param playerName the player name
     * @param premiumUuid the verified Mojang UUID
     * @param facts      the declared facts, or null when none were declared
     * @return the session to register for the force-login task
     */
    static BukkitLoginSession newPremiumSession(String playerName, java.util.UUID premiumUuid,
            com.github.games647.fastlogin.protocol.IdentityClaim.Facts facts) {
        BukkitLoginSession session = new BukkitLoginSession(playerName, true);
        session.setUuid(premiumUuid);
        session.setVerifiedPremium(true);
        if (facts != null) {
            session.setFacts(facts);
        }
        return session;
    }

    /**
     * Marks a player as explicitly switched to cracked by an administrator, so that a premium
     * marking already in flight does not resurrect the record ({@link #crackedOverrides}).
     *
     * @param playerName the player the administrator switched
     */
    public void markCrackedOverride(String playerName) {
        long now = System.currentTimeMillis();
        crackedOverrides.entrySet().removeIf(entry
                -> now - entry.getValue() > CRACKED_OVERRIDE_TTL_MILLIS);
        crackedOverrides.put(playerName.toLowerCase(java.util.Locale.ROOT), now);
    }

    boolean hasCrackedOverride(String playerName) {
        Long marked = crackedOverrides.get(playerName.toLowerCase(java.util.Locale.ROOT));
        return isCrackedOverrideActive(System.currentTimeMillis(), marked, CRACKED_OVERRIDE_TTL_MILLIS);
    }

    /**
     * Whether an administrator's cracked switch still suppresses premium marking.
     *
     * @param now        current time in milliseconds
     * @param markedAt   when the switch happened, or {@code null} when there was none
     * @param ttlMillis  how long the switch stays authoritative
     * @return {@code true} while the switch must win over premium marking
     */
    static boolean isCrackedOverrideActive(long now, Long markedAt, long ttlMillis) {
        return markedAt != null && now - markedAt <= ttlMillis;
    }

    /**
     * Records — or clears — the premium attestation carried by the profile at the pre-login stage.
     *
     * <p>Must be called for every login attempt, including ones without an attestation: clearing
     * on absence is what stops a stale entry from authorising a later cached profile.
     *
     * @param address Paper's client socket object, absent on older versions
     * @param profile    the Paper player profile from {@code AsyncPlayerPreLoginEvent}
     */
    public void recordPreLoginAttestation(InetSocketAddress address, Object profile) {
        if (address == null) {
            return;
        }
        UUID attested = readForwardedPremiumUuid(profile);
        if (attested == null) {
            preLoginAttestations.invalidate(address);
        } else {
            preLoginAttestations.put(address, attested);
        }
    }

    /**
     * Accepts a configuration-phase attestation only when the same UUID was already present on the
     * profile at the pre-login stage.
     *
     * @param configurePhase UUID read from the configure-phase profile, may be {@code null}
     * @param preLogin       UUID recorded at {@code AsyncPlayerPreLoginEvent}, may be {@code null}
     * @return the attested UUID when the two agree, otherwise {@code null}
     */
    static UUID resolveAttestedUuid(UUID configurePhase, UUID preLogin) {
        return configurePhase != null && configurePhase.equals(preLogin) ? configurePhase : null;
    }

    /**
     * Retries relaying a queued premium/cracked toggle message every second
     * until a player is online to serve as the relay channel. Folia has no
     * global repeating scheduler, so each retry chains a one-shot delayed task.
     *
     * @param target the player name to toggle
     */
    public void scheduleToggleRelay(String target) {
        scheduleToggleRelayAttempt(target, 0);
    }

    private void scheduleToggleRelayAttempt(String target, int attempt) {
        if (!relayChainsRunning.get()) {
            return;
        }
        scheduler.runAsyncDelayed(() -> {
            if (!relayChainsRunning.get()) {
                return;
            }
            Optional<? extends Player> optPlayer =
                getServer().getOnlinePlayers().stream().findFirst();
            if (!optPlayer.isPresent()) {
                // still nobody online — retry in another second, but stop after
                // MAX_RELAY_ATTEMPTS (the entry stays queued for the next start)
                if (attempt + 1 >= MAX_RELAY_ATTEMPTS) {
                    logger.warn("Gave up relaying pending toggle for {} after {} attempts"
                            + " — the entry stays queued and is retried after a restart",
                            target, attempt + 1);
                    return;
                }
                if (pendingRelayStore.containsToggle(target)) {
                    scheduleToggleRelayAttempt(target, attempt + 1);
                }
                return;
            }

            scheduler.getSyncExecutor().execute(() -> {
                Player sender = optPlayer.get();
                if (!sender.isOnline()) {
                    // The carrier quit between the async online check and this
                    // global-region task.  The entry is still queued (nothing
                    // was removed yet) — retry with a fresh task instead of
                    // sending into a dead connection and losing the toggle.
                    if (attempt + 1 >= MAX_RELAY_ATTEMPTS) {
                        logger.warn("Gave up relaying pending toggle for {} after {} attempts"
                                + " — the entry stays queued and is retried after a restart",
                                target, attempt + 1);
                        return;
                    }
                    if (pendingRelayStore.containsToggle(target)) {
                        scheduleToggleRelayAttempt(target, attempt + 1);
                    }
                    return;
                }
                // remove-if-present AND take the CURRENT queued value: the entry
                // may have been overwritten by a newer toggle command since this
                // task was scheduled — never send a stale captured value
                Boolean pendingValue = pendingRelayStore.removeToggle(target);
                if (pendingValue != null) {
                    try {
                        bungeeManager.sendPluginMessage(sender,
                                new ChangePremiumMessage(target, pendingValue, false));
                        logger.info("Relayed pending {} toggle for {}",
                            pendingValue ? "premium" : "cracked", target);
                    } catch (Exception ex) {
                        // send failed after removal — put the entry back and retry
                        pendingRelayStore.queueToggle(target, pendingValue);
                        scheduleToggleRelayAttempt(target, attempt + 1);
                        logger.warn("Failed to relay pending toggle for {} — requeued: {}",
                            target, ex.getMessage());
                    }
                }
            });
        }, Duration.ofSeconds(1));
    }

    /**
     * Retries relaying a queued delete message every second until a player is
     * online to serve as the relay channel. Folia has no global repeating
     * scheduler, so each retry chains a one-shot delayed task.
     *
     * @param targetName the player name to delete
     */
    public void scheduleDeleteRelay(String targetName) {
        scheduleDeleteRelayAttempt(targetName, 0);
    }

    private void scheduleDeleteRelayAttempt(String targetName, int attempt) {
        if (!relayChainsRunning.get()) {
            return;
        }
        scheduler.runAsyncDelayed(() -> {
            if (!relayChainsRunning.get()) {
                return;
            }
            Optional<? extends Player> optPlayer =
                getServer().getOnlinePlayers().stream().findFirst();
            if (!optPlayer.isPresent()) {
                // still nobody online — retry in another second, but stop after
                // MAX_RELAY_ATTEMPTS (the entry stays queued for the next start)
                if (attempt + 1 >= MAX_RELAY_ATTEMPTS) {
                    logger.warn("Gave up relaying pending delete for {} after {} attempts"
                            + " — the entry stays queued and is retried after a restart",
                            targetName, attempt + 1);
                    return;
                }
                if (pendingRelayStore.containsDelete(targetName)) {
                    scheduleDeleteRelayAttempt(targetName, attempt + 1);
                }
                return;
            }

            scheduler.getSyncExecutor().execute(() -> {
                Player sender = optPlayer.get();
                if (!sender.isOnline()) {
                    // carrier quit between the async check and this task — retry
                    if (attempt + 1 >= MAX_RELAY_ATTEMPTS) {
                        logger.warn("Gave up relaying pending delete for {} after {} attempts"
                                + " — the entry stays queued and is retried after a restart",
                                targetName, attempt + 1);
                        return;
                    }
                    if (pendingRelayStore.containsDelete(targetName)) {
                        scheduleDeleteRelayAttempt(targetName, attempt + 1);
                    }
                    return;
                }
                // remove-if-present: never double-send after another retry already relayed it
                if (pendingRelayStore.clearDelete(targetName)) {
                    try {
                        bungeeManager.sendPluginMessage(sender,
                                new DeletePremiumMessage(targetName, false));
                        logger.info("Relayed pending delete for {}", targetName);
                    } catch (Exception ex) {
                        // send failed after removal — put the entry back and retry
                        pendingRelayStore.queueDelete(targetName);
                        scheduleDeleteRelayAttempt(targetName, attempt + 1);
                        logger.warn("Failed to relay pending delete for {} — requeued: {}",
                            targetName, ex.getMessage());
                    }
                }
            });
        }, Duration.ofSeconds(1));
    }

    /**
     * Retries relaying a queued AuthMe premium notice ({@code premium.set}/{@code premium.unset})
     * until a player is online to serve as the message carrier. Folia has no global repeating
     * scheduler, so each retry chains a one-shot delayed task.
     *
     * <p>AuthMe's own notification cannot be delivered without a carrier and is dropped when
     * there is none, so this queue exists to keep FLP from reporting a sync that never happened.
     * The integrator owns the real decision: it re-checks the carrier and clears the entry only
     * on a successful send, so a player who disconnects mid-flight leaves the entry queued for
     * the next attempt.</p>
     *
     * @param target the player name the notice is about
     */
    public void schedulePremiumRelay(String target) {
        schedulePremiumRelayAttempt(target, 0);
    }

    private void schedulePremiumRelayAttempt(String target, int attempt) {
        if (!relayChainsRunning.get()) {
            return;
        }
        scheduler.runAsyncDelayed(() -> {
            if (!relayChainsRunning.get()) {
                return;
            }
            if (pendingRelayStore.getPremiumNotice(target) == null) {
                // delivered by the other call site (or by an admin toggle)
                return;
            }
            // stop after ~5 minutes of an empty server — the
            // entry stays queued and is retried after a restart
            if (attempt + 1 >= MAX_RELAY_ATTEMPTS) {
                logger.warn("Gave up relaying the pending AuthMe premium notice for {} after {}"
                        + " attempts — the entry stays queued and is retried after a restart",
                        target, attempt + 1);
                return;
            }

            Optional<? extends Player> optPlayer =
                getServer().getOnlinePlayers().stream().findFirst();
            if (!optPlayer.isPresent()) {
                // still nobody online — retry in another second
                schedulePremiumRelayAttempt(target, attempt + 1);
                return;
            }

            scheduler.getSyncExecutor().execute(() -> {
                Player sender = optPlayer.get();
                if (!sender.isOnline()) {
                    // The carrier quit between the async online check and this
                    // global-region task.  The entry is still queued — retry with
                    // a fresh task instead of sending into a dead connection.
                    schedulePremiumRelayAttempt(target, attempt + 1);
                    return;
                }
                Boolean isSet = pendingRelayStore.getPremiumNotice(target);
                if (isSet == null) {
                    return;
                }
                if (!relayPremiumNotice(target, isSet)) {
                    // the integrator re-queued it (carrier vanished, sender gone) — retry
                    schedulePremiumRelayAttempt(target, attempt + 1);
                }
            });
        }, Duration.ofSeconds(1));
    }

    /**
     * Hands one queued premium notice to the AuthMe integrator, which re-checks the carrier
     * itself and clears the queue entry when the message actually went out.
     *
     * @param target the player name the notice is about
     * @param isSet  true for {@code premium.set}, false for {@code premium.unset}
     * @return true if the entry is gone (delivered, or nothing left to talk to)
     */
    private boolean relayPremiumNotice(String target, boolean isSet) {
        AuthMePremiumIntegrator integrator = getAuthMePremiumIntegrator();
        if (integrator == null) {
            // no AuthMe 6.0 on this server — the notice can never be delivered, so retire it
            // instead of retrying it for five minutes
            pendingRelayStore.removePremiumNotice(target);
            return true;
        }

        if (isSet) {
            integrator.notifyProxyPremiumSet(target);
        } else {
            integrator.notifyProxyPremiumUnset(target);
        }
        return !pendingRelayStore.containsPremiumNotice(target);
    }
}
