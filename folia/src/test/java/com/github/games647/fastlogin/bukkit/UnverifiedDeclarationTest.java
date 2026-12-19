/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.bukkit.listener.BungeeListener;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.message.LoginActionMessage;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.LoginMethodDecider;
import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.google.common.io.ByteStreams;
import io.papermc.paper.connection.PlayerConnection;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.Bukkit;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SuppressWarnings({"rawtypes", "unchecked"})
class UnverifiedDeclarationTest {
    private final UUID proxy = UUID.randomUUID();
    private final UUID uuid = UUID.nameUUIDFromBytes("OfflinePlayer:TestUser".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    private final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);
    private FastLoginBukkit plugin;
    private FastLoginCore core;
    private AuthPlugin hook;
    private BungeeManager manager;
    private Player player;
    private com.github.games647.fastlogin.bukkit.compat.AuthMePremiumIntegrator integrator;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(FastLoginBukkit.class, CALLS_REAL_METHODS);
        core = mock(FastLoginCore.class);
        hook = mock(AuthPlugin.class);
        manager = mock(BungeeManager.class);
        integrator = mock(com.github.games647.fastlogin.bukkit.compat.AuthMePremiumIntegrator.class);
        doReturn(true).when(plugin).isServerFullyStarted();
        set("authMe", new AuthMeIntegration(plugin, null, integrator));
        com.github.games647.fastlogin.core.shared.PendingRelayStore relays =
                mock(com.github.games647.fastlogin.core.shared.PendingRelayStore.class);
        when(relays.getToggle(anyString())).thenReturn(null);
        set("pendingRelayStore", relays);
        set("passwordNotices", com.google.common.cache.CacheBuilder.newBuilder().build());
        set("passwordNoticesByName", com.google.common.cache.CacheBuilder.newBuilder().build());
        set("core", core);
        set("logger", mock(Logger.class));
        set("bungeeManager", manager);
        set("proxyBedrockPreLogin", new ProxyBedrockPreLogin(plugin));
        set("preLoginAttestations", com.google.common.cache.CacheBuilder.newBuilder().weakKeys().build());
        set("legacyAdmissions", new LegacyAdmissions());
        set("crackedOverrides", new ConcurrentHashMap<String, Long>());
        doReturn(plugin).when(core).getPlugin();
        doReturn("FastLoginPlus").when(plugin).getName();
        doReturn(mock(FileConfiguration.class)).when(plugin).getConfig();
        doReturn(new ConcurrentHashMap<>()).when(plugin).getPremiumPlayers();
        when(core.getAuthPluginHook()).thenReturn(hook);
        when(core.getMessage("ownership-conflict")).thenReturn("ownership-conflict");
        when(manager.isEnabled()).thenReturn(true);
        when(manager.isSignedForwarding()).thenReturn(true);
        when(manager.isProxyAllowed(proxy)).thenReturn(true);
        when(manager.getAllowedProxyIds()).thenReturn(java.util.Collections.singleton(proxy));
        when(hook.inspectAccount("TestUser")).thenReturn(LoginMethodDecider.AccountState.PREMIUM_OWNED);
        player = mock(Player.class);
        when(player.getName()).thenReturn("TestUser");
        when(player.getUniqueId()).thenReturn(uuid);
        Player.Spigot spigot = mock(Player.Spigot.class);
        when(player.spigot()).thenReturn(spigot);
        when(spigot.getRawAddress()).thenReturn(address);
        doNothing().when(plugin).putSession(any(), any());
    }

    @Test
    void crackedOverrideIsCaseInsensitive() {
        plugin.markCrackedOverride("TeStUser");
        assertTrue(plugin.hasCrackedOverride("TESTUSER"));
        assertFalse(plugin.hasCrackedOverride("OtherUser"));
    }

    @Test
    void preLoginAttestationIsScopedToItsConnectionAddress() throws Exception {
        when(integrator.isAuthMePremiumEnabled()).thenReturn(true);
        when(plugin.getConfig().getBoolean("autoLogin")).thenReturn(true);
        UUID premium = UUID.randomUUID();
        Profile attested = new Profile(uuid, null, premium);
        Profile otherConnection = new Profile(uuid, null, null);
        InetSocketAddress otherAddress = new InetSocketAddress("127.0.0.1", 54321);
        plugin.recordPreLoginAttestation(address, attested);
        plugin.recordPreLoginAttestation(otherAddress, otherConnection);
        Method configure = FastLoginBukkit.class.getDeclaredMethod("onPlayerConfigure", Object.class);
        configure.setAccessible(true);
        configure.invoke(plugin, new ConfigureEvent(new ConfigureConnection(attested)));
        verify(integrator).markPlayerAsPremium("TestUser", premium);
    }

    private IdentityClaim.Facts facts() {
        return new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, false, true, false);
    }

    private byte[] message(UUID target) {
        LoginActionMessage message = new LoginActionMessage(LoginActionMessage.Type.CRACKED, "TestUser", proxy, null);
        message.setFacts(facts());
        message.setDeclaration(IdentityClaim.Decision.OFFLINE, target);
        com.google.common.io.ByteArrayDataOutput output = ByteStreams.newDataOutput();
        message.writeTo(output);
        return output.toByteArray();
    }

    @Test
    void lateUnverifiedDeclarationBuildsLockedSessionAndSchedulesRejection() {
        when(manager.didJoinEventFired(player)).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        EntityScheduler scheduler = mock(EntityScheduler.class);
        when(player.getScheduler()).thenReturn(scheduler);
        doAnswer(invocation -> {
            Consumer<ScheduledTask> action = invocation.getArgument(1);
            action.accept(mock(ScheduledTask.class));
            return null;
        }).when(scheduler).run(eq(plugin), any(), isNull());
        io.papermc.paper.threadedregions.scheduler.AsyncScheduler async =
                mock(io.papermc.paper.threadedregions.scheduler.AsyncScheduler.class);
        doAnswer(invocation -> {
            Consumer<ScheduledTask> action = invocation.getArgument(1);
            action.accept(mock(ScheduledTask.class));
            return null;
        }).when(async).runNow(eq(plugin), any());
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(async);
            new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player, message(uuid));
        }
        ArgumentCaptor<BukkitLoginSession> captured = ArgumentCaptor.forClass(BukkitLoginSession.class);
        verify(plugin).putSession(eq(address), captured.capture());
        BukkitLoginSession session = captured.getValue();
        assertFalse(session.isVerifiedPremium());
        assertNull(session.getUuid());
        assertEquals(IdentityClaim.Decision.OFFLINE, session.getIdentityDecision());
        assertEquals(com.github.games647.fastlogin.core.PremiumStatus.CRACKED,
                plugin.getPremiumPlayers().get(uuid));
        verify(player).kickPlayer("ownership-conflict");
        verify(hook, never()).forceLogin(any());
        verify(hook, never()).forceRegister(any(), anyString());
        verify(plugin, never()).getAuthMePremiumIntegrator();
    }

    @Test
    void wrongProxyOrWrongConnectionCannotApplyADeclaration() {
        when(manager.isProxyAllowed(proxy)).thenReturn(false);
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player, message(uuid));
        when(manager.isProxyAllowed(proxy)).thenReturn(true);
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player, message(UUID.randomUUID()));
        verify(plugin, never()).putSession(any(), any());
        verify(integrator, never()).applyProxyAutoLogin(anyBoolean());
        assertTrue(plugin.getPremiumPlayers().isEmpty());
    }

    @Test
    void configureOfflineClaimRejectsBeforeLegacyPremiumShortcuts() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        IdentityClaim claim = new IdentityClaim(IdentityClaim.Decision.OFFLINE, "TestUser", uuid, null, facts(), proxy, System.currentTimeMillis(), UUID.randomUUID());
        ConfigureConnection connection = new ConfigureConnection(new Profile(uuid, claim.encode(), null).signed(proxy));
        assertFalse(plugin.isUntrustedPremiumConnection(connection.getProfile(), "TestUser", uuid, address));
        Method configure = FastLoginBukkit.class.getDeclaredMethod("onPlayerConfigure", Object.class);
        configure.setAccessible(true);
        configure.invoke(plugin, new ConfigureEvent(connection));
        assertEquals(Component.text("ownership-conflict"), connection.reason);
        verify(core, never()).getResolver();
        verify(plugin, never()).getAuthMePremiumIntegrator();
        verify(integrator).applyProxyAutoLogin(false);
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
    }

    @Test
    void configureVerifiedPolicyOffSynchronizesBeforeAccountDecisionWithoutPremiumMarking() throws Exception {
        UUID mojang = UUID.randomUUID();
        IdentityClaim claim = new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED,
                "TestUser", mojang, mojang, facts(), proxy, System.currentTimeMillis(), UUID.randomUUID());
        ConfigureConnection connection = new ConfigureConnection(new Profile(mojang, claim.encode(), null));
        Method configure = FastLoginBukkit.class.getDeclaredMethod("onPlayerConfigure", Object.class);
        configure.setAccessible(true);
        configure.invoke(plugin, new ConfigureEvent(connection));
        org.mockito.InOrder order = inOrder(integrator, hook);
        order.verify(integrator).applyProxyAutoLogin(false);
        order.verify(hook).inspectAccount("TestUser");
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
        verify(plugin, never()).putSession(any(), any());
        verify(hook, never()).forceLogin(any());
    }

    @Test
    void configurePolicyOffPassesVerifiedUuidAndReleasesOnlyOnce() throws Exception {
        UUID mojang = UUID.randomUUID();
        IdentityClaim claim = new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED,
                "TestUser", uuid, mojang, facts(), proxy, System.currentTimeMillis(), UUID.randomUUID());
        ConfigureConnection connection = new ConfigureConnection(new Profile(uuid, claim.encode(), mojang));
        plugin.recordPreLoginAttestation(address, connection.getProfile());
        plugin.recordPreLoginAttestation(new InetSocketAddress("127.0.0.1", 12345), new Object());
        when(integrator.releaseUnusablePlaceholder("TestUser", mojang)).thenReturn(
                com.github.games647.fastlogin.bukkit.compat.AuthMePremiumIntegrator.ReleaseOutcome.RELEASED);
        Method configure = FastLoginBukkit.class.getDeclaredMethod("onPlayerConfigure", Object.class);
        configure.setAccessible(true);
        configure.invoke(plugin, new ConfigureEvent(connection));
        verify(integrator, times(1)).releaseUnusablePlaceholder("TestUser", mojang);
        verify(integrator).closePreJoinRegisterDialog(uuid, connection);
        verify(integrator).closePreJoinLoginDialog(uuid, connection);
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
        verify(plugin, never()).putSession(any(), any());
    }

    @Test
    void lateFactSynchronizesEvenWhenTheCarrierWasAlreadyAuthenticated() {
        when(player.hasMetadata("FastLoginPlus")).thenReturn(true);
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player, message(uuid));
        verify(integrator).applyProxyAutoLogin(false);
        verify(plugin, never()).putSession(any(), any());
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
    }

    @Test
    void enabledPolicyUsesTrueAndMissingOrLegacyFactsDoNotInventAPolicy() {
        plugin.synchronizeAuthMePremiumPolicy(null);
        plugin.synchronizeAuthMePremiumPolicy(IdentityClaim.Facts.defaults());
        verifyNoInteractions(integrator);
        plugin.synchronizeAuthMePremiumPolicy(new IdentityClaim.Facts(
                false, false, IdentityClaim.Consent.NO, true, true, false));
        verify(integrator).applyProxyAutoLogin(true);
    }

    @Test
    void authMeReloadReassertsTheRememberedPolicyAfterTheCommandNotInsideIt() {
        when(integrator.hasProxyAutoLoginPolicy()).thenReturn(true);
        io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler scheduler =
                mock(io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler.class);
        org.bukkit.event.server.ServerCommandEvent event = mock(org.bukkit.event.server.ServerCommandEvent.class);
        when(event.getCommand()).thenReturn("authme reload");
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getGlobalRegionScheduler).thenReturn(scheduler);
            new com.github.games647.fastlogin.bukkit.listener.AuthMeTakeoverListener(plugin).onConsoleCommand(event);
        }
        ArgumentCaptor<Consumer<ScheduledTask>> action = ArgumentCaptor.forClass(Consumer.class);
        verify(scheduler).runDelayed(eq(plugin), action.capture(), eq(1L));
        verify(integrator, never()).reassertProxyAutoLogin();
        verify(integrator, never()).pinProxyAutoLoginOff();
        action.getValue().accept(mock(ScheduledTask.class));
        verify(integrator).pinProxyAutoLoginOff();
        verify(integrator).reassertProxyAutoLogin();
    }

    @Test
    void unknownProxyPolicyStillReassertsTheIndependentReceiverPin() {
        io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler scheduler =
                mock(io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler.class);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getGlobalRegionScheduler).thenReturn(scheduler);
            plugin.reassertAuthMeTakeover("/authme reload while policy is unknown");
        }
        ArgumentCaptor<Consumer<ScheduledTask>> action = ArgumentCaptor.forClass(Consumer.class);
        verify(scheduler).runDelayed(eq(plugin), action.capture(), eq(1L));
        verify(integrator, never()).pinProxyAutoLoginOff();
        action.getValue().accept(mock(ScheduledTask.class));
        verify(integrator).pinProxyAutoLoginOff();
        verify(integrator, never()).reassertProxyAutoLogin();
        verify(integrator, never()).applyProxyAutoLogin(anyBoolean());
        verify(integrator, never()).unregisterPremiumPacketListener();
    }

    @Test
    void unsignedEarlyDeclarationRequiresAnAllowlistedSignature() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        when(manager.getAllowedProxyIds()).thenReturn(java.util.Collections.emptySet());
        Profile profile = new Profile(uuid, new IdentityClaim(IdentityClaim.Decision.OFFLINE,
                "TestUser", uuid, null, facts(), null, System.currentTimeMillis(), UUID.randomUUID()).encode()).signed(proxy);
        Method read = FastLoginBukkit.class.getDeclaredMethod("readIdentityDeclaration", Object.class,
                String.class, UUID.class);
        read.setAccessible(true);
        assertNull(read.invoke(plugin, profile, "TestUser", uuid));
        when(manager.getAllowedProxyIds()).thenReturn(java.util.Collections.singleton(proxy));
        assertEquals(IdentityClaim.Decision.OFFLINE,
                ((IdentityClaim) read.invoke(plugin, profile, "TestUser", uuid)).getDecision());
    }

    private void set(String name, Object value) throws Exception {
        Field field = FastLoginBukkit.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(plugin, value);
    }

    private byte[] forceMessage(LoginActionMessage.Type type, boolean declared, boolean enabled) {
        com.google.common.io.ByteArrayDataOutput output = ByteStreams.newDataOutput();
        if (!declared) {
            output.writeByte(type.ordinal());
            output.writeUTF("TestUser");
            output.writeLong(proxy.getMostSignificantBits());
            output.writeLong(proxy.getLeastSignificantBits());
        } else {
            LoginActionMessage message = new LoginActionMessage(type, "TestUser", proxy, UUID.randomUUID());
            message.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, enabled, true, false));
            output = ByteStreams.newDataOutput();
            message.writeTo(output);
        }
        return output.toByteArray();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = LoginActionMessage.Type.class, names = {"LOGIN", "REGISTER"})
    void contradictoryForceAlwaysWarnsAndAppliesDisabledFacts(LoginActionMessage.Type type) {
        when(core.getConfig()).thenReturn(new net.md_5.bungee.config.Configuration());
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player,
                forceMessage(type, true, false));
        ArgumentCaptor<BukkitLoginSession> captured = ArgumentCaptor.forClass(BukkitLoginSession.class);
        verify(plugin).putSession(eq(address), captured.capture());
        BukkitLoginSession session = captured.getValue();
        assertFalse(session.getFacts().autoLogin());
        assertTrue(session.isVerifiedPremium());
        assertTrue(session.isFactsPresent());
        verify(plugin.getLog()).warn(contains("contradicts"), eq(type), eq("TestUser"));
        verify(hook, never()).forceLogin(any());
        verify(hook, never()).forceRegister(any(), anyString());
    }

    @Test
    void undeclaredLegacyForceIsAlwaysIgnored() {
        when(core.getConfig()).thenReturn(new net.md_5.bungee.config.Configuration());
        for (LoginActionMessage.Type type : new LoginActionMessage.Type[]{
                LoginActionMessage.Type.LOGIN, LoginActionMessage.Type.REGISTER}) {
            new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player,
                    forceMessage(type, false, true));
        }
        verify(plugin, never()).putSession(any(), any());
        verify(plugin.getLog(), times(2)).warn(contains("policy facts are missing"), any(), eq("TestUser"));
    }

    @Test
    void bedrockDeclarationIsVerifiedWithoutAPremiumUuid() {
        LoginActionMessage message = new LoginActionMessage(LoginActionMessage.Type.LOGIN,
                "TestUser", proxy, null);
        message.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.NO, true, true, false));
        message.setDeclaration(IdentityClaim.Decision.UNDECIDED, uuid, true);
        com.google.common.io.ByteArrayDataOutput output = ByteStreams.newDataOutput();
        message.writeTo(output);

        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player, output.toByteArray());

        ArgumentCaptor<BukkitLoginSession> captured = ArgumentCaptor.forClass(BukkitLoginSession.class);
        verify(plugin).putSession(eq(address), captured.capture());
        // Xbox Live verified the identity: authenticated, but no Mojang UUID exists
        assertTrue(captured.getValue().isVerifiedPremium());
        assertNull(captured.getValue().getUuid());
    }

    @Test
    void declaredPolicyIsAcceptedAndDoesNotFilterOfflineGuardrail() {
        when(core.getConfig()).thenReturn(new net.md_5.bungee.config.Configuration());
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player,
                forceMessage(LoginActionMessage.Type.LOGIN, true, true));
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player, message(uuid));
        verify(plugin, times(2)).putSession(eq(address), any());
    }

    @Test
    void contradictoryDuplicateStillWarnsWithoutReplayingAction() {
        when(player.hasMetadata("FastLoginPlus")).thenReturn(true);
        new BungeeListener(plugin).onPluginMessageReceived("fastloginplus:force", player,
                forceMessage(LoginActionMessage.Type.LOGIN, true, false));
        verify(plugin.getLog()).warn(contains("contradicts"), eq(LoginActionMessage.Type.LOGIN), eq("TestUser"));
        verify(plugin, never()).putSession(any(), any());
    }

    @Test
    void unsignedPropertyWithoutDeclarationCannotPrecreate() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        UUID premium = UUID.randomUUID();
        Profile profile = new Profile(uuid, null, premium);
        configureWithLookup(profile, premium);
        assertNoPremiumGrant();
        verify(core, never()).getResolver();
        verify(plugin.getLog()).warn(contains("unsigned forwarding has no validated flp_identity"), eq("TestUser"));
    }

    @Test
    void unsignedV4WithoutDeclarationCannotRegainTrustFromMatchingNameLookup() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        UUID premium = UUID.randomUUID();
        configureWithLookup(new Profile(premium, null, null), premium);
        assertNoPremiumGrant();
        verify(core, never()).getResolver();
    }

    @Test
    void malformedOrDuplicateDeclarationsDoNotAuthorizeUnsignedAttestation() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        UUID premium = UUID.randomUUID();
        configureWithLookup(new Profile(premium, "malformed", premium), premium);
        Profile duplicate = new Profile(premium, verifiedClaim(premium, proxy), premium);
        duplicate.duplicate = true;
        configureWithLookup(duplicate, premium);
        assertNoPremiumGrant();
    }

    @Test
    void disallowedAndWrongConnectionDeclarationsDoNotAuthorizeUnsignedAttestation() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        UUID premium = UUID.randomUUID();
        configureWithLookup(new Profile(premium, verifiedClaim(premium, null), premium), premium);
        configureWithLookup(new Profile(premium, verifiedClaim(premium, UUID.randomUUID()), premium), premium);
        configureWithLookup(new Profile(premium, verifiedClaim(UUID.randomUUID(), proxy), premium), premium);
        configureWithLookup(new Profile(premium, new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED,
                "OtherUser", premium, premium, facts(), proxy,
                System.currentTimeMillis(), UUID.randomUUID()).encode(), premium), premium);
        assertNoPremiumGrant();
    }

    @Test
    void ordinaryPasswordAccountKeepsPasswordFlowWithAnUnverifiedTrustedClaim() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        when(hook.inspectAccount("TestUser")).thenReturn(LoginMethodDecider.AccountState.PASSWORD_ACCOUNT);
        IdentityClaim claim = new IdentityClaim(IdentityClaim.Decision.OFFLINE, "TestUser", uuid, null,
                new IdentityClaim.Facts(false, true, IdentityClaim.Consent.NO, true, true, false), proxy,
                System.currentTimeMillis(), UUID.randomUUID());
        Profile profile = new Profile(uuid, claim.encode(), null).signed(proxy);
        assertFalse(plugin.isUntrustedPremiumConnection(profile, "TestUser", uuid, address));
        configureWithLookup(profile, UUID.randomUUID());
        assertNoPremiumGrant();
        verify(core, never()).getResolver();
    }

    @Test
    void noForgeryStillCannotPrecreateOnUnsignedForwarding() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        configureWithLookup(new Profile(uuid, null, null), UUID.randomUUID());
        assertNoPremiumGrant();
    }

    @Test
    void trustedLegacyDeclarationKeepsBothAttestationShortcuts() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        UUID premium = UUID.randomUUID();
        when(integrator.isAuthMePremiumEnabled()).thenReturn(true);
        String rewrittenClaim = new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED,
                "TestUser", uuid, premium,
                new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, true, true, false), proxy,
                System.currentTimeMillis(), UUID.randomUUID()).encode();
        Profile rewritten = new Profile(uuid, rewrittenClaim, premium).signed(proxy);
        assertTrue(rewritten.getProperties().stream().allMatch(p -> p.getName().matches("\\w{0,16}")));
        Profile direct = new Profile(premium, verifiedClaim(premium, null), null).signed(proxy);
        assertFalse(plugin.isUntrustedPremiumConnection(rewritten, "TestUser", uuid, address));
        configureWithLookup(rewritten, premium);
        configureWithLookup(rewritten, premium);
        assertFalse(plugin.isUntrustedPremiumConnection(direct, "TestUser", premium, address));
        configureWithLookup(direct, premium);
        verify(integrator, times(2)).markPlayerAsPremium("TestUser", premium);
        verify(core, never()).getResolver();
    }

    @Test
    void paperKeepsTheUnderscoreAttestationAndDropsTheHyphenatedOne() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        when(integrator.isAuthMePremiumEnabled()).thenReturn(true);
        UUID premium = UUID.randomUUID();

        // The old Velocity spelling. Paper's legacy handshake parser discards it before the
        // pre-login and configure profiles exist, so the fast path never runs.
        Profile dropped = new Profile(uuid, premiumClaim(premium), premium,
                ForwardingAttributes.PREMIUM_UUID).signed(proxy).filteredByPaper();
        assertTrue(dropped.getProperties().stream()
                .noneMatch(p -> ForwardingAttributes.PREMIUM_UUID.equals(p.getName())));
        assertFalse(plugin.isUntrustedPremiumConnection(dropped, "TestUser", uuid, address));
        configureWithLookup(dropped, premium);
        assertNoPremiumGrant();

        // The spelling both proxies write now survives the same filter and reaches configure.
        Profile kept = new Profile(uuid, premiumClaim(premium), premium,
                ForwardingAttributes.PREMIUM_UUID_LEGACY).signed(proxy).filteredByPaper();
        assertEquals(premium.toString(), kept.getProperties().stream()
                .filter(p -> ForwardingAttributes.PREMIUM_UUID_LEGACY.equals(p.getName()))
                .findFirst().map(Property::getValue).orElse(null));
        assertFalse(plugin.isUntrustedPremiumConnection(kept, "TestUser", uuid, address));
        configureWithLookup(kept, premium);
        verify(integrator).markPlayerAsPremium("TestUser", premium);
    }

    @Test
    void rapidReconnectUsesFreshAdmissionDespiteCachedDeclaration() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        when(integrator.isAuthMePremiumEnabled()).thenReturn(true);
        UUID premium = UUID.randomUUID();
        Profile cached = new Profile(uuid, new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED,
                "TestUser", uuid, premium, facts(), proxy, System.currentTimeMillis(), UUID.randomUUID())
                .encode(), premium).signed(proxy);
        InetSocketAddress previous = new InetSocketAddress("127.0.0.1", 12345);
        assertFalse(plugin.isUntrustedPremiumConnection(cached, "TestUser", uuid, previous));
        configureWithLookup(cached, premium);
        verify(integrator, never()).applyProxyAutoLogin(anyBoolean());
        Profile fresh = new Profile(uuid, new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED,
                "TestUser", uuid, premium,
                new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, true, true, false),
                proxy, System.currentTimeMillis(), UUID.randomUUID()).encode(), premium).signed(proxy);
        assertFalse(plugin.isUntrustedPremiumConnection(fresh, "TestUser", uuid, address));
        assertTrue(plugin.isUntrustedPremiumConnection(cached, "TestUser", uuid, previous));
        configureWithLookup(cached, premium);
        configureWithLookup(cached, premium);
        verify(integrator).markPlayerAsPremium("TestUser", premium);
        verify(integrator).applyProxyAutoLogin(true);
    }

    @Test
    void conflictingAttestationCannotOverrideVerifiedIdentity() throws Exception {
        when(manager.isSignedForwarding()).thenReturn(false);
        UUID premium = UUID.randomUUID();
        String value = new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED, "TestUser", uuid, premium,
                IdentityClaim.Facts.defaults(), null, System.currentTimeMillis(), UUID.randomUUID()).encode();
        Profile conflict = new Profile(uuid, value, UUID.randomUUID()).signed(proxy);
        assertTrue(plugin.isUntrustedPremiumConnection(conflict, "TestUser", uuid));
        assertFalse(plugin.isUntrustedPremiumConnection(new Profile(uuid, value, premium).signed(proxy),
                "TestUser", uuid, address));
        configureWithLookup(conflict, premium);
        verify(hook, never()).inspectAccount(anyString());
        assertNoPremiumGrant();
    }

    @Test
    void signedForwardingStillAcceptsBothShortcutsWithoutADeclaration() throws Exception {
        UUID premium = UUID.randomUUID();
        when(plugin.getConfig().getBoolean("autoLogin")).thenReturn(true);
        when(integrator.isAuthMePremiumEnabled()).thenReturn(true);
        configureWithLookup(new Profile(uuid, null, premium), premium);
        configureWithLookup(new Profile(premium, null, null), premium);
        verify(integrator, times(2)).markPlayerAsPremium("TestUser", premium);
        verify(core, never()).getResolver();
    }

    @Test
    void emptyLegacyAllowlistWarningExplainsNetworkIsolationWithoutWarningOnSignedForwarding() {
        Logger log = mock(Logger.class);
        BungeeManager.warnIfUntrustedLegacy(true, log);
        verifyNoInteractions(log);
        BungeeManager.warnIfUntrustedLegacy(false, log);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(log).warn(message.capture());
        assertTrue(message.getValue().contains("backend port must be reachable only by your proxy"));
        assertTrue(message.getValue().contains("direct connections can impersonate players"));
        assertTrue(message.getValue().contains("plaintext"));
    }

    private String premiumClaim(UUID premium) {
        return new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED, "TestUser", uuid, premium,
                new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, true, true, false),
                proxy, System.currentTimeMillis(), UUID.randomUUID()).encode();
    }

    private String verifiedClaim(UUID connection, UUID source) {
        return new IdentityClaim(IdentityClaim.Decision.PREMIUM_VERIFIED, "TestUser", connection, connection,
                new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, true, true, false), source,
                System.currentTimeMillis(), UUID.randomUUID()).encode();
    }

    private void configureWithLookup(Profile profile, UUID resolved) throws Exception {
        com.github.games647.craftapi.resolver.MojangResolver resolver =
                mock(com.github.games647.craftapi.resolver.MojangResolver.class);
        when(core.getResolver()).thenReturn(resolver);
        com.github.games647.craftapi.model.Profile result = mock(com.github.games647.craftapi.model.Profile.class);
        when(result.getId()).thenReturn(resolved);
        when(resolver.findProfile("TestUser")).thenReturn(java.util.Optional.of(result));
        plugin.recordPreLoginAttestation(address, profile);
        FoliaScheduler scheduler = mock(FoliaScheduler.class);
        set("scheduler", scheduler);
        doAnswer(invocation -> { ((Runnable) invocation.getArgument(0)).run(); return null; })
                .when(scheduler).runAsync(any(Runnable.class));
        Method configure = FastLoginBukkit.class.getDeclaredMethod("onPlayerConfigure", Object.class);
        configure.setAccessible(true);
        configure.invoke(plugin, new ConfigureEvent(new ConfigureConnection(profile)));
    }

    private void assertNoPremiumGrant() {
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
        verify(plugin, never()).putSession(any(), any());
        verify(hook, never()).forceLogin(any());
        verify(hook, never()).forceRegister(any(), anyString());
    }

    public static final class ConfigureEvent {
        private final ConfigureConnection connection;
        public ConfigureEvent(ConfigureConnection connection) { this.connection = connection; }
        public ConfigureConnection getConnection() { return connection; }
    }

    public final class ConfigureConnection implements PlayerConnection {
        private final Profile profile;
        private Component reason;
        public ConfigureConnection(Profile profile) { this.profile = profile; }
        public Profile getProfile() { return profile; }
        public InetSocketAddress getClientAddress() { return address; }
        @Override
        public void disconnect(Component reason) { this.reason = reason; }
    }

    public static final class Profile {
        private final UUID uuid;
        private final String claim;
        private final UUID premium;
        private String premiumProperty = ForwardingAttributes.PREMIUM_UUID_LEGACY;
        private boolean paperFilter;
        private boolean duplicate;
        private String signature;
        public Profile signed(UUID proxy) { signature = IdentityClaim.sign(claim, proxy); return this; }
        public Profile(UUID uuid, String claim) { this(uuid, claim, UUID.randomUUID()); }
        public Profile(UUID uuid, String claim, UUID premium) {
            this.uuid = uuid; this.claim = claim; this.premium = premium;
        }
        public Profile(UUID uuid, String claim, UUID premium, String premiumProperty) {
            this(uuid, claim, premium);
            this.premiumProperty = premiumProperty;
        }
        /** Rebuilds this profile the way Paper rebuilds it from a legacy handshake. */
        public Profile filteredByPaper() {
            Profile copy = new Profile(uuid, claim, premium, premiumProperty);
            copy.paperFilter = true;
            copy.duplicate = duplicate;
            copy.signature = signature;
            return copy;
        }
        public String getName() { return "TestUser"; }
        public UUID getId() { return uuid; }
        public Collection<Property> getProperties() {
            java.util.List<Property> properties = new java.util.ArrayList<>();
            if (claim != null) {
                add(properties, IdentityClaim.PROPERTY_NAME, claim);
                if (duplicate) { add(properties, IdentityClaim.PROPERTY_NAME, claim); }
            }
            if (premium != null) {
                add(properties, premiumProperty, premium.toString());
            }
            if (signature != null) {
                add(properties, IdentityClaim.SIGNATURE_PROPERTY_NAME, signature);
            }
            return properties;
        }
        private void add(java.util.List<Property> properties, String name, String value) {
            if (!paperFilter || name.matches("\\w{0,16}")) {
                properties.add(new Property(name, value));
            }
        }
    }

    public static final class Property {
        private final String name;
        private final String value;
        public Property(String name, String value) { this.name = name; this.value = value; }
        public String getName() { return name; }
        public String getValue() { return value; }
    }
}
