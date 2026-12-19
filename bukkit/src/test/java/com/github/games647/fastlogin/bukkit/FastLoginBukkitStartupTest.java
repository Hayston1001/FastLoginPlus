/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.bukkit.event.BukkitFastLoginPremiumToggleEvent;
import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.hayston1001.fastloginplus.web.PremiumDeleteListener;
import com.github.hayston1001.fastloginplus.web.WebServer;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FastLoginBukkitStartupTest {

    @Test
    void failedConfigLoadDisablesPluginBeforeServerSetup(@TempDir Path dataDir) throws Exception {
        Files.createDirectory(dataDir.resolve("config.yml"));
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, CALLS_REAL_METHODS);
        Logger logger = mock(Logger.class);
        doReturn(logger).when(plugin).getLog();
        doReturn(dataDir).when(plugin).getPluginFolder();
        doNothing().when(plugin).setEnabled(false);

        plugin.onEnable();

        assertNull(plugin.getCore().getConfig());
        verify(plugin).setEnabled(false);
        verify(plugin, never()).getServer();
        verify(logger).error(contains("config.yml"));
    }

    @Test
    void webDeleteListenerFiresCommandOtherEventWithConsoleInvoker() {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, CALLS_REAL_METHODS);
        WebServer webServer = mock(WebServer.class);
        Server server = mock(Server.class);
        PluginManager pluginManager = mock(PluginManager.class);
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        doReturn(server).when(plugin).getServer();
        when(server.getPluginManager()).thenReturn(pluginManager);
        when(server.getConsoleSender()).thenReturn(console);

        plugin.wireWebPanelListeners(webServer);

        ArgumentCaptor<PremiumDeleteListener> listener = ArgumentCaptor.forClass(PremiumDeleteListener.class);
        verify(webServer).setPremiumDeleteListener(listener.capture());
        StoredProfile profile = mock(StoredProfile.class);
        listener.getValue().onPremiumDelete(profile);

        ArgumentCaptor<BukkitFastLoginPremiumToggleEvent> event =
                ArgumentCaptor.forClass(BukkitFastLoginPremiumToggleEvent.class);
        verify(pluginManager).callEvent(event.capture());
        assertSame(profile, event.getValue().getProfile());
        assertEquals(PremiumToggleReason.COMMAND_OTHER, event.getValue().getReason());
        assertSame(console, event.getValue().getInvoker());
    }
}
