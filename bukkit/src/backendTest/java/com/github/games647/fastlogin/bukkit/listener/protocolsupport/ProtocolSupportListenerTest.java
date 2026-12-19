/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocolsupport;

import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import protocolsupport.api.Connection;
import protocolsupport.api.events.ConnectionCloseEvent;
import protocolsupport.api.events.PlayerLoginStartEvent;
import protocolsupport.api.events.PlayerProfileCompleteEvent;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProtocolSupportListenerTest {

    private final FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
    private final StoredProfile profile = mock(StoredProfile.class);
    private final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);
    private final Connection connection = mock(Connection.class, RETURNS_DEEP_STUBS);
    private final PlayerLoginStartEvent start = mock(PlayerLoginStartEvent.class);
    private final PlayerProfileCompleteEvent complete = mock(PlayerProfileCompleteEvent.class);
    private ProtocolSupportListener listener;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AntiBotService antiBot = mock(AntiBotService.class);
        when(antiBot.onIncomingConnection(address, "TestUser")).thenReturn(AntiBotService.Action.Continue);
        when(start.getConnection()).thenReturn(connection);
        when(complete.getConnection()).thenReturn(connection);
        when(connection.getRawAddress()).thenReturn(address);
        when(connection.getProfile().getName()).thenReturn("TestUser");
        SQLStorage storage = plugin.getCore().getStorage();
        doAnswer(call -> ((Supplier<?>) call.getArgument(1)).get())
                .when(storage).withNameLock(anyString(), any(Supplier.class));
        when(storage.loadProfile("TestUser")).thenReturn(profile);
        when(profile.isExistingPlayer()).thenReturn(true);
        when(plugin.getBedrockService()).thenReturn(null);
        listener = spy(new ProtocolSupportListener(plugin, antiBot));
        doReturn(null).when(listener).callFastLoginPreLoginEvent(anyString(), any(), any());
    }

    @Test
    void publishesVerifiedSessionOnceAtProfileCompletionWithoutReadingTheJoinCache() {
        UUID uuid = UUID.randomUUID();
        when(profile.isOnlinemodePreferred()).thenReturn(true);
        when(connection.getProfile().isOnlineMode()).thenReturn(true);
        when(connection.getProfile().getUUID()).thenReturn(uuid);
        listener.onLoginStart(start);
        verify(start).setOnlineMode(true);
        verify(plugin, never()).putSession(any(), any());
        listener.onPropertiesResolve(complete);
        listener.onPropertiesResolve(complete);
        ArgumentCaptor<BukkitLoginSession> saved = ArgumentCaptor.forClass(BukkitLoginSession.class);
        verify(plugin).putSession(eq(address), saved.capture());
        assertTrue(saved.getValue().isVerifiedPremium());
        assertEquals(uuid, saved.getValue().getUuid());
        verify(plugin, never()).getSession(address);
    }

    @Test
    void ignoresLateCompletionAndCloseWhenTheAddressWasReused() {
        listener.onLoginStart(start);
        Connection replacement = mock(Connection.class, RETURNS_DEEP_STUBS);
        when(replacement.getRawAddress()).thenReturn(address);
        when(replacement.getProfile().getName()).thenReturn("TestUser");
        PlayerLoginStartEvent next = mock(PlayerLoginStartEvent.class);
        when(next.getConnection()).thenReturn(replacement);
        listener.onLoginStart(next);
        listener.onPropertiesResolve(complete);
        ConnectionCloseEvent oldClose = mock(ConnectionCloseEvent.class);
        when(oldClose.getConnection()).thenReturn(connection);
        listener.onConnectionClosed(oldClose);
        verify(plugin, never()).putSession(any(), any());
        when(complete.getConnection()).thenReturn(replacement);
        listener.onPropertiesResolve(complete);
        ArgumentCaptor<BukkitLoginSession> saved = ArgumentCaptor.forClass(BukkitLoginSession.class);
        verify(plugin).putSession(eq(address), saved.capture());
        assertFalse(saved.getValue().isVerifiedPremium());
    }

    @Test
    void preparesKnownCrackedAccountAndDiscardsClosedHandshake() {
        listener.onLoginStart(start);
        verify(plugin).prepareCrackedAccount("TestUser", true);
        ConnectionCloseEvent close = mock(ConnectionCloseEvent.class);
        when(close.getConnection()).thenReturn(connection);
        listener.onConnectionClosed(close);
        listener.onPropertiesResolve(complete);
        verify(plugin, never()).putSession(any(), any());
    }
}
