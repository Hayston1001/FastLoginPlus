/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.bukkit.hook.UltraAuthHook;
import com.github.games647.fastlogin.core.api.FastLoginProviderRegistry;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BackendAuthCoreTest {
    private final FastLoginBukkit host = mock(FastLoginBukkit.class);
    private final PluginManager manager = mock(PluginManager.class);
    private final BackendAuthCore core = new BackendAuthCore(host);

    BackendAuthCoreTest() {
        when(host.getLog()).thenReturn(mock(Logger.class));
    }

    @Test
    @SuppressWarnings("deprecation")
    void selfRegistrationWinsWithoutStartingInstalledAuthMe() {
        AuthPlugin<Player> external = mock(AuthPlugin.class);
        when(manager.isPluginEnabled("AuthMe")).thenReturn(true);
        core.setAuthPluginHook(external);
        assertTrue(core.select(manager, true));
        core.setAuthPluginHook(null);
        assertSame(external, core.getAuthPluginHook());
        verify(host, never()).startAuthMe();
    }

    @Test
    @SuppressWarnings("deprecation")
    void onlyFirstEnabledBuiltInOwnsTheBackendUntilRestart() {
        Plugin owner = mock(Plugin.class);
        when(manager.getPlugin("UltraAuth")).thenReturn(owner);
        when(manager.isPluginEnabled("UltraAuth")).thenReturn(true);
        when(manager.isPluginEnabled("Passky")).thenReturn(true);
        assertTrue(core.select(manager, false));
        assertTrue(core.getAuthPluginHook() instanceof UltraAuthHook);
        core.setAuthPluginHook(mock(AuthPlugin.class));
        assertTrue(core.getAuthPluginHook() instanceof UltraAuthHook);
        PluginDisableEvent disabled = mock(PluginDisableEvent.class);
        when(disabled.getPlugin()).thenReturn(owner);
        core.onProviderDisabled(disabled);
        verify(host).stopAuthentication();
        verify(host, never()).startAuthMe();
    }

    @Test
    void disabledProviderIsNotProxyOnlyAndBrokenWinnerDoesNotFallThrough() {
        when(manager.getPlugin("AuthMe")).thenReturn(mock(Plugin.class));
        assertFalse(core.select(manager, true));
        when(manager.isPluginEnabled("AuthMe")).thenReturn(true);
        when(manager.isPluginEnabled("LoginSecurity")).thenReturn(true);
        BackendAuthCore nextStartup = new BackendAuthCore(host);
        assertFalse(nextStartup.select(manager, true));
        assertNull(nextStartup.getAuthPluginHook());
    }

    @Test
    void registryHookReplacesBuiltInsAndRejectsLateRegistration() {
        when(manager.isPluginEnabled("AuthMe")).thenReturn(true);
        AuthPlugin<Player> external = mock(AuthPlugin.class);
        assertEquals(FastLoginProviderRegistry.RegistrationResult.ACCEPTED,
                FastLoginProviderRegistry.register(external));
        assertEquals(FastLoginProviderRegistry.RegistrationResult.ALREADY_SET,
                FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertTrue(core.select(manager, true));
        assertSame(external, core.getAuthPluginHook());
        verify(host, never()).startAuthMe();
        assertEquals(FastLoginProviderRegistry.RegistrationResult.TOO_LATE,
                FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertSame(external, core.getAuthPluginHook());
    }

    @Test
    void registryHookFollowsOwnerLifecycle() {
        JavaPlugin owner = mock(JavaPlugin.class);
        AuthPlugin<Player> external = mock(AuthPlugin.class);
        try (MockedStatic<JavaPlugin> javaPlugin = mockStatic(JavaPlugin.class)) {
            javaPlugin.when(() -> JavaPlugin.getProvidingPlugin(external.getClass())).thenReturn(owner);
            assertEquals(FastLoginProviderRegistry.RegistrationResult.ACCEPTED,
                    FastLoginProviderRegistry.register(external));
            assertTrue(core.select(manager, true));
            verify(manager).registerEvents(core, host);
        }
        PluginDisableEvent disabled = mock(PluginDisableEvent.class);
        when(disabled.getPlugin()).thenReturn(owner);
        core.onProviderDisabled(disabled);
        verify(host).stopAuthentication();
    }

    @Test
    void lateRegistrationAfterBuiltInSelectionIsTooLate() {
        when(manager.getPlugin("UltraAuth")).thenReturn(mock(Plugin.class));
        when(manager.isPluginEnabled("UltraAuth")).thenReturn(true);
        assertTrue(core.select(manager, false));
        assertTrue(core.getAuthPluginHook() instanceof UltraAuthHook);
        assertEquals(FastLoginProviderRegistry.RegistrationResult.TOO_LATE,
                FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertTrue(core.getAuthPluginHook() instanceof UltraAuthHook);
    }
}
