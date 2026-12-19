/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.bukkit.compat.AuthMePremiumIntegrator;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.Logger;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class StandalonePlaceholderReleaseTest {
    private static final String NAME = "TestUser";
    private final UUID owner = UUID.randomUUID();
    private FastLoginBukkit plugin;
    private FastLoginCore core;
    private AuthPlugin hook;
    private AuthMePremiumIntegrator integrator;
    private FileConfiguration config;
    private Logger logger;
    private AuthMeIntegration integration;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(FastLoginBukkit.class);
        core = mock(FastLoginCore.class);
        hook = mock(AuthPlugin.class);
        integrator = mock(AuthMePremiumIntegrator.class);
        config = mock(FileConfiguration.class);
        logger = mock(Logger.class);
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getLog()).thenReturn(logger);
        when(core.getAuthPluginHook()).thenReturn(hook);
        when(integrator.isAuthMePremiumEnabled()).thenReturn(true);
        when(hook.inspectAccount(NAME)).thenReturn(AccountState.PREMIUM_OWNED);
        integration = new AuthMeIntegration(plugin, null, integrator);
    }

    private BukkitLoginSession session() {
        BukkitLoginSession session = new BukkitLoginSession(NAME, true);
        session.setUuid(owner);
        session.setVerifiedPremium(true);
        return session;
    }

    @ParameterizedTest
    @EnumSource(value = AuthMePremiumIntegrator.ReleaseOutcome.class, names = {"RELEASED", "ALREADY_ABSENT"})
    void disabledPolicyReleasesPlaceholderWithoutMarkingPremium(
            AuthMePremiumIntegrator.ReleaseOutcome outcome) {
        when(integrator.releaseUnusablePlaceholder(NAME, owner)).thenReturn(outcome);
        assertTrue(integration.prepareStandalone(NAME, session()));
        verify(integrator).releaseUnusablePlaceholder(NAME, owner);
        verify(integrator, never()).unregisterPremiumPacketListener();
        verify(integrator, never()).injectPendingPremium(anyString(), any());
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
    }

    @ParameterizedTest
    @EnumSource(value = AuthMePremiumIntegrator.ReleaseOutcome.class,
            names = {"NOT_APPLICABLE", "UUID_MISMATCH", "UNSUPPORTED", "FAILED"})
    void disabledPolicyDropsPremiumUuidRewriteWhenReleaseFails(
            AuthMePremiumIntegrator.ReleaseOutcome outcome) {
        when(integrator.releaseUnusablePlaceholder(NAME, owner)).thenReturn(outcome);
        assertFalse(integration.prepareStandalone(NAME, session()));
        verify(integrator).releaseUnusablePlaceholder(NAME, owner);
        verify(integrator, never()).injectPendingPremium(anyString(), any());
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
    }

    @Test
    void disabledPolicyDoesNotReleasePasswordAccount() throws Exception {
        when(hook.inspectAccount(NAME)).thenReturn(AccountState.PASSWORD_ACCOUNT);
        assertTrue(integration.prepareStandalone(NAME, session()));
        verify(integrator, never()).releaseUnusablePlaceholder(anyString(), any());
        verify(integrator, never()).injectPendingPremium(anyString(), any());
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
    }

    @Test
    void disabledPolicyFailsClosedWhenAccountReadFails() throws Exception {
        when(hook.inspectAccount(NAME)).thenThrow(new IllegalStateException("unreadable"));
        assertFalse(integration.prepareStandalone(NAME, session()));
        verify(integrator, never()).releaseUnusablePlaceholder(anyString(), any());
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
        verify(logger).warn(anyString(), eq(NAME), any(IllegalStateException.class));
    }

    @Test
    void enabledPolicyStillInjectsAndMarksPremium() throws Exception {
        when(config.getBoolean("autoLogin")).thenReturn(true);
        when(config.getBoolean("auto-register-unknown")).thenReturn(true);
        when(hook.getPremiumOwner(NAME)).thenReturn(owner);
        when(integrator.markPlayerAsPremium(NAME, owner)).thenReturn(true);
        assertTrue(integration.prepareStandalone(NAME, session()));
        verify(integrator).unregisterPremiumPacketListener();
        verify(integrator).injectPendingPremium(NAME, owner);
        verify(integrator).injectVerifiedUuid(NAME, owner);
        verify(integrator).markPlayerAsPremium(NAME, owner);
        verify(integrator, never()).releaseUnusablePlaceholder(anyString(), any());
    }

    @Test
    void crackedOverrideBlocksEarlyAndConfirmedWrites() {
        when(config.getBoolean("autoLogin")).thenReturn(true);
        when(plugin.hasCrackedOverride(NAME)).thenReturn(true);
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(NAME);
        assertFalse(integration.prepareStandalone(NAME, session()));
        assertFalse(integration.markAfterLogin(player, owner));
        verify(integrator, never()).markPlayerAsPremium(anyString(), any());
        verify(integrator, never()).stampPremium(anyString(), any());
        verify(integrator, never()).injectPendingPremium(anyString(), any());
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
    }

    @Test
    void failedStampLeavesVerificationCachesAndDialogsAlone() throws Exception {
        when(config.getBoolean("autoLogin")).thenReturn(true);
        when(hook.getPremiumOwner(NAME)).thenReturn(owner);
        assertFalse(integration.prepareStandalone(NAME, session()));
        Object connection = new Object();
        integration.prepareConfigure(NAME, owner, owner, connection);
        verify(integrator, never()).injectPendingPremium(anyString(), any());
        verify(integrator, never()).injectVerifiedUuid(anyString(), any());
        verify(integrator, never()).closePreJoinLoginDialog(any(), any());
        verify(integrator, never()).closePreJoinRegisterDialog(any(), any());

        when(integrator.markPlayerAsPremium(NAME, owner)).thenReturn(true);
        integration.prepareConfigure(NAME, owner, owner, connection);
        verify(integrator).injectVerifiedUuid(NAME, owner);
        verify(integrator).closePreJoinLoginDialog(owner, connection);
        verify(integrator).closePreJoinRegisterDialog(owner, connection);
    }

    @Test
    void onlyCreationRequiresAnotherLogin() {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(NAME);
        when(integrator.stampPremium(NAME, owner)).thenReturn(
                AuthMePremiumIntegrator.StampResult.UPDATED, AuthMePremiumIntegrator.StampResult.CREATED);
        assertFalse(integration.markAfterLogin(player, owner));
        assertTrue(integration.markAfterLogin(player, owner));
    }

    @Test
    void reassertRefreshesCommandOwnershipAfterRecoveryAndFailure() {
        BungeeManager proxy = mock(BungeeManager.class);
        when(plugin.getBungeeManager()).thenReturn(proxy);
        when(plugin.isServerFullyStarted()).thenReturn(true);
        when(integrator.pinProxyAutoLoginOff()).thenReturn(true);
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(plugin).nextGlobalTick(any());
        when(integrator.enforceFlpPremiumControl(false)).thenReturn(true, false);
        integration.reassert("reload");
        assertTrue(integration.ownsCommands());
        integration.reassert("reload");
        assertFalse(integration.ownsCommands());

        when(proxy.isEnabled()).thenReturn(true);
        when(integrator.hasProxyAutoLoginPolicy()).thenReturn(true);
        when(integrator.reassertProxyAutoLogin()).thenReturn(true, false);
        when(integrator.unregisterPremiumPacketListener()).thenReturn(true);
        integration.reassert("reload");
        assertTrue(integration.ownsCommands());
        integration.reassert("reload");
        assertFalse(integration.ownsCommands());
        verify(integrator, never()).enforceFlpPremiumControl(true);
    }
}
