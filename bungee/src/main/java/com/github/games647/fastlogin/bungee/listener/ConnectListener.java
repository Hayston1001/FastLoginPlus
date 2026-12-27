/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.listener;

import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.bungee.BungeeLoginSession;
import com.github.games647.fastlogin.bungee.FastLoginBungee;
import com.github.games647.fastlogin.bungee.task.AsyncPremiumCheck;
import com.github.games647.fastlogin.bungee.task.FloodgateAuthTask;
import com.github.games647.fastlogin.bungee.task.ForceLoginTask;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.AntiBotService.Action;

import com.github.games647.fastlogin.bungee.event.BungeeFastLoginAntiBotEvent;
import com.github.games647.fastlogin.core.hooks.bedrock.FloodgateService;
import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.core.shared.LoginProfilePersistence;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.CrackedNoticeClaim;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.github.games647.fastlogin.protocol.BedrockClaim;
import com.github.games647.fastlogin.core.hooks.bedrock.BedrockSession;
import com.google.common.base.Throwables;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.connection.PendingConnection;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PreLoginEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.event.ServerConnectedEvent;
import net.md_5.bungee.api.event.SettingsChangedEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;
import net.md_5.bungee.event.EventPriority;
import org.geysermc.floodgate.api.player.FloodgatePlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Enables online mode logins for specified users and sends plugin message to the Bukkit version of this plugin in
 * order to clear that the connection is online mode.
 */
public class ConnectListener implements Listener {

    /**
     * The implementation class behind {@link PendingConnection} in BungeeCord. It belongs to the
     * proxy's non-API half, which upstream reorganises freely — it changed packages once already
     * (BungeeCord #3855, 2025-07-14) — so it is named as a string and never referenced as a
     * compile-time type. A class that moved then costs one warning instead of the
     * {@code NoClassDefFoundError} that used to keep the whole plugin from starting on new proxy
     * builds.
     */
    private static final String HANDLER_CLASS_NAME = "net.md_5.bungee.connection.InitialHandler";

    private static final String LOGIN_PROFILE_GETTER_NAME = "getLoginProfile";

    private static final String UUID_FIELD_NAME = "uniqueId";
    protected static final MethodHandle UNIQUE_ID_SETTER;

    private static final String REWRITE_ID_NAME = "rewriteId";
    protected static final MethodHandle REWRITE_ID_SETTER;

    /** {@link #HANDLER_CLASS_NAME} as loaded, or null when this proxy build moved it. */
    private static final Class<?> HANDLER_CLASS;

    /** {@code getLoginProfile()} of {@link #HANDLER_CLASS}, or null when it exposes none. */
    private static final Method LOGIN_PROFILE_GETTER;

    static {
        MethodHandle uniqueIdHandle = null;
        MethodHandle rewriterHandle = null;
        Class<?> handlerClass = null;
        try {
            Lookup lookup = MethodHandles.lookup();

            // test for implementation class availability
            handlerClass = Class.forName(HANDLER_CLASS_NAME);
            uniqueIdHandle = getHandlerSetter(lookup, handlerClass, UUID_FIELD_NAME);
            try {
                rewriterHandle = getHandlerSetter(lookup, handlerClass, REWRITE_ID_NAME);
            } catch (NoSuchFieldException noSuchFieldEx) {
                Logger logger = LoggerFactory.getLogger(ConnectListener.class);
                logger.error(
                        "Rewrite field not found. Setting only legacy BungeeCord field"
                );
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError reflectiveOperationException) {
            Logger logger = LoggerFactory.getLogger(ConnectListener.class);
            logger.error(
                    "Cannot find Bungee UUID field implementation; Disabling premium UUID and skin won't work.",
                    reflectiveOperationException
            );
        }

        HANDLER_CLASS = handlerClass;
        LOGIN_PROFILE_GETTER = resolveLoginProfileGetter(handlerClass);
        UNIQUE_ID_SETTER = uniqueIdHandle;
        REWRITE_ID_SETTER = rewriterHandle;
    }

    private static MethodHandle getHandlerSetter(Lookup lookup, Class<?> handlerClass, String fieldName)
            throws NoSuchFieldException, IllegalAccessException {
        Field uuidField = handlerClass.getDeclaredField(fieldName);
        uuidField.setAccessible(true);
        return lookup.unreflectSetter(uuidField);
    }

    /**
     * Resolves the login profile getter of the given connection implementation.
     *
     * @param handlerClass the connection implementation, or null when it could not be loaded
     * @return the getter, or null when this proxy build does not expose it
     */
    private static Method resolveLoginProfileGetter(Class<?> handlerClass) {
        if (handlerClass == null) {
            return null;
        }

        try {
            return handlerClass.getMethod(LOGIN_PROFILE_GETTER_NAME);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError noSuchMethodEx) {
            LoggerFactory.getLogger(ConnectListener.class).error(
                    "Cannot find {}.{}(); forwardSkin and the premium UUID attestation are"
                    + " disabled on this proxy build.",
                    handlerClass.getName(), LOGIN_PROFILE_GETTER_NAME, noSuchMethodEx);
            return null;
        }
    }

    private final FastLoginBungee plugin;
    private final AntiBotService antiBotService;
    private final EarlyDeclarationSupport earlyDeclarations;

    public ConnectListener(FastLoginBungee plugin, AntiBotService antiBotService) {
        this.plugin = plugin;
        this.antiBotService = antiBotService;
        this.earlyDeclarations = new EarlyDeclarationSupport(HANDLER_CLASS, plugin.getLog());
    }

    /**
     * Reads the login profile of a connection.
     *
     * @param connection the login connection being established
     * @return the profile, or null when this proxy build does not expose one
     */
    private Object loginProfile(PendingConnection connection) {
        if (LOGIN_PROFILE_GETTER == null) {
            return null;
        }

        try {
            return LOGIN_PROFILE_GETTER.invoke(connection);
        } catch (ReflectiveOperationException | RuntimeException reflectiveFailure) {
            plugin.getLog().warn("Could not read the login profile of {}; the skin and premium"
                    + " UUID updates are skipped for this login", connection, reflectiveFailure);
            return null;
        }
    }

    @EventHandler
    public void onPreLogin(PreLoginEvent preLoginEvent) {
        PendingConnection connection = preLoginEvent.getConnection();
        if (preLoginEvent.isCancelled()) {
            return;
        }

        InetSocketAddress address = preLoginEvent.getConnection().getAddress();
        String username = connection.getName();

        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Incoming login request for {} from {}", username,
                    plugin.getCore().getAddressLog().format(address));
        }

        Action action = antiBotService.onIncomingConnection(address, username);
        if (action != Action.Continue) {
            BungeeFastLoginAntiBotEvent antiBotEvent = new BungeeFastLoginAntiBotEvent(address, username, action);
            plugin.getProxy().getPluginManager().callEvent(antiBotEvent);
            if (antiBotEvent.isCancelled()) {
                action = Action.Continue;
            }
        }

        switch (action) {
            case Block:
                String message = plugin.getCore().getMessage("kick-antibot");
                preLoginEvent.setCancelReason(TextComponent.fromLegacyText(message));
                preLoginEvent.setCancelled(true);
                break;
            case Continue:
            default:
                preLoginEvent.registerIntent(plugin);
                Runnable asyncPremiumCheck = new AsyncPremiumCheck(plugin, preLoginEvent, connection, username);
                plugin.getScheduler().runAsync(asyncPremiumCheck);
                break;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onLogin(LoginEvent loginEvent) {
        if (loginEvent.isCancelled()) {
            return;
        }

        //use the login event instead of the post login event in order to send the login success packet to the client
        //with the offline uuid this makes it possible to set the skin then
        PendingConnection connection = loginEvent.getConnection();
        if (connection.isOnlineMode()) {
            BungeeLoginSession session = plugin.getSession().get(connection);
            // no FLP session exists for unknown players when the
            // proxy itself runs in online mode (or a third-party plugin enabled
            // it) — skip instead of NPE-ing on the event thread
            if (session == null) {
                plugin.getLog().warn("No active login session for online-mode player {}"
                        + " — skipping FastLogin session update", connection.getName());
                return;
            }

            UUID verifiedUUID = connection.getUniqueId();
            String verifiedUsername = connection.getName();
            session.setUuid(verifiedUUID);
            session.setVerifiedUsername(verifiedUsername);
            // this connection passed the Mojang verification: it refutes any
            // pending same-name cracked suspicion for the name
            plugin.getCore().resetVerificationState(verifiedUsername);

            StoredProfile playerProfile = session.getProfile();
            playerProfile.setId(verifiedUUID);

            if (HANDLER_CLASS != null && HANDLER_CLASS.isInstance(connection)) {
                // Clear the forwarded properties first: the attestation below appends to the very
                // same array, so it has to run after this. The operation used to be a typed call
                // on LoginResult#setProperties with a compile-time Property[] — that reference no
                // longer links on proxy builds released after BungeeCord #3855 (2025-07), which
                // took the whole listener down at construction time. The connection
                // implementation itself is kept at arm's length for the same reason, see
                // HANDLER_CLASS_NAME.
                if (!(boolean) plugin.getCore().getConfig().get("forwardSkin")) {
                    clearForwardedProperties(connection, verifiedUsername);
                }

                if (!(boolean) plugin.getCore().getConfig().get("premiumUuid")) {
                    // BungeeCord will do this automatically so override it on disabled option.
                    // Gated on the method handles: rewriting the connection's UUID needs private
                    // fields, while the attestation below does not — hence the separate branch.
                    if (UNIQUE_ID_SETTER != null) {
                        setOfflineId(connection, verifiedUsername);
                    }

                    // hand the verified Mojang UUID to the backend over the legacy
                    // handshake, so it can pre-create the AuthMe record before the preJoin dialog
                    // is shown — the same guarantee Velocity gets from its modern-forwarding
                    // property.
                    attachPremiumAttestation(connection, verifiedUsername, verifiedUUID);
                }

                // The early channel also carries the identity facts (both proxy
                // kinds ride the forwarded profile attributes), so a
                // Paper/Folia backend can decide before AuthMe's dialog opens.
                if (!isBedrock(connection, session)) {
                    IdentityClaim claim = captureIdentity(connection, verifiedUsername, verifiedUUID, session);
                    attachIdentityFacts(connection, claim);
                }
            } else {
                plugin.getLog().warn("Unexpected connection type {} — cannot update the login"
                        + " profile for {}", connection.getClass().getName(), verifiedUsername);
            }
        } else {
            BungeeLoginSession session = plugin.getSession().get(connection);
            if (session != null && !isBedrock(connection, session)
                    && session.getIdentityDecision() == IdentityClaim.Decision.OFFLINE) {
                IdentityClaim claim = captureIdentity(connection, connection.getName(), null, session);
                // Try early, warn once on failure, keep admission and the
                // onServerConnected late sender intact. Never reject all offline players.
                earlyDeclarations.attach(connection, claim, ProxyServer.getInstance().getConfig().getUuid(),
                        plugin.getCore().getClaimKeys());
                if (claim.isSameNameCracked()) {
                    attachCrackedNotice(connection, claim);
                }
            }
        }
        scheduleProfileSaveBeforeAdmission(loginEvent, connection);
    }

    private void scheduleProfileSaveBeforeAdmission(LoginEvent loginEvent, PendingConnection connection) {
        BungeeLoginSession session = plugin.getSession().get(connection);
        if (session == null || session.getProfile() == null
                || session.isProfileSavedBeforeAdmission()
                || plugin.getCore().getAuthPluginHook() != null) {
            return;
        }
        loginEvent.registerIntent(plugin);
        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean denied = new AtomicBoolean(false);
        Runnable deny = () -> {
            if (denied.compareAndSet(false, true)) {
                loginEvent.setCancelled(true);
                loginEvent.setReason(TextComponent.fromArray(TextComponent.fromLegacyText(
                        plugin.getCore().getMessage("profile-save-failed"))));
            }
        };
        Runnable complete = () -> {
            if (finished.compareAndSet(false, true)) {
                loginEvent.completeIntent(plugin);
            }
        };
        Runnable saveTask = () -> {
            try {
                LoginProfilePersistence.saveBeforeAdmission(plugin.getCore().getStorage(), plugin.getLog(),
                        session, connection.getName(), connection.isOnlineMode(), deny);
            } catch (RuntimeException saveError) {
                plugin.getLog().error("Error saving login profile for {} before admission",
                        connection.getName(), saveError);
                deny.run();
            } finally {
                complete.run();
            }
        };
        try {
            CompletableFuture<Void> scheduled = plugin.getScheduler().runAsync(saveTask);
            if (scheduled == null) {
                throw new IllegalStateException("Login profile save task was not scheduled");
            }
            scheduled.whenComplete((unused, error) -> {
                if (!finished.get()) {
                    plugin.getLog().error("Login profile save for {} did not complete before admission",
                            connection.getName(), error);
                    deny.run();
                    complete.run();
                }
            });
        } catch (RuntimeException scheduleError) {
            plugin.getLog().error("Could not schedule login profile save for {} before admission",
                    connection.getName(), scheduleError);
            deny.run();
            complete.run();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBedrockLogin(LoginEvent event) {
        if (event.isCancelled() || plugin.getFloodgateService() == null) {
            return;
        }
        PendingConnection connection = event.getConnection();
        attachBedrockClaim(connection);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void refreshIdentityClaim(ServerConnectEvent event) {
        if (event.isCancelled()) {
            return;
        }
        PendingConnection connection = event.getPlayer().getPendingConnection();
        BungeeLoginSession session = plugin.getSession().get(connection);
        IdentityClaim saved = session == null ? null : session.getForwardingIdentity();
        if (saved == null || !saved.getPlayerName().equals(connection.getName())
                || !saved.getForwardedUuid().equals(connection.getUniqueId())
                || (saved.getDecision() == IdentityClaim.Decision.PREMIUM_VERIFIED) != connection.isOnlineMode()) {
            return;
        }
        try {
            if (!isBedrock(connection, session)) {
                reissueIdentity(connection, saved);
            }
        } catch (RuntimeException | LinkageError failure) {
            plugin.getLog().warn("Could not refresh identity for {} (errorType={})",
                    saved.getPlayerName(), failure.getClass().getSimpleName());
        }
    }

    private void reissueIdentity(PendingConnection connection, IdentityClaim saved) {
        // Skin plugins can replace the whole property array after LoginEvent.
        IdentityClaim fresh = new IdentityClaim(saved.getDecision(), saved.getPlayerName(), saved.getForwardedUuid(),
                saved.getVerifiedMojangUuid(), saved.getFacts(), null, System.currentTimeMillis(), UUID.randomUUID());
        if (fresh.getDecision() == IdentityClaim.Decision.OFFLINE) {
            earlyDeclarations.attach(connection, fresh, ProxyServer.getInstance().getConfig().getUuid(),
                    plugin.getCore().getClaimKeys());
        } else {
            attachIdentityFacts(connection, fresh);
        }
        UUID verified = fresh.getVerifiedMojangUuid();
        if (verified != null && !verified.equals(fresh.getForwardedUuid())) {
            attachPremiumAttestation(connection, fresh.getPlayerName(), verified);
        } else {
            LoginProfileProperties.remove(loginProfile(connection), ForwardingAttributes.PREMIUM_UUID_LEGACY,
                    error -> plugin.getLog().warn("Could not clear stale premium UUID for {}", fresh.getPlayerName()));
        }
    }

    private boolean isBedrock(PendingConnection connection, BungeeLoginSession session) {
        FloodgateService floodgate = plugin.getFloodgateService();
        return session.isBedrockVerified()
                || (floodgate != null && floodgate.isBedrockPlayer(connection.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void refreshBedrockClaim(ServerConnectEvent event) {
        if (!event.isCancelled() && plugin.getFloodgateService() != null) {
            attachBedrockClaim(event.getPlayer().getPendingConnection());
        }
    }

    private void attachBedrockClaim(PendingConnection connection) {
        if (connection.isOnlineMode()) {
            return;
        }
        org.geysermc.floodgate.api.player.FloodgatePlayer player =
                plugin.getFloodgateService().getBedrockPlayer(connection.getUniqueId());
        if (player == null) {
            return;
        }
        boolean linked = player.getLinkedPlayer() != null;
        BedrockSession policy = BedrockSession.fromConfig(plugin.getCore().getConfig(), linked);
        BedrockClaim claim = new BedrockClaim(linked ? player.getCorrectUsername() : connection.getName(),
                linked ? player.getCorrectUniqueId() : connection.getUniqueId(), linked,
                policy.getAutoLogin(), policy.getAutoRegister(), policy.getAllowConflict(),
                System.currentTimeMillis(), UUID.randomUUID());
        java.util.function.Consumer<Throwable> failure = error -> plugin.getLog().warn(
                "Could not attach proxy Bedrock facts for {} (errorType={})",
                connection.getName(), error.getClass().getSimpleName());
        if (LoginProfileProperties.ensureOfflineProfile(connection, connection.getName(),
                connection.getUniqueId(), failure)) {
            boolean attached = LoginProfileProperties.attach(loginProfile(connection), BedrockClaim.PROPERTY_NAME,
                    claim.encode(UUID.fromString(ProxyServer.getInstance().getConfig().getUuid()),
                            plugin.getCore().getClaimKeys()), failure);
            if (attached && plugin.getCore().isDebug()) {
                plugin.getLog().info("Attached signed proxy Bedrock facts for {}", connection.getName());
            }
        }
    }

    /**
     * Replaces the login profile's properties with an empty array, dropping the skin the client
     * sent along (the {@code forwardSkin: false} behaviour).
     *
     * @param connection the login connection being established
     * @param username   the player name, for log messages
     */
    private void clearForwardedProperties(PendingConnection connection, String username) {
        LoginProfileProperties.clear(loginProfile(connection), failure -> {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Could not clear the login profile properties for {}: {}",
                        username, failure.toString());
            }
        });
    }

    /**
     * Reserves and forwards the optional one-time cracked notice for this login.
     *
     * <p>The notice is a notification only, so every failure here is logged and
     * left non-fatal: authentication and admission must not depend on it. A
     * reserved claim that never reaches the backend still falls back to proxy
     * chat on join.</p>
     *
     * @param connection the login connection being established
     * @param claim      the offline identity claim for this login
     */
    private void attachCrackedNotice(PendingConnection connection, IdentityClaim claim) {
        CrackedNoticeClaim notice;
        try {
            notice = plugin.getCrackedNoticeDelivery().prepare(
                    connection, claim.getPlayerName(), claim.getForwardedUuid());
        } catch (RuntimeException unavailable) {
            plugin.getLog().warn("Could not attach the optional cracked notice for {}", claim.getPlayerName());
            return;
        }

        java.util.function.Consumer<Throwable> failure = error -> plugin.getLog().warn(
                "Could not attach the optional cracked notice for {}", claim.getPlayerName());
        if (!LoginProfileProperties.ensureOfflineProfile(connection, claim.getPlayerName(),
                claim.getForwardedUuid(), failure)) {
            return;
        }
        Object profile = loginProfile(connection);
        if (profile == null) {
            return;
        }
        if (notice == null) {
            // Never forward a client-supplied copy of the reserved property.
            LoginProfileProperties.remove(profile, CrackedNoticeClaim.PROPERTY_NAME, failure);
            return;
        }
        LoginProfileProperties.attach(profile, CrackedNoticeClaim.PROPERTY_NAME, notice.encode(), failure);
    }

    /**
     * Hands the verified Mojang UUID to the backend as a login profile property.
     *
     * <p>BungeeCord serialises those properties into the handshake it sends to the backend when
     * IP forwarding is enabled, and the backend reads the value back in the configuration phase
     * — before AuthMe can show its preJoin dialog. Velocity writes the same name: Paper drops
     * legacy-forwarded properties whose name is not {@code \w{0,16}}, and the hyphenated spelling
     * cannot survive there ({@link ForwardingAttributes#PREMIUM_UUID_LEGACY}).</p>
     *
     * @param connection  the login connection being established
     * @param username    the player name, for log messages
     * @param premiumUuid the Mojang UUID verified for this connection, before the offline rewrite
     */
    private void attachPremiumAttestation(PendingConnection connection, String username,
                                          UUID premiumUuid) {
        boolean attached = LoginProfileProperties.attach(loginProfile(connection),
                ForwardingAttributes.PREMIUM_UUID_LEGACY, premiumUuid.toString(),
                failure -> plugin.getLog().warn("Could not attach the verified premium UUID for {}"
                        + " to the login profile — AuthMe's first-login dialog is not skipped"
                        + ": {}", username, failure.toString()));
        if (attached && plugin.getCore().isDebug()) {
            plugin.getLog().info("Attaching verified premium UUID {} to the forwarded profile",
                    premiumUuid);
        }
    }

    /**
     * Saves the login facts before attempting to write the mutable profile.
     *
     * @param connection   the login connection being established
     * @param username     the player name
     * @param verifiedUUID the verified Mojang UUID, or null for offline Java
     * @param session      the login session holding the facts
     * @return the initial declaration
     */
    private IdentityClaim captureIdentity(PendingConnection connection, String username,
                                          UUID verifiedUUID, BungeeLoginSession session) {
        session.computeFacts(plugin.getCore());
        IdentityClaim claim = new IdentityClaim(verifiedUUID == null ? IdentityClaim.Decision.OFFLINE
                : IdentityClaim.Decision.PREMIUM_VERIFIED,
                username, connection.getUniqueId(), verifiedUUID, session.getFacts(), null,
                System.currentTimeMillis(), UUID.randomUUID());
        session.setForwardingIdentity(claim);
        return claim;
    }

    private void attachIdentityFacts(PendingConnection connection, IdentityClaim claim) {
        String username = claim.getPlayerName();
        boolean attached = LoginProfileProperties.attachIdentity(loginProfile(connection), claim,
                ProxyServer.getInstance().getConfig().getUuid(), plugin.getCore().getClaimKeys(),
                failure -> plugin.getLog().warn("Could not attach the identity facts for {}"
                        + " to the login profile. Failure type: {}", username, failure.getClass().getSimpleName()));
        if (attached && plugin.getCore().isDebug()) {
            plugin.getLog().info("Attaching identity facts for {} to the forwarded profile", username);
        }
    }

    protected void setOfflineId(PendingConnection connection, String username) {
        try {
            UUID oldPremiumId = connection.getUniqueId();
            UUID offlineUUID = UUIDAdapter.generateOfflineId(username);

            // BungeeCord only allows setting the UUID in PreLogin events and before requesting online mode
            // However if online mode is requested, it will override previous values
            // So we have to do it with reflection
            // invoke (not invokeExact): the static type here is the API interface, while the
            // handle was resolved against the implementation class.
            UNIQUE_ID_SETTER.invoke(connection, offlineUUID);

            // if available set rewrite id to forward the UUID for newer BungeeCord versions since
            // https://github.com/SpigotMC/BungeeCord/commit/1be25b6c74ec2be4b15adf8ca53a0497f01e2afe
            if (REWRITE_ID_SETTER != null) {
                REWRITE_ID_SETTER.invoke(connection, offlineUUID);
            }

            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Overridden UUID from {} to {} for {} on {}", oldPremiumId, offlineUUID,
                        username, plugin.getCore().getAddressLog().format(connection.getSocketAddress()));
            }
        } catch (Exception ex) {
            plugin.getLog().error("Failed to set offline uuid of {}", username, ex);
        } catch (Throwable throwable) {
            // throw remaining exceptions like out of memory that we shouldn't handle ourselves
            Throwables.throwIfUnchecked(throwable);
        }
    }

    @EventHandler
    public void onServerConnected(ServerConnectedEvent serverConnectedEvent) {
        ProxiedPlayer player = serverConnectedEvent.getPlayer();
        Server server = serverConnectedEvent.getServer();

        FloodgateService floodgateService = plugin.getFloodgateService();
        if (floodgateService != null) {
            FloodgatePlayer floodgatePlayer = floodgateService.getBedrockPlayer(player.getUniqueId());
            if (floodgatePlayer != null) {
                Runnable floodgateAuthTask = new FloodgateAuthTask(plugin.getCore(), player, floodgatePlayer, server);
                plugin.getScheduler().runAsync(floodgateAuthTask);
                return;
            }
        }

        BungeeLoginSession session = plugin.getSession().get(player.getPendingConnection());
        if (session == null) {
            return;
        }

        if (!player.getPendingConnection().isOnlineMode()
                && session.getIdentityDecision() == IdentityClaim.Decision.OFFLINE) {
            plugin.getScheduler().runAsync(() -> plugin.getCrackedNoticeDelivery().deliver(player, server));
        }

        // No delay here: the backend gates a message that arrives during the
        // login phase and runs it 10 ticks after PlayerJoinEvent. Velocity adds
        // 1 s for its own login-event timing, which BungeeCord does not need.
        Runnable loginTask = new ForceLoginTask(plugin.getCore(), player, server, session);
        plugin.getScheduler().runAsync(loginTask);
    }

    @EventHandler
    public void onSettings(SettingsChangedEvent event) {
        ProxiedPlayer player = event.getPlayer();
        plugin.updateLanguage(player, player.getLocale());
    }

    @EventHandler
    public void onDisconnect(PlayerDisconnectEvent disconnectEvent) {
        ProxiedPlayer player = disconnectEvent.getPlayer();
        plugin.updateLanguage(player, null);
        // an unfinished verification is settled by the core instead of being
        // dropped: the proxy's own rejection is only visible as this disconnect
        plugin.getCrackedNoticeDelivery().disconnected(player);
        plugin.getSession().remove(player.getPendingConnection());
        plugin.getCore().getPendingConfirms().remove(player.getUniqueId());
    }
}
