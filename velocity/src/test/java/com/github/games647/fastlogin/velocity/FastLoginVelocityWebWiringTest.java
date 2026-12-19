/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity;

import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.velocity.event.VelocityFastLoginPremiumToggleEvent;
import com.github.hayston1001.fastloginplus.web.PremiumDeleteListener;
import com.github.hayston1001.fastloginplus.web.WebServer;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ProxyServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FastLoginVelocityWebWiringTest {

    @Test
    void webDeleteListenerFiresCommandOtherToggleEvent(@TempDir Path dataDir) {
        ProxyServer proxy = mock(ProxyServer.class);
        EventManager eventManager = mock(EventManager.class);
        when(proxy.getEventManager()).thenReturn(eventManager);
        FastLoginVelocity plugin = new FastLoginVelocity(proxy, mock(Logger.class), dataDir);
        WebServer webServer = mock(WebServer.class);

        plugin.wireWebPanelListeners(webServer);

        ArgumentCaptor<PremiumDeleteListener> listener = ArgumentCaptor.forClass(PremiumDeleteListener.class);
        verify(webServer).setPremiumDeleteListener(listener.capture());
        StoredProfile profile = mock(StoredProfile.class);
        listener.getValue().onPremiumDelete(profile);

        ArgumentCaptor<VelocityFastLoginPremiumToggleEvent> event =
                ArgumentCaptor.forClass(VelocityFastLoginPremiumToggleEvent.class);
        verify(eventManager).fire(event.capture());
        assertSame(profile, event.getValue().getProfile());
        assertEquals(PremiumToggleReason.COMMAND_OTHER, event.getValue().getReason());
    }

    @Test
    void failedConfigLoadStopsBeforeDatabaseListenersAndWebPanel(@TempDir Path dataDir) throws Exception {
        Files.createDirectory(dataDir.resolve("config.yml"));
        ProxyServer proxy = mock(ProxyServer.class);
        PluginManager pluginManager = mock(PluginManager.class);
        when(proxy.getPluginManager()).thenReturn(pluginManager);
        when(pluginManager.getPlugin("authmevelocity")).thenReturn(Optional.empty());
        Logger logger = mock(Logger.class);
        FastLoginVelocity plugin = new FastLoginVelocity(proxy, logger, dataDir);

        plugin.onProxyInitialization(mock(ProxyInitializeEvent.class));

        assertNull(plugin.getCore().getConfig());
        assertNull(plugin.getCore().getStorage());
        verify(logger).error(contains("config.yml"), any(Throwable.class));
        verify(logger).error(contains("not active"));
        verify(proxy, never()).getScheduler();
        verify(proxy, never()).getEventManager();
        verify(proxy, never()).getChannelRegistrar();
    }
}
