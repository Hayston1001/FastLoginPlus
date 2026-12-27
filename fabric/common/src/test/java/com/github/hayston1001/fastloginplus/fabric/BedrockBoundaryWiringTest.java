/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.github.hayston1001.fastloginplus.fabric.protocol.IdentityClaim;
import com.google.common.collect.ArrayListMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.SharedConstants;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class BedrockBoundaryWiringTest {
    private final EasyAuth344Bridge bridge = mock(EasyAuth344Bridge.class);
    private final FabricCrackedNotice notice = mock(FabricCrackedNotice.class);
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final PacketContext context = context();

    static PacketContext context() {
        var context = mock(PacketContext.class);
        var connection = mock(Connection.class);
        when(context.orElseThrow(PacketContext.CONNECTION)).thenReturn(connection);
        return context;
    }

    static ServerConfigurationPacketListenerImpl listener(GameProfile profile, PacketContext context) {
        var listener = mock(ServerConfigurationPacketListenerImpl.class);
        when(listener.getOwner()).thenReturn(profile);
        when(listener.getPacketContext()).thenReturn(context);
        return listener;
    }

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    static Stream<GameProfile> bedrockProfiles() {
        // Neither profile has a claim. The refusal must precede parsing and EasyAuth policy checks.
        return Stream.of(new GameProfile(UUID.fromString("00000000-0000-0000-0009-01eed05d107b"), "Name"),
                new GameProfile(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), ".Name"));
    }

    static Stream<GameProfile> javaProfiles() {
        String name = "Name";
        UUID offline = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        UUID premium = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        return Stream.of(withClaim(new IdentityClaim(IdentityClaim.Decision.OFFLINE, name, offline, null)),
                withClaim(new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED, name, premium, premium)),
                withClaim(new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED, name, offline, premium)));
    }

    @Test
    void queuedChecksIgnoreDisconnectedAttemptAndCompleteOnlyTheReconnect() {
        GameProfile profile = javaProfiles().findFirst().orElseThrow();
        var first = listener(profile, context);
        var second = listener(profile, context);
        when(first.isAcceptingMessages()).thenReturn(true);
        when(second.isAcceptingMessages()).thenReturn(true);
        var tasks = org.mockito.ArgumentCaptor.forClass(ConfigurationTask.class);
        var checks = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        FastLoginFabric.queueConfiguration(first, server, bridge, notice);
        verify(first).addTask(tasks.capture());
        tasks.getValue().start(packet -> { });
        FastLoginFabric.disconnect(context.orElseThrow(PacketContext.CONNECTION));
        FastLoginFabric.queueConfiguration(second, server, bridge, notice);
        verify(second).addTask(tasks.capture());
        tasks.getValue().start(packet -> { });
        verify(server, org.mockito.Mockito.times(2)).execute(checks.capture());
        verifyNoInteractions(bridge, notice);
        checks.getAllValues().getFirst().run();
        verifyNoInteractions(bridge, notice);
        verify(first, never()).completeTask(any());
        checks.getValue().run();
        verify(bridge).verifyPolicy();
        verify(second).completeTask(tasks.getValue().type());
        FastLoginFabric.disconnect(context.orElseThrow(PacketContext.CONNECTION));
    }

    @Test
    void policyFailureAllowsStartupButCannotCompleteConfiguration() {
        doThrow(new IllegalStateException("invalid policy")).when(bridge).verifyPolicy();
        FastLoginFabric.checkStartupPolicy(bridge);
        var listener = listener(javaProfiles().findFirst().orElseThrow(), context);
        when(listener.isAcceptingMessages()).thenReturn(true);
        var task = org.mockito.ArgumentCaptor.forClass(ConfigurationTask.class);
        var check = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        FastLoginFabric.queueConfiguration(listener, server, bridge, notice);
        verify(listener).addTask(task.capture());
        task.getValue().start(packet -> { });
        verify(server).execute(check.capture());
        check.getValue().run();
        verify(listener).disconnect(any(Component.class));
        verify(listener, never()).completeTask(any());
        verify(bridge, never()).beforeConfigure(any(), any());
        verifyNoInteractions(notice);
    }

    @Test
    void failedDispatchDoesNotRunChecksOrAdvanceConfiguration() {
        doThrow(new java.util.concurrent.RejectedExecutionException()).when(server).execute(any(Runnable.class));
        var listener = listener(javaProfiles().findFirst().orElseThrow(), context);
        var task = org.mockito.ArgumentCaptor.forClass(ConfigurationTask.class);
        FastLoginFabric.queueConfiguration(listener, server, bridge, notice);
        verify(listener).addTask(task.capture());
        task.getValue().start(packet -> { });
        verify(listener).disconnect(any(Component.class));
        verify(listener, never()).completeTask(any());
        verifyNoInteractions(bridge, notice);
    }

    @Test
    void startupGuardFailureDoesNotEscape() {
        doThrow(new IllegalStateException("storage unavailable")).when(bridge).guardStorage();
        FastLoginFabric.checkStartupPolicy(bridge);
        verify(bridge).guardStorage();
        verify(bridge, never()).verifyPolicy();
        verify(bridge, never()).warnUnverifiedStorage();
    }

    @ParameterizedTest
    @MethodSource("bedrockProfiles")
    void configureRefusesBedrockOnceBeforeClaimsAndAccountChecks(GameProfile profile) {
        var listener = listener(profile, context);
        Component reason = Component.literal("Bedrock unsupported");
        try (var messages = mockStatic(FabricMessages.class)) {
            messages.when(() -> FabricMessages.text("bedrock-unsupported")).thenReturn(reason);
            FastLoginFabric.beforeConfigure(listener, server, bridge, notice);
            verify(listener).disconnect(reason);
            verify(listener).getOwner();
            verify(listener).getPacketContext();
            verifyNoMoreInteractions(listener);
            messages.verify(() -> FabricMessages.text("bedrock-unsupported"));
            messages.verifyNoMoreInteractions();
            verifyNoInteractions(bridge, notice, server);
        }
    }

    @ParameterizedTest
    @MethodSource("bedrockProfiles")
    void loginFallbackRefusesBedrockOnceBeforeClaimsAndAccountChecks(GameProfile profile) {
        ServerGamePacketListenerImpl handler = handler(profile);
        Component reason = Component.literal("Bedrock unsupported");
        try (var messages = mockStatic(FabricMessages.class)) {
            messages.when(() -> FabricMessages.forPlayer(handler.player, "bedrock-unsupported")).thenReturn(reason);
            FastLoginFabric.onJoin(handler, bridge, notice);
            verify(handler).disconnect(reason);
            verifyNoMoreInteractions(handler);
            messages.verify(() -> FabricMessages.forPlayer(handler.player, "bedrock-unsupported"));
            messages.verifyNoMoreInteractions();
            verifyNoInteractions(bridge, notice, server);
        }
    }

    @ParameterizedTest
    @MethodSource("javaProfiles")
    void configurePreservesValidJavaClaimsWithoutDisconnecting(GameProfile profile) {
        var listener = listener(profile, context);
        try (var messages = mockStatic(FabricMessages.class)) {
            FastLoginFabric.beforeConfigure(listener, server, bridge, notice);
            verify(listener, never()).disconnect(any(Component.class));
            verify(bridge).verifyPolicy();
            var claim = org.mockito.ArgumentCaptor.forClass(IdentityClaim.class);
            verify(bridge).beforeConfigure(org.mockito.ArgumentMatchers.eq(server), claim.capture());
            assertEquals(FastLoginFabric.parseClaim(profile).encode(), claim.getValue().encode());
            verify(notice).beforeConfigure(listener, claim.getValue());
            FastLoginFabric.disconnect(context.orElseThrow(PacketContext.CONNECTION));
            messages.verifyNoInteractions();
        }
    }

    @ParameterizedTest
    @MethodSource("javaProfiles")
    void loginPreservesValidJavaClaimsWithoutDisconnecting(GameProfile profile) {
        ServerGamePacketListenerImpl handler = handler(profile);
        try (var messages = mockStatic(FabricMessages.class)) {
            FastLoginFabric.beforeConfigure(listener(profile, context), server, bridge, notice);
            FastLoginFabric.onJoin(handler, bridge, notice);
            verify(handler, never()).disconnect(any(Component.class));
            var claim = org.mockito.ArgumentCaptor.forClass(IdentityClaim.class);
            verify(bridge).onJoin(org.mockito.ArgumentMatchers.eq(handler.player), claim.capture());
            assertEquals(FastLoginFabric.parseClaim(profile).encode(), claim.getValue().encode());
            verify(notice).onJoin(handler.player, claim.getValue());
            messages.verifyNoInteractions();
        }
    }

    @Test
    void slowConfigurationKeepsSignedIdentityButNewConnectionMustStillBeFresh() {
        long issued = System.currentTimeMillis() - IdentityClaim.MAX_AGE_MILLIS - 10_000;
        var claim = FabricClaimVerificationTest.claim(issued);
        var profile = FabricClaimVerificationTest.profile(claim,
                IdentityClaim.sign(claim.encode(), FabricBedrockLoginTest.PROXY));
        var handler = handler(profile);
        try (var config = mockStatic(FabricConfig.class)) {
            config.when(FabricConfig::startup).thenReturn(
                    new FabricConfig.StartupSettings(FabricBedrockLoginTest.PROXY.toString()));
            FastLoginFabric.beforeConfigure(listener(profile, context), server, bridge, notice, issued);
            FastLoginFabric.onJoin(handler, bridge, notice);
            verify(bridge).onJoin(org.mockito.ArgumentMatchers.eq(handler.player), any());
            verify(handler, never()).disconnect(any(Component.class));

            var next = listener(profile, context());
            FastLoginFabric.beforeConfigure(next, server, bridge, notice);
            verify(next).disconnect(any(Component.class));
        }
    }

    @Test
    void switchingRequiresANewNonceEvenWithinTheFreshnessWindow() {
        long now = System.currentTimeMillis();
        var original = FabricClaimVerificationTest.claim(now);
        var renewed = FabricClaimVerificationTest.claim(now);
        var first = FabricClaimVerificationTest.profile(original,
                IdentityClaim.sign(original.encode(), FabricBedrockLoginTest.PROXY));
        var second = FabricClaimVerificationTest.profile(renewed,
                IdentityClaim.sign(renewed.encode(), FabricBedrockLoginTest.PROXY));
        try (var config = mockStatic(FabricConfig.class)) {
            config.when(FabricConfig::startup).thenReturn(
                    new FabricConfig.StartupSettings(FabricBedrockLoginTest.PROXY.toString()));
            var initial = listener(first, context);
            FastLoginFabric.beforeConfigure(initial, server, bridge, notice, now);
            verify(initial, never()).disconnect(any(Component.class));
            FastLoginFabric.disconnect(context.orElseThrow(PacketContext.CONNECTION));

            var replay = listener(first, context());
            FastLoginFabric.beforeConfigure(replay, server, bridge, notice, now);
            verify(replay).disconnect(any(Component.class));
            verify(bridge).beforeConfigure(any(), any());

            var nextContext = context();
            var next = listener(second, nextContext);
            FastLoginFabric.beforeConfigure(next, server, bridge, notice, now);
            verify(next, never()).disconnect(any(Component.class));
            verify(notice).beforeConfigure(org.mockito.ArgumentMatchers.eq(next), any());
            FastLoginFabric.disconnect(nextContext.orElseThrow(PacketContext.CONNECTION));
        }
    }

    @Test
    void missingDisconnectedOrChangedIdentityCannotJoin() {
        var claim = FabricClaimVerificationTest.claim(System.currentTimeMillis());
        var profile = withClaim(claim);
        var handler = handler(profile);
        FastLoginFabric.onJoin(handler, bridge, notice);
        verify(handler).disconnect(any(Component.class));
        verifyNoInteractions(bridge, notice);

        FastLoginFabric.beforeConfigure(listener(profile, context), server, bridge, notice);
        FastLoginFabric.disconnect(context.orElseThrow(PacketContext.CONNECTION));
        var disconnected = handler(profile);
        FastLoginFabric.onJoin(disconnected, bridge, notice);
        verify(disconnected).disconnect(any(Component.class));

        for (int change = 0; change < 4; change++) {
            var fresh = FabricClaimVerificationTest.claim(System.currentTimeMillis());
            var current = withClaim(fresh);
            var changed = switch (change) {
                case 0 -> new GameProfile(current.id(), "Other", current.properties());
                case 1 -> new GameProfile(UUID.randomUUID(), current.name(), current.properties());
                case 2 -> withClaim(FabricClaimVerificationTest.claim(System.currentTimeMillis()));
                default -> FabricClaimVerificationTest.profile(fresh,
                        IdentityClaim.sign(fresh.encode(), FabricBedrockLoginTest.PROXY));
            };
            var configured = listener(current, context);
            FastLoginFabric.beforeConfigure(configured, server, bridge, notice);
            verify(configured, never()).disconnect(any(Component.class));
            var replacement = handler(changed);
            FastLoginFabric.onJoin(replacement, bridge, notice);
            verify(replacement).disconnect(any(Component.class));
        }
        verify(bridge, never()).onJoin(any(), any());
    }

    @Test
    void malformedJavaClaimStillUsesInvalidIdentityDuringConfigure() {
        var listener = listener(new GameProfile(UUID.randomUUID(), "Name"), context);
        Component reason = Component.literal("Invalid identity");
        try (var messages = mockStatic(FabricMessages.class)) {
            messages.when(() -> FabricMessages.text("invalid-identity")).thenReturn(reason);
            FastLoginFabric.beforeConfigure(listener, server, bridge, notice);
            verify(listener).disconnect(reason);
            messages.verify(() -> FabricMessages.text("invalid-identity"));
            messages.verifyNoMoreInteractions();
            verify(bridge).verifyPolicy();
            verifyNoMoreInteractions(bridge);
            verifyNoInteractions(notice);
        }
    }

    @Test
    void relocatedPolicyStillRejectsArbitraryPremiumUuidRewrite() {
        UUID forwarded = UUID.fromString("12345678-1234-1234-1234-123456789abc");
        UUID premium = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        GameProfile profile = withClaim(new IdentityClaim(
                IdentityClaim.Decision.PREMIUM_VERIFIED, "Name", forwarded, premium));

        assertThrows(IllegalArgumentException.class, () -> FastLoginFabric.parseClaim(profile));
    }

    static GameProfile withClaim(IdentityClaim claim) {
        var properties = ArrayListMultimap.<String, Property>create();
        properties.put(IdentityClaim.PROPERTY_NAME, new Property(IdentityClaim.PROPERTY_NAME, claim.encode()));
        return new GameProfile(claim.getForwardedUuid(), claim.getPlayerName(), new PropertyMap(properties));
    }

    private ServerGamePacketListenerImpl handler(GameProfile profile) {
        ServerGamePacketListenerImpl handler = mock(ServerGamePacketListenerImpl.class);
        handler.player = mock(ServerPlayer.class);
        when(handler.getPacketContext()).thenReturn(context);
        when(handler.player.getGameProfile()).thenReturn(profile);
        return handler;
    }
}
