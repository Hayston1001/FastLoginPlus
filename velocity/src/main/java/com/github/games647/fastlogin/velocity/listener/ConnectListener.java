/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity.listener;

import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.AntiBotService.Action;

import com.github.games647.fastlogin.velocity.event.VelocityFastLoginAntiBotEvent;
import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.core.shared.LoginProfilePersistence;
import com.github.games647.fastlogin.core.shared.LoginSession;
import com.github.games647.fastlogin.core.shared.LoginSource;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.github.games647.fastlogin.protocol.CrackedNoticeClaim;
import com.github.games647.fastlogin.protocol.BedrockClaim;
import com.github.games647.fastlogin.velocity.FastLoginVelocity;
import com.github.games647.fastlogin.velocity.VelocityLoginSession;
import com.github.games647.fastlogin.velocity.task.AsyncPremiumCheck;
import com.github.games647.fastlogin.velocity.task.ForceLoginTask;
import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent.PreLoginComponentResult;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.api.util.GameProfile.Property;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
public class ConnectListener {

    private final FastLoginVelocity plugin;
    private final AntiBotService antiBotService;
    private final EarlyDeclarationSupport earlyDeclarations;

    public ConnectListener(FastLoginVelocity plugin, AntiBotService antiBotService) {
        this.plugin = plugin;
        this.antiBotService = antiBotService;
        this.earlyDeclarations = new EarlyDeclarationSupport(plugin.getLog());
    }

    // Later than the reviewed AuthMe NORMAL handler. Other plugins can still run later;
    // this is a guarantee for the reviewed combination, not exclusive event ownership.
    @Subscribe(order = PostOrder.LAST)
    public EventTask onPreLogin(PreLoginEvent preLoginEvent) {
        if (!preLoginEvent.getResult().isAllowed()) {
            return null;
        }

        InboundConnection connection = preLoginEvent.getConnection();
        String username = preLoginEvent.getUsername();
        InetSocketAddress address = connection.getRemoteAddress();
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Incoming login request for {} from {}", username,
                    plugin.getCore().getAddressLog().format(address));
        }

        // FloodgateVelocity only sets the correct username in GetProfileRequestEvent, but we need it here too.
        if (plugin.hasFloodgate()) {
            String floodgateUsername = FloodgateAccess.correctUsername(plugin, connection);
            if (floodgateUsername != null) {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Found player's Floodgate: {}", floodgateUsername);
                }
                username = floodgateUsername;
            }
        }

        // effectively-final snapshot for the lambda captures below (username
        // may have been rewritten by the Floodgate lookup above)
        final String checkedUsername = username;
        Action action = antiBotService.onIncomingConnection(address, checkedUsername);
        if (action != Action.Continue) {
            VelocityFastLoginAntiBotEvent antiBotEvent =
                    new VelocityFastLoginAntiBotEvent(address, checkedUsername, action);
            // Non-blocking: pause the event, fire the anti-bot
            // event asynchronously and resume from the completion callback —
            // the Netty event loop must never block on a synchronous .get().
            // per-event guard so the continuation is resumed exactly
            // once even when the callback or the decision applying throws
            AtomicBoolean resumed = new AtomicBoolean(false);
            return EventTask.withContinuation(continuation -> {
                try {
                    plugin.getProxy().getEventManager().fire(antiBotEvent).whenComplete((unused, ex) -> {
                        if (ex != null) {
                            plugin.getLog().error("Error firing anti-bot event", ex);
                            resumeOnce(continuation, resumed);
                            return;
                        }
                        Action effective = antiBotEvent.isCancelled() ? Action.Continue : action;
                        applyDecisionSafely(preLoginEvent, connection, checkedUsername, effective,
                                continuation, resumed);
                    });
                } catch (Exception fireEx) {
                    plugin.getLog().error("Error firing anti-bot event", fireEx);
                    resumeOnce(continuation, resumed);
                }
            });
        }

        // no anti-bot action — continue with the premium check
        // run it on the plugin scheduler instead of the shared
        // async event executor, so blocking Mojang lookups (with retry sleeps)
        // cannot starve the event executor for all other handlers
        // per-event guard so the continuation is resumed exactly once
        AtomicBoolean resumed = new AtomicBoolean(false);
        return EventTask.withContinuation(continuation ->
                applyDecisionSafely(preLoginEvent, connection, checkedUsername, action, continuation,
                        resumed));
    }

    /**
     * Apply the effective anti-bot decision to the pre-login event and resume
     * the paused event pipeline.
     *
     * @param preLoginEvent the paused pre-login event
     * @param connection    the inbound connection
     * @param username      the username from the pre-login event
     * @param action        the effective anti-bot action (third-party handlers
     *                      may have cancelled the original one)
     * @param continuation  the event continuation to resume
     * @param resumed       per-event exactly-once resume guard
     */
    private void applyAntiBotDecision(PreLoginEvent preLoginEvent, InboundConnection connection,
                                      String username, Action action, Continuation continuation,
                                      AtomicBoolean resumed) {
        switch (action) {
            case Block:
                String message = plugin.getCore().getMessage("kick-antibot");
                TextComponent messageParsed = LegacyComponentSerializer.legacyAmpersand().deserialize(message);
                preLoginEvent.setResult(PreLoginComponentResult.denied(messageParsed));
                resumeOnce(continuation, resumed);
                break;
            case Continue:
            default:
                // third-party handler cancelled the anti-bot action — run the
                // premium check off the event loop and resume when it completes
                CompletableFuture<Void> scheduled = plugin.getScheduler().runAsync(() -> {
                    try {
                        new AsyncPremiumCheck(plugin, connection, username, preLoginEvent).run();
                    } catch (Exception runEx) {
                        plugin.getLog().error("Error during premium check", runEx);
                    } finally {
                        // same guard as the outer paths: at most one resume
                        resumeOnce(continuation, resumed);
                    }
                });
                // A stopped scheduler completes without running the task. Its
                // completion must still resume the paused login.
                scheduled.whenComplete((unused, error) -> resumeOnce(continuation, resumed));
                break;
        }
    }

    /**
     * apply the decision and guarantee that the continuation is
     * resumed even when applying it throws — otherwise the login hangs until
     * the read timeout. Failing connections surface as an undecided or
     * missing identity fact; the backend decides how to treat them.
     *
     * @param preLoginEvent the paused pre-login event
     * @param connection    the inbound connection
     * @param username      the username from the pre-login event
     * @param action        the effective anti-bot action
     * @param continuation  the event continuation to resume
     * @param resumed       per-event exactly-once guard
     */
    void applyDecisionSafely(PreLoginEvent preLoginEvent, InboundConnection connection,
                             String username, Action action, Continuation continuation,
                             AtomicBoolean resumed) {
        try {
            applyAntiBotDecision(preLoginEvent, connection, username, action, continuation, resumed);
        } catch (Exception decisionEx) {
            plugin.getLog().error("Error applying anti-bot decision for {}", username, decisionEx);
            resumeOnce(continuation, resumed);
        }
    }

    /**
     * resume the continuation at most once per event.
     *
     * @param continuation the event continuation
     * @param resumed      CAS guard; flipped to true on the first call
     */
    static void resumeOnce(Continuation continuation, AtomicBoolean resumed) {
        if (resumed.compareAndSet(false, true)) {
            continuation.resume();
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onGameProfileRequest(GameProfileRequestEvent event) {
        VelocityLoginSession claimSession = plugin.getSession().get(event.getConnection().getRemoteAddress());
        if (event.isOnlineMode()) {
            LoginSession session = claimSession;
            if (session == null) {
                plugin.getLog().error("No active login session found for onlinemode player {}", event.getUsername());
                earlyDeclarations.attempt(EarlyDeclarationSupport.FailureKind.PREMIUM_CLAIM,
                        () -> attachIdentityClaim(event, null));
                return;
            }

            // read the immutable original profile, not the mutable one. AuthMe's
            // Velocity premium handler (keepOfflineUuidCompatibility=true) caches the real
            // Mojang UUID and then rewrites the event's profile to the name-derived offline
            // UUID. Both handlers subscribe at the default priority, so registration order
            // decides who runs first — and FLP registers later, inside ProxyInitializeEvent.
            // getGameProfile() would therefore hand us the offline UUID, which we would go
            // on to store as the player's premium UUID. getOriginalProfile() is backed by a
            // final field and is the same one AuthMe reads, so the value no longer depends
            // on listener order.
            UUID verifiedUUID = event.getOriginalProfile().getId();
            String verifiedUsername = event.getUsername();
            session.setUuid(verifiedUUID);
            session.setVerifiedUsername(verifiedUsername);
            // this connection passed the Mojang verification: it refutes any
            // pending same-name cracked suspicion for the name
            plugin.getCore().resetVerificationState(verifiedUsername);

            StoredProfile playerProfile = session.getProfile();
            playerProfile.setId(verifiedUUID);
            if (!(boolean) plugin.getCore().getConfig().get("premiumUuid")) {
                UUID offlineUUID = UUIDAdapter.generateOfflineId(event.getUsername());
                // Paper filters legacy property names before configure. The underscore spelling
                // survives both transports and reaches AuthMe before play-stage plugin messages.
                event.setGameProfile(event.getGameProfile().addProperty(new GameProfile.Property(
                        ForwardingAttributes.PREMIUM_UUID_LEGACY, verifiedUUID.toString(), "")));
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Attaching verified premium UUID {} to the forwarded profile",
                            verifiedUUID);
                }
                event.setGameProfile(event.getGameProfile().withId(offlineUUID));
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Overridden UUID from {} to {} for {} on {}",
                            verifiedUUID, offlineUUID, verifiedUsername,
                            plugin.getCore().getAddressLog().format(event.getConnection().getRemoteAddress()));
                }
            }

            if (!(boolean) plugin.getCore().getConfig().get("forwardSkin")) {
                List<Property> newProp = removeSkin(event.getGameProfile().getProperties());
                event.setGameProfile(event.getGameProfile().withProperties(newProp));
            }
        }
        // A Bedrock connection carries the signed Bedrock claim; its dotted platform name is
        // not a Java name, so the Java identity claim is only built for non-Bedrock connections.
        BedrockClaim bedrock = !event.isOnlineMode() && plugin.hasFloodgate()
                ? FloodgateAccess.claim(plugin, event.getConnection(), event.getGameProfile().getName(),
                        event.getGameProfile().getId())
                : null;
        if (bedrock == null) {
            // Best effort: early failure is visible, but never disables the late sender.
            earlyDeclarations.attempt(event.isOnlineMode() ? EarlyDeclarationSupport.FailureKind.PREMIUM_CLAIM
                    : EarlyDeclarationSupport.FailureKind.UNVERIFIED_DECLARATION,
                    () -> attachIdentityClaim(event, claimSession));
        }
        earlyDeclarations.attempt(EarlyDeclarationSupport.FailureKind.UNVERIFIED_DECLARATION,
                () -> attachBedrockClaim(event, bedrock));
    }

    void attachBedrockClaim(GameProfileRequestEvent event, BedrockClaim claim) {
        GameProfile profile = event.getGameProfile();
        List<Property> properties = new ArrayList<>(profile.getProperties());
        boolean stripped = properties.removeIf(property -> BedrockClaim.PROPERTY_NAME.equals(property.getName()));
        if (claim != null) {
            properties.add(new Property(BedrockClaim.PROPERTY_NAME,
                    claim.encode(plugin.getProxyId(), plugin.getCore().getClaimKeys()), ""));
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Attached signed proxy Bedrock facts for {}", profile.getName());
            }
        }
        if (claim != null || stripped) {
            event.setGameProfile(profile.withProperties(properties));
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public EventTask onServerPreConnect(ServerPreConnectEvent event) {
        if (!event.getResult().isAllowed()) {
            return null;
        }
        Player player = event.getPlayer();
        VelocityLoginSession session = plugin.getSession().get(player.getRemoteAddress());
        if (session == null || session.getProfile() == null
                || session.isProfileSavedBeforeAdmission()
                || plugin.getCore().getAuthPluginHook() != null) {
            return null;
        }
        return EventTask.withContinuation(continuation -> {
            AtomicBoolean finished = new AtomicBoolean(false);
            AtomicBoolean denied = new AtomicBoolean(false);
            Runnable resume = () -> resumeOnce(continuation, finished);
            Runnable deny = () -> {
                if (denied.compareAndSet(false, true)) {
                    if (event.getResult().isAllowed()) {
                        event.setResult(ServerPreConnectEvent.ServerResult.denied());
                    }
                    player.disconnect(LegacyComponentSerializer.legacyAmpersand()
                            .deserialize(plugin.getCore().getMessage("profile-save-failed")));
                }
            };
            try {
                CompletableFuture<Void> scheduled = plugin.getScheduler().runAsync(() -> {
                    try {
                        LoginProfilePersistence.saveBeforeAdmission(plugin.getCore().getStorage(), plugin.getLog(),
                                session, player.getUsername(), player.isOnlineMode(), deny);
                    } catch (Exception saveError) {
                        plugin.getLog().error("Error saving login profile for {} before admission",
                                player.getUsername(), saveError);
                        deny.run();
                    } finally {
                        resume.run();
                    }
                });
                if (scheduled == null) {
                    throw new IllegalStateException("Login profile save task was not scheduled");
                }
                scheduled.whenComplete((unused, error) -> {
                    if (!finished.get()) {
                        plugin.getLog().error("Login profile save for {} did not complete before admission",
                                player.getUsername(), error);
                        deny.run();
                        resume.run();
                    }
                });
            } catch (RuntimeException scheduleError) {
                plugin.getLog().error("Could not schedule login profile save for {} before admission",
                        player.getUsername(), scheduleError);
                deny.run();
                resume.run();
            }
        });
    }

    @Subscribe(order = PostOrder.LAST)
    public void refreshBedrockClaim(ServerPreConnectEvent event) {
        Player player = event.getPlayer();
        BedrockClaim claim = !player.isOnlineMode() && plugin.hasFloodgate()
                ? FloodgateAccess.claim(plugin, player) : null;
        if (claim == null) {
            return;
        }
        List<Property> properties = new ArrayList<>(player.getGameProfileProperties());
        properties.removeIf(property -> BedrockClaim.PROPERTY_NAME.equals(property.getName()));
        properties.add(new Property(BedrockClaim.PROPERTY_NAME,
                claim.encode(plugin.getProxyId(), plugin.getCore().getClaimKeys()), ""));
        player.setGameProfileProperties(properties);
    }

    @Subscribe(order = PostOrder.LAST)
    public void refreshIdentityClaim(ServerPreConnectEvent event) {
        Player player = event.getPlayer();
        VelocityLoginSession session = plugin.getSession().get(player.getRemoteAddress());
        IdentityClaim identity = session == null ? null : session.getForwardingIdentity();
        if (identity == null || !identity.getPlayerName().equals(player.getUsername())
                || !identity.getForwardedUuid().equals(player.getUniqueId())
                || player.isOnlineMode() != (identity.getDecision() == IdentityClaim.Decision.PREMIUM_VERIFIED)) {
            return;
        }

        // Only the login session supplies facts. Never renew claims read from mutable profile properties.
        IdentityClaim fresh = new IdentityClaim(identity.getDecision(), identity.getPlayerName(),
                identity.getForwardedUuid(), identity.getVerifiedMojangUuid(), identity.getFacts(),
                null, System.currentTimeMillis(), UUID.randomUUID());
        List<Property> properties = new ArrayList<>(player.getGameProfileProperties());
        properties.removeIf(property -> ForwardingAttributes.IDENTITY.equals(property.getName())
                || ForwardingAttributes.IDENTITY_SIGNATURE.equals(property.getName()));
        addSignedIdentity(properties, fresh);
        player.setGameProfileProperties(properties);
    }

    private void attachIdentityClaim(GameProfileRequestEvent event, VelocityLoginSession session) {
        GameProfile profile = event.getGameProfile();
        UUID forwardedUuid = profile.getId();
        if (forwardedUuid == null) {
            throw new IllegalArgumentException("Cannot attach identity claim without a forwarded UUID");
        }

        // Clear any profile property with our reserved names. Exactly one value may be
        // forwarded; malformed or repeated values must never survive as an alternate claim.
        List<Property> properties = new ArrayList<>(profile.getProperties().size());
        for (Property property : profile.getProperties()) {
            if (!ForwardingAttributes.IDENTITY.equals(property.getName())
                    && !ForwardingAttributes.IDENTITY_SIGNATURE.equals(property.getName())
                    && !CrackedNoticeClaim.PROPERTY_NAME.equals(property.getName())) {
                properties.add(property);
            }
        }
        IdentityClaim claim;
        try {
            boolean bedrock = plugin.hasFloodgate()
                    && FloodgateAccess.correctUsername(plugin, event.getConnection()) != null;
            if (session != null) {
                // observation facts + upgrade consent, computed from the record state
                // this connection saw at login time
                session.computeFacts(plugin.getCore());
            }
            claim = IdentityDecisionPolicy.decide(session, event.isOnlineMode(), bedrock,
                    (boolean) plugin.getCore().getConfig().get("premiumUuid"),
                    plugin.getCore().getConfig().getBoolean("autoLogin"),
                    profile.getName(), forwardedUuid);
        } catch (IllegalArgumentException invalidProfile) {
            throw new IllegalArgumentException("Cannot attach identity claim for an invalid profile", invalidProfile);
        }
        addSignedIdentity(properties, claim);
        if (claim.getDecision() == IdentityClaim.Decision.OFFLINE && claim.isSameNameCracked()) {
            try {
                CrackedNoticeClaim notice = plugin.getCrackedNoticeDelivery().prepare(
                        event.getConnection(), profile.getName(), forwardedUuid);
                if (notice != null) {
                    properties.add(new Property(CrackedNoticeClaim.PROPERTY_NAME, notice.encode(), ""));
                }
            } catch (RuntimeException unavailable) {
                // Notification failures must not interfere with the identity claim or authentication.
                plugin.getLog().warn("Could not attach the optional cracked notice for {}", profile.getName());
            }
        }
        event.setGameProfile(profile.withProperties(properties));
        if (session != null && claim.getDecision() != IdentityClaim.Decision.UNDECIDED) {
            session.setForwardingIdentity(claim);
        }
    }

    private void addSignedIdentity(List<Property> properties, IdentityClaim claim) {
        String identityValue = claim.encode();
        properties.add(new Property(ForwardingAttributes.IDENTITY, identityValue, ""));
        // Legacy and BungeeGuard forwarding need a separate HMAC over the exact encoded value.
        properties.add(new Property(ForwardingAttributes.IDENTITY_SIGNATURE,
                plugin.getCore().getClaimKeys() == null ? IdentityClaim.sign(identityValue, plugin.getProxyId())
                        : plugin.getCore().getClaimKeys().signJava(identityValue, plugin.getProxyId()), ""));
    }

    private List<GameProfile.Property> removeSkin(Collection<Property> oldProperties) {
        List<GameProfile.Property> newProperties = new ArrayList<>(oldProperties.size());
        for (GameProfile.Property property : oldProperties) {
            if (!"textures".equals(property.getName())) {
                newProperties.add(property);
            }
        }

        return newProperties;
    }

    @Subscribe
    public EventTask onServerConnected(ServerConnectedEvent serverConnectedEvent) {
        Player player = serverConnectedEvent.getPlayer();
        RegisteredServer server = serverConnectedEvent.getServer();

        if (plugin.hasFloodgate() && plugin.getFloodgateService().isBedrockPlayer(player.getUniqueId())) {
            // The conflict check may contact Mojang. Keep account actions behind its result.
            return EventTask.async(() -> {
                if (!player.isActive()) {
                    return;
                }
                PlayerLoginSource source = new PlayerLoginSource(player);
                plugin.getFloodgateService().performChecks(player.getUsername(), source);
                if (!source.rejected && player.isActive()) {
                    handleServerConnection(player, server);
                }
            });
        }
        handleServerConnection(player, server);
        return null;
    }

    private void handleServerConnection(Player player, RegisteredServer server) {
        if (plugin.hasFloodgate() && FloodgateAccess.authenticate(plugin, player, server)) {
            return;
        }

        VelocityLoginSession session = plugin.getSession().get(player.getRemoteAddress());
        if (session == null) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("No active login session found on server connect for {}", player.getUsername());
            }
            return;
        }
        if (!player.isOnlineMode() && session.getIdentityDecision() == IdentityClaim.Decision.OFFLINE) {
            plugin.getScheduler().runAsync(() -> plugin.getCrackedNoticeDelivery().deliver(player, server));
        }

        // delay sending force command, because Paper will process the login event asynchronously
        // In this case it means that the force command (plugin message) is already received and processed while
        // player is still in the login phase and reported to be offline.
        Runnable loginTask = new ForceLoginTask(plugin.getCore(), player, server, session);

        // Delay at least one second, otherwise the login command can be missed
        plugin.getScheduler().runAsyncDelayed(loginTask, Duration.ofSeconds(1));
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent disconnectEvent) {
        Player player = disconnectEvent.getPlayer();
        // an unfinished verification is settled by the core instead of being
        // dropped: the proxy's own rejection is only visible as this disconnect
        plugin.getCrackedNoticeDelivery().disconnected(player);
        plugin.getCore().getPendingConfirms().remove(player.getUniqueId());

        plugin.getSession().remove(player.getRemoteAddress());
    }

    /** LoginSource adapter for a Bedrock player already connected to the proxy. */
    private static final class PlayerLoginSource implements LoginSource {

        private final Player player;
        private boolean rejected;

        private PlayerLoginSource(Player player) {
            this.player = player;
        }

        @Override
        public void enableOnlinemode() {
            // Velocity already handled the Java side; the interface method is unused here.
        }

        @Override
        public void kick(String message) {
            rejected = true;
            player.disconnect(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
        }

        @Override
        public InetSocketAddress getAddress() {
            return player.getRemoteAddress();
        }
    }
}
