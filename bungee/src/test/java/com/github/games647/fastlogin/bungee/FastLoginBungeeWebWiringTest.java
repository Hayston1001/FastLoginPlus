/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee;

import com.github.games647.fastlogin.bungee.event.BungeeFastLoginPremiumToggleEvent;
import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.hayston1001.fastloginplus.web.PremiumDeleteListener;
import com.github.hayston1001.fastloginplus.web.WebServer;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FastLoginBungeeWebWiringTest {

    @Test
    void webDeleteListenerFiresCommandOtherToggleEvent() {
        FastLoginBungee plugin = mock(FastLoginBungee.class, CALLS_REAL_METHODS);
        ProxyServer proxy = mock(ProxyServer.class);
        PluginManager pluginManager = mock(PluginManager.class);
        doReturn(proxy).when(plugin).getProxy();
        when(proxy.getPluginManager()).thenReturn(pluginManager);
        WebServer webServer = mock(WebServer.class);

        plugin.wireWebPanelListeners(webServer);

        ArgumentCaptor<PremiumDeleteListener> listener = ArgumentCaptor.forClass(PremiumDeleteListener.class);
        verify(webServer).setPremiumDeleteListener(listener.capture());
        StoredProfile profile = mock(StoredProfile.class);
        listener.getValue().onPremiumDelete(profile);

        ArgumentCaptor<BungeeFastLoginPremiumToggleEvent> event =
                ArgumentCaptor.forClass(BungeeFastLoginPremiumToggleEvent.class);
        verify(pluginManager).callEvent(event.capture());
        assertSame(profile, event.getValue().getProfile());
        assertEquals(PremiumToggleReason.COMMAND_OTHER, event.getValue().getReason());
    }

    @Test
    void failedConfigLoadStopsBeforeDatabaseListenersAndWebPanel(@TempDir Path dataDir) throws Exception {
        Files.createDirectory(dataDir.resolve("config.yml"));
        FastLoginBungee plugin = mock(FastLoginBungee.class, CALLS_REAL_METHODS);
        doReturn(dataDir.toFile()).when(plugin).getDataFolder();
        Logger julLogger = Logger.getLogger("FastLoginBungeeWebWiringTest");
        julLogger.setUseParentHandlers(false);
        doReturn(julLogger).when(plugin).getLogger();

        plugin.onEnable();

        assertNotNull(plugin.getCore());
        assertNull(plugin.getCore().getConfig());
        assertNull(plugin.getCore().getStorage());
        verify(plugin, never()).getProxy();
    }
}
