/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity.listener;

import com.github.games647.fastlogin.core.hooks.bedrock.FloodgateService;
import com.github.games647.fastlogin.core.scheduler.AsyncScheduler;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.LoginSource;
import com.github.games647.fastlogin.velocity.FastLoginVelocity;
import com.github.games647.fastlogin.velocity.task.FloodgateAuthTask;
import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import net.md_5.bungee.config.Configuration;
import org.geysermc.floodgate.api.player.FloodgatePlayer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class BedrockConnectionCheckTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void asynchronousConflictCheckPrecedesAccountActionsEvenWhenDisconnectIsDelayed(boolean conflict) {
        FastLoginVelocity plugin = mock(FastLoginVelocity.class);
        FloodgateService service = mock(FloodgateService.class);
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getUsername()).thenReturn("TestUser");
        when(player.isActive()).thenReturn(true);
        FastLoginCore core = mock(FastLoginCore.class);
        AsyncScheduler scheduler = mock(AsyncScheduler.class);
        Configuration config = new Configuration();
        config.set("autoLoginFloodgate", true);
        config.set("autoRegisterFloodgate", false);
        config.set("allowFloodgateNameConflict", false);
        when(core.getConfig()).thenReturn(config);
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(plugin.hasFloodgate()).thenReturn(true);
        when(plugin.getFloodgateService()).thenReturn(service);
        when(service.isBedrockPlayer(id)).thenReturn(true);
        when(service.getBedrockPlayer(id)).thenReturn(mock(FloodgatePlayer.class));
        when(service.performChecks(eq("TestUser"), any(LoginSource.class))).thenAnswer(invocation -> {
            if (conflict) {
                invocation.<LoginSource>getArgument(1).kick("Conflict");
            }
            return true;
        });
        ServerConnectedEvent event = mock(ServerConnectedEvent.class);
        when(event.getPlayer()).thenReturn(player);
        EventTask task = new ConnectListener(plugin, null).onServerConnected(event);
        assertTrue(task.requiresAsync());
        verify(service, never()).performChecks(eq("TestUser"), any(LoginSource.class));
        Continuation continuation = mock(Continuation.class);
        task.execute(continuation);
        verify(continuation).resume();
        verify(service).performChecks(eq("TestUser"), any(LoginSource.class));
        verify(player, times(conflict ? 1 : 0)).disconnect(any(Component.class));
        verify(scheduler, times(conflict ? 0 : 1)).runAsync(any(FloodgateAuthTask.class));
    }
}
