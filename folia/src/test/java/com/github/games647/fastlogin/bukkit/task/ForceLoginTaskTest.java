/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.task;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class ForceLoginTaskTest {

    private final FastLoginBukkit plugin = mock(FastLoginBukkit.class);
    private final Player player = mock(Player.class);
    private final EntityScheduler scheduler = mock(EntityScheduler.class);
    private final ScheduledTask scheduled = mock(ScheduledTask.class);
    private ForceLoginTask login;

    @BeforeEach
    void setUp() {
        FastLoginCore<Player, CommandSender, FastLoginBukkit> core = mock(FastLoginCore.class);
        when(core.getPlugin()).thenReturn(plugin);
        when(player.getScheduler()).thenReturn(scheduler);
        login = new ForceLoginTask(core, player, null);
    }

    @Test
    void alreadyRetiredPlayerDoesNotWaitForTimeout() {
        try (MockedStatic<Bukkit> ignored = mockStatic(Bukkit.class)) {
            assertFalse(login.checkOnline(player, 0, TimeUnit.SECONDS));
            verify(scheduler).run(eq(plugin), any(), any(Runnable.class));
            verify(plugin, never()).getLog();
        }
    }

    @Test
    void retirementAfterSchedulingCompletesCheckWithoutTimeout() {
        when(scheduler.run(eq(plugin), any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return scheduled;
        });
        try (MockedStatic<Bukkit> ignored = mockStatic(Bukkit.class)) {
            assertFalse(login.checkOnline(player, 0, TimeUnit.SECONDS));
            verify(player, never()).isOnline();
            verify(plugin, never()).getLog();
        }
    }

    @Test
    void owningRegionDoesNotWaitForItself() {
        when(player.isOnline()).thenReturn(true);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(player)).thenReturn(true);
            assertTrue(login.isOnline(player));
            verify(player, never()).getScheduler();
        }
    }

    @Test
    void scheduledCheckReturnsActualOnlineState() {
        when(player.isOnline()).thenReturn(true, false);
        when(scheduler.run(eq(plugin), any(), any())).thenAnswer(invocation -> {
            invocation.<Consumer<ScheduledTask>>getArgument(1).accept(scheduled);
            return scheduled;
        });
        try (MockedStatic<Bukkit> ignored = mockStatic(Bukkit.class)) {
            assertTrue(login.isOnline(player));
            assertFalse(login.isOnline(player));
        }
    }

    @Test
    void interruptionPreservesInterruptAndSkipsFallback() {
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        when(scheduler.run(eq(plugin), any(), any())).thenReturn(scheduled);
        try (MockedStatic<Bukkit> ignored = mockStatic(Bukkit.class)) {
            Thread.currentThread().interrupt();
            try {
                assertFalse(login.isOnline(player));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            verify(plugin, never()).getServer();
        }
    }

    @Test
    void timeoutOnlyAcceptsOriginalConnectionAndDiscardsLateCheck() {
        UUID id = UUID.randomUUID();
        Server server = mock(Server.class);
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getServer()).thenReturn(server);
        when(player.getUniqueId()).thenReturn(id);
        when(server.getPlayer(id)).thenReturn(player, mock(Player.class), null);
        ArgumentCaptor<Consumer<ScheduledTask>> callback = ArgumentCaptor.forClass(Consumer.class);
        when(scheduler.run(eq(plugin), callback.capture(), any())).thenReturn(scheduled);
        try (MockedStatic<Bukkit> ignored = mockStatic(Bukkit.class)) {
            assertTrue(login.checkOnline(player, 0, TimeUnit.SECONDS));
            callback.getValue().accept(scheduled);
            verify(player, never()).isOnline();
            assertFalse(login.checkOnline(player, 0, TimeUnit.SECONDS));
            assertFalse(login.checkOnline(player, 0, TimeUnit.SECONDS));
            when(plugin.isEnabled()).thenReturn(false);
            when(server.getPlayer(id)).thenReturn(player);
            assertFalse(login.checkOnline(player, 0, TimeUnit.SECONDS));
        }
    }
}
