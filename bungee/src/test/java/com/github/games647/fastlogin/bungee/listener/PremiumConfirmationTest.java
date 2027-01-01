/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.listener;

import com.github.games647.fastlogin.core.message.ChangePremiumMessage;
import com.github.games647.fastlogin.bungee.FastLoginBungee;
import com.github.games647.fastlogin.bungee.task.AsyncToggleMessage;
import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PluginMessageEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PremiumConfirmationTest {

    @Test
    void onlySecondSelfRequestSchedulesToggle() {
        FastLoginBungee plugin = mock(FastLoginBungee.class, RETURNS_DEEP_STUBS);
        when(plugin.getName()).thenReturn("fastloginplus");
        when(plugin.getCore().getConfig().getBoolean("premium-warning")).thenReturn(true);
        when(plugin.getCore().getPendingConfirms()).thenReturn(new HashSet<>());
        ProxiedPlayer player = mock(ProxiedPlayer.class);
        when(player.getName()).thenReturn("Alex");
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        PluginMessageListener listener = new PluginMessageListener(plugin);
        ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);

        listener.onPluginMessage(request(player));
        verify(plugin.getScheduler()).runAsync(tasks.capture());
        tasks.getValue().run();
        verify(plugin.getCore()).sendLocaleMessage("premium-warning", player);
        verify(plugin.getScheduler()).runAsync(tasks.capture());

        listener.onPluginMessage(request(player));
        verify(plugin.getScheduler(), times(2)).runAsync(tasks.capture());
        tasks.getValue().run();
        verify(plugin.getScheduler(), times(3)).runAsync(tasks.capture());
        assertTrue(tasks.getValue() instanceof AsyncToggleMessage);
        verify(plugin.getCore()).sendLocaleMessage("premium-warning", player);
        assertTrue(plugin.getCore().getPendingConfirms().isEmpty());
    }

    private PluginMessageEvent request(ProxiedPlayer player) {
        ByteArrayDataOutput data = ByteStreams.newDataOutput();
        new ChangePremiumMessage("Alex", true, true).writeTo(data);
        return new PluginMessageEvent(mock(Server.class), player,
                "fastloginplus:" + ChangePremiumMessage.CHANGE_CHANNEL, data.toByteArray());
    }
}
