/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.craftapi.model.auth.Verification;
import com.github.games647.craftapi.model.skin.SkinProperty;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import io.netty.channel.Channel;
import io.netty.channel.DefaultEventLoop;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class VerifyResponseTaskUuidTest {

    @Test
    void disabledPolicyKeepsOfflineConnectionUuidWithoutPremiumSpoof() throws Exception {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class);
        FastLoginCore core = mock(FastLoginCore.class);
        Logger logger = mock(Logger.class);
        FileConfiguration config = mock(FileConfiguration.class);
        Player player = mock(Player.class);
        Channel channel = mock(Channel.class);
        ProtocolManager manager = mock(ProtocolManager.class);
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);
        UUID verifiedId = UUID.randomUUID();
        UUID expectedOffline = UUIDAdapter.generateOfflineId("TestUser");
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getLog()).thenReturn(logger);
        when(plugin.getConfig()).thenReturn(config);
        when(core.isDebug()).thenReturn(false);
        when(player.getAddress()).thenReturn(address);
        when(channel.isActive()).thenReturn(true);
        when(plugin.prepareVerifiedAccount(anyString(), any())).thenReturn(false);

        BukkitLoginSession session = new BukkitLoginSession("TestUser", true);
        session.setUuid(verifiedId);
        session.setVerifiedPremium(true);
        session.setConnectionUuid(verifiedId);
        VerifyResponseTask task = spy(new VerifyResponseTask(plugin, player, session, null));
        AtomicReference<UUID> handedToServer = new AtomicReference<>();
        doAnswer(invocation -> {
            handedToServer.set(invocation.getArgument(2));
            return null;
        }).when(task).receiveFakeStartPacket(eq("TestUser"), any(), any());

        DefaultEventLoop eventLoop = new DefaultEventLoop();
        when(channel.eventLoop()).thenReturn(eventLoop);
        try (MockedStatic<ProtocolLibCompat> compat = mockStatic(ProtocolLibCompat.class);
             MockedStatic<ProtocolLibrary> protocol = mockStatic(ProtocolLibrary.class)) {
            compat.when(() -> ProtocolLibCompat.getChannel(logger, false, player)).thenReturn(channel);
            protocol.when(ProtocolLibrary::getProtocolManager).thenReturn(manager);
            task.completeLogin(session, "TestUser",
                    new Verification(verifiedId, "TestUser", new SkinProperty[0]));
            eventLoop.submit(() -> { }).syncUninterruptibly();
        } finally {
            eventLoop.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
        assertEquals(expectedOffline, handedToServer.get());
        assertEquals(expectedOffline, session.getConnectionUuid());
        assertEquals(verifiedId, session.getUuid());
    }
}
