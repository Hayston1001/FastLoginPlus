/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.github.hayston1001.fastloginplus.fabric.protocol.IdentityClaim;
import com.github.hayston1001.fastloginplus.fabric.protocol.IdentityClaimReplayCache;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.permissions.Permissions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static net.minecraft.commands.Commands.literal;

/**
 * Validates an authenticated forwarding claim before configuration and applies
 * the verified EasyAuth account API at the start of play.
 */
public final class FastLoginFabric implements ModInitializer {

    private static final Logger LOGGER = LoggerFactory.getLogger("fastloginplus_fabric");
    private static ScheduledExecutorService updateExecutor;
    private static final FabricBedrockLogin BEDROCK_LOGIN = new FabricBedrockLogin();
    private static final IdentityClaimReplayCache JAVA_NONCES = new IdentityClaimReplayCache(
            IdentityClaimReplayCache.DEFAULT_CAPACITY,
            IdentityClaim.MAX_AGE_MILLIS + IdentityClaim.MAX_CLOCK_SKEW_MILLIS);
    private static final Map<Connection, JavaAttempt> JAVA_LOGINS =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<Connection, AccountTask> CONFIGURING =
            Collections.synchronizedMap(new IdentityHashMap<>());

    @Override
    public void onInitialize() {
        LOGGER.info("FastLoginPlus Fabric {} | EasyAuth {}",
                modVersion("fastloginplus_fabric"), modVersion("easyauth"));
        EasyAuth344Bridge bridge = new EasyAuth344Bridge();
        LOGGER.info("Fabric Bedrock auto-login requires a signed proxy claim "
                + "and an existing completed EasyAuth account.");
        FabricCrackedNotice crackedNotice = new FabricCrackedNotice();
        crackedNotice.register();
        BindingConsentWriter.register();
        DeleteConsentWriter.register();
        FabricFeedbackReceiver.register();
        CommandRegistrationCallback.EVENT.register((dispatcher, dedicated, environment) ->
                registerCommands(dispatcher, bridge));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            checkStartupPolicy(bridge);
            try {
                FabricConfig.StartupSettings settings = FabricConfig.loadAtStartup();
                FabricConfig.warnIfUntrusted(settings);
                scheduleUpdateCheck(settings);
            } catch (RuntimeException unreadable) {
                // never fail the server start over our own settings
                LOGGER.warn("Fabric configuration could not be read: {}", unreadable.getMessage());
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stopUpdateCheck());
        ServerConfigurationConnectionEvents.BEFORE_CONFIGURE.register((listener, server) ->
                queueConfiguration(listener, server, bridge, crackedNotice));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                onJoin(handler, bridge, crackedNotice));
        ServerConfigurationConnectionEvents.DISCONNECT.register((handler, server) ->
                disconnect(handler.getPacketContext().orElseThrow(PacketContext.CONNECTION)));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                disconnect(handler.getPacketContext().orElseThrow(PacketContext.CONNECTION)));
    }

    static void disconnect(Connection connection) {
        CONFIGURING.remove(connection);
        JAVA_LOGINS.remove(connection);
        BEDROCK_LOGIN.disconnect(connection);
    }

    static void checkStartupPolicy(EasyAuth344Bridge bridge) {
        try {
            bridge.guardStorage();
            bridge.verifyPolicy();
            bridge.warnUnverifiedStorage();
        } catch (RuntimeException unavailable) {
            LOGGER.error("EasyAuth is unavailable. Logins will be rejected until checks pass.", unavailable);
        }
    }

    static void queueConfiguration(ServerConfigurationPacketListenerImpl listener, MinecraftServer server,
                                   EasyAuth344Bridge bridge, FabricCrackedNotice notice) {
        Connection connection = listener.getPacketContext().orElseThrow(PacketContext.CONNECTION);
        disconnect(connection);
        AccountTask task = new AccountTask(connection, listener, server, bridge, notice);
        CONFIGURING.put(connection, task);
        try {
            listener.addTask(task);
        } catch (RuntimeException failure) {
            task.reject(failure);
        }
    }

    // Fabric holds configuration open until this connection's server-thread checks succeed.
    private record AccountTask(Connection connection, ServerConfigurationPacketListenerImpl listener,
                               MinecraftServer server, EasyAuth344Bridge bridge, FabricCrackedNotice notice)
            implements ConfigurationTask {
        private static final Type TYPE = new Type("fastloginplus:account");

        @Override
        public Type type() {
            return TYPE;
        }

        @Override
        public void start(Consumer<Packet<?>> sender) {
            try {
                server.execute(this::check);
            } catch (RuntimeException failure) {
                reject(failure);
            }
        }

        private void check() {
            if (CONFIGURING.get(connection) != this) {
                return;
            }
            try {
                if (listener.isAcceptingMessages() && beforeConfigure(listener, server, bridge, notice)
                        && CONFIGURING.get(connection) == this && listener.isAcceptingMessages()) {
                    listener.completeTask(TYPE);
                }
            } catch (RuntimeException failure) {
                reject(failure);
            } finally {
                clear();
            }
        }

        private void clear() {
            synchronized (CONFIGURING) {
                if (CONFIGURING.get(connection) == this) {
                    CONFIGURING.remove(connection);
                }
            }
        }

        private void reject(RuntimeException failure) {
            if (CONFIGURING.get(connection) == this) {
                disconnect(connection);
                FabricLoginFailure.reject(LOGGER, listener.getOwner().name(), failure, listener::disconnect);
            }
        }
    }

    static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher, EasyAuth344Bridge bridge) {
        dispatcher.register(literal("flp")
                        .then(literal("premium").executes(context -> {
                            var player = context.getSource().getPlayerOrException();
                            try {
                                bridge.beginBinding(player, parseClaim(player.getGameProfile()));
                                return 1;
                            } catch (RuntimeException rejected) {
                                LOGGER.warn("Premium binding rejected for {}",
                                        player.getGameProfile().name(), rejected);
                                FabricMessages.send(player::sendSystemMessage,
                                        FabricMessages.reason(player, rejected, "auth-unavailable"));
                                return 0;
                            }
                        }).then(adminPlayerArgument()
                                .executes(context -> adminPremium(context.getSource(),
                                        StringArgumentType.getString(context, "player"), bridge))))
                        .then(literal("cracked").executes(context -> {
                            var source = context.getSource();
                            if (!source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
                                reply(source, "admin-command-permission");
                                return 0;
                            }
                            bridge.cracked(source.getPlayerOrException());
                            return 1;
                        }).then(adminPlayerArgument().executes(context -> adminAccountCommand(context.getSource(),
                                StringArgumentType.getString(context, "player"), bridge, false))))
                        .then(literal("delete").then(adminPlayerArgument().executes(context ->
                                adminAccountCommand(context.getSource(),
                                        StringArgumentType.getString(context, "player"), bridge, true)))));
    }

    private static void reply(CommandSourceStack source, String key) {
        FabricMessages.send(message -> source.sendSuccess(() -> message, false),
                FabricMessages.forPlayer(source.getPlayer(), key));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> adminPlayerArgument() {
        return RequiredArgumentBuilder.<CommandSourceStack, String>argument("player", FabricCommandArguments.word())
                .suggests(FabricCommandArguments.adminPlayerSuggestions());
    }

    private static int adminAccountCommand(CommandSourceStack source, String name,
                                           EasyAuth344Bridge bridge, boolean delete) {
        if (!source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            reply(source, "admin-command-permission");
            return 0;
        }
        var carrier = source.getPlayer();
        if (carrier == null) {
            var players = source.getServer().getPlayerList().getPlayers();
            if (players.isEmpty()) {
                reply(source, "admin-command-no-carrier");
                return 0;
            }
            carrier = players.getFirst();
        }
        if (delete) {
            bridge.adminDelete(carrier, name, source.getTextName(), source.getPlayer(),
                    message -> source.sendSuccess(() -> message, false));
        } else {
            bridge.adminCracked(carrier, name, source.getTextName(), source.getPlayer(),
                    message -> source.sendSuccess(() -> message, false));
        }
        return 1;
    }

    private static int adminPremium(CommandSourceStack source, String targetName, EasyAuth344Bridge bridge) {
        if (!source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            reply(source, "admin-command-permission");
            return 0;
        }
        var carrier = source.getPlayer();
        if (carrier == null) {
            var players = source.getServer().getPlayerList().getPlayers();
            if (players.isEmpty()) {
                reply(source, "admin-command-no-carrier");
                return 0;
            }
            carrier = players.getFirst();
        }
        bridge.adminPremium(carrier, targetName, source.getTextName(), source.getPlayer(),
                message -> source.sendSuccess(() -> message, false));
        return 1;
    }

    static boolean beforeConfigure(ServerConfigurationPacketListenerImpl listener, MinecraftServer server,
                                EasyAuth344Bridge bridge, FabricCrackedNotice crackedNotice) {
        return beforeConfigure(listener, server, bridge, crackedNotice, System.currentTimeMillis());
    }

    static boolean beforeConfigure(ServerConfigurationPacketListenerImpl listener, MinecraftServer server,
                                EasyAuth344Bridge bridge, FabricCrackedNotice crackedNotice, long now) {
        GameProfile profile = listener.getOwner();
        Connection connection = listener.getPacketContext().orElseThrow(PacketContext.CONNECTION);
        JAVA_LOGINS.remove(connection);
        BEDROCK_LOGIN.disconnect(connection);
        if (FabricBedrockLogin.hasClaim(profile)) {
            try {
                String allowedProxyIds;
                try {
                    allowedProxyIds = FabricConfig.startup().allowedProxyIds();
                } catch (RuntimeException unavailable) {
                    throw new AuthUnavailableException("Fabric configuration is unavailable", unavailable);
                }
                BEDROCK_LOGIN.capture(connection, profile, allowedProxyIds, now,
                        () -> bridge.beforeBedrock(server, profile.name(), profile.id()));
                return true;
            } catch (RuntimeException failure) {
                FabricLoginFailure.reject(LOGGER, profile.name(), failure, listener::disconnect);
                return false;
            }
        }
        if (BedrockBoundary.isBedrock(profile.name(), profile.id())) {
            if (FabricConfig.isDebug()) {
                LOGGER.info("Rejecting unsupported Bedrock/Floodgate identity: name={} uuid={}",
                        profile.name(), profile.id());
            }
            listener.disconnect(FabricMessages.text("bedrock-unsupported"));
            return false;
        }
        JavaAttempt attempt = new JavaAttempt();
        JAVA_LOGINS.put(connection, attempt);
        try {
            try {
                bridge.verifyPolicy();
            } catch (RuntimeException unavailable) {
                throw new AuthUnavailableException("EasyAuth policy check failed", unavailable);
            }
            VerifiedIdentity verified = parseVerifiedClaim(profile, now);
            IdentityClaim claim = verified.claim();
            if (claim.hasFreshness() && !JAVA_NONCES.register(claim.getNonce(), now)) {
                throw new IllegalArgumentException("Replayed identity claim or full replay cache");
            }
            bridge.beforeConfigure(server, claim);
            crackedNotice.beforeConfigure(listener, claim);
            if (FabricConfig.isDebug()) {
                LOGGER.info("Validated {} forwarding claim for {}; profile property names={}",
                        claim.getDecision(), profile.name(), profile.properties().keySet().size());
            }
            // Publish only to this attempt. Disconnect or replacement detaches it during account reads.
            attempt.verified = verified;
            return JAVA_LOGINS.get(connection) == attempt;
        } catch (RuntimeException failure) {
            JAVA_LOGINS.remove(connection, attempt);
            FabricLoginFailure.reject(LOGGER, profile.name(), failure, listener::disconnect);
            return false;
        }
    }

    static void onJoin(ServerGamePacketListenerImpl handler, EasyAuth344Bridge bridge,
                       FabricCrackedNotice crackedNotice) {
        GameProfile profile = handler.player.getGameProfile();
        if (FabricBedrockLogin.hasClaim(profile)) {
            try {
                var attempt = BEDROCK_LOGIN.take(handler.getPacketContext().orElseThrow(PacketContext.CONNECTION),
                        handler.player, profile);
                if (attempt != null) {
                    bridge.onBedrockJoin(handler.player, attempt.owner);
                }
            } catch (RuntimeException failure) {
                FabricLoginFailure.reject(LOGGER, profile.name(), failure, handler.player, handler::disconnect);
            }
            return;
        }
        if (BedrockBoundary.isBedrock(profile.name(), profile.id())) {
            if (FabricConfig.isDebug()) {
                LOGGER.info("Rejecting unsupported Bedrock/Floodgate identity: name={} uuid={}",
                        profile.name(), profile.id());
            }
            handler.disconnect(FabricMessages.forPlayer(handler.player, "bedrock-unsupported"));
            return;
        }
        try {
            Connection connection = handler.getPacketContext().orElseThrow(PacketContext.CONNECTION);
            JavaAttempt attempt = JAVA_LOGINS.remove(connection);
            VerifiedIdentity verified = attempt == null ? null : attempt.verified;
            if (verified == null || !verified.identity().equals(JavaIdentity.from(profile))) {
                throw new IllegalArgumentException("Missing or changed configured Java identity");
            }
            IdentityClaim claim = verified.claim();
            bridge.onJoin(handler.player, claim);
            crackedNotice.onJoin(handler.player, claim);
        } catch (RuntimeException failure) {
            FabricLoginFailure.reject(LOGGER, profile.name(), failure, handler.player, handler::disconnect);
        }
    }

    private static void scheduleUpdateCheck(FabricConfig.StartupSettings settings) {
        stopUpdateCheck();
        if (!settings.checkUpdate()) {
            return;
        }
        FabricUpdateChecker checker = new FabricUpdateChecker(
                LOGGER, modVersion("fastloginplus_fabric"), settings.debug());
        updateExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "FastLoginPlus update check");
            thread.setDaemon(true);
            return thread;
        });
        long intervalHours = Math.max(1, settings.updateCheckInterval());
        updateExecutor.scheduleWithFixedDelay(() -> {
            if (checker.checkForUpdates()) {
                String notice = FabricMessages.plain("update-available",
                        "%new%", checker.getLatestVersion(),
                        "%current%", checker.getCurrentVersion());
                if (!notice.isEmpty()) {
                    LOGGER.warn(notice);
                }
            }
        }, 3L, intervalHours * 3600L, TimeUnit.SECONDS);
    }

    private static void stopUpdateCheck() {
        ScheduledExecutorService executor = updateExecutor;
        updateExecutor = null;
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private static String modVersion(String id) {
        try {
            return FabricLoader.getInstance().getModContainer(id)
                    .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                    .filter(version -> !version.isBlank())
                    .orElse("unknown (unavailable)");
        } catch (RuntimeException unavailable) {
            return "unknown (unavailable)";
        }
    }

    static IdentityClaim parseClaim(GameProfile profile) {
        return JavaIdentity.from(profile).parse();
    }

    static IdentityClaim parseVerifiedClaim(GameProfile profile) {
        return parseVerifiedClaim(profile, System.currentTimeMillis()).claim();
    }

    private static VerifiedIdentity parseVerifiedClaim(GameProfile profile, long now) {
        JavaIdentity identity = JavaIdentity.from(profile);
        IdentityClaim claim = identity.parse();
        if (claim.hasFreshness() && !claim.isFresh(now)) {
            throw new IllegalArgumentException("Stale identity claim");
        }
        return new VerifiedIdentity(identity, claim);
    }

    private static final class JavaAttempt {
        private volatile VerifiedIdentity verified;
    }

    private record VerifiedIdentity(JavaIdentity identity, IdentityClaim claim) {
    }

    // Keep the exact signed bytes and signature presence, independent of unrelated profile properties.
    private record JavaIdentity(String name, UUID uuid, List<String> values, List<String> signatures) {
        static JavaIdentity from(GameProfile profile) {
            return new JavaIdentity(profile.name(), profile.id(),
                    profile.properties().get(IdentityClaim.PROPERTY_NAME).stream().map(Property::value).toList(),
                    profile.properties().get(IdentityClaim.SIGNATURE_PROPERTY_NAME).stream()
                            .map(Property::value).toList());
        }

        IdentityClaim parse() {
            IdentityClaim claim = IdentityClaim.parseForFabric(values, name, uuid);
            if (FabricConfig.claimKeys() != null && !claim.hasFreshness()) {
                throw new IllegalArgumentException("Missing identity claim freshness");
            }
            verifySignature(values.get(0), signatures);
            return claim;
        }
    }

    /**
     * Verifies the proxy signature when the profile carries one. A missing signature keeps
     * the FabricProxy-Lite transport as the trust anchor, the same split the
     * classic backends use for signed forwarding.
     *
     * @param value exact encoded claim the signature covers
     * @param signatures values of the signature property
     */
    private static void verifySignature(String value, List<String> signatures) {
        var keys = FabricConfig.claimKeys();
        if (keys == null && signatures.isEmpty()) {
            return;
        }
        if (signatures.size() != 1) {
            throw new IllegalArgumentException("Expected one identity claim signature");
        }
        String configured;
        try {
            configured = FabricConfig.startup().allowedProxyIds();
        } catch (RuntimeException unavailable) {
            throw new IllegalStateException("Proxy trust list is unavailable", unavailable);
        }
        if (keys != null) {
            if (!keys.verifyJava(value, signatures.get(0), FabricBedrockLogin.allowedProxyIds(configured))) {
                throw new IllegalArgumentException("Unauthenticated identity claim");
            }
            return;
        }
        boolean valid = false;
        for (String entry : configured.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                valid |= IdentityClaim.verifySignature(value, signatures.get(0), java.util.UUID.fromString(trimmed));
            } catch (IllegalArgumentException malformedEntry) {
                // a broken allowlist entry must not make another entry match
            }
        }
        if (!valid) {
            throw new IllegalArgumentException("Unauthenticated identity claim");
        }
    }
}
