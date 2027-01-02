// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Hayston1001

package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.github.games647.craftapi.model.auth.Verification;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ViaBackwardsLoginTest {
    @Test
    void consumesOnlyThisExchangeAndNeverFallsBackToServerDigest() {
        Map<String, String> redirects = new HashMap<>();
        redirects.put("other", "abcd");
        redirects.put("current", "-123abc");
        assertEquals("-123abc", ViaBackwardsLogin.clientDigest(redirects, "current"));
        assertThrows(IllegalStateException.class, () -> ViaBackwardsLogin.clientDigest(redirects, "current"));
        assertEquals("abcd", ViaBackwardsLogin.clientDigest(redirects, "other"));
        redirects.put("current", "invalid");
        assertThrows(IllegalStateException.class, () -> ViaBackwardsLogin.clientDigest(redirects, "current"));
        assertTrue(redirects.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"success", "no-removal", "lost-via", "duplicate", "disconnect", "replaced", "async"})
    @SuppressWarnings({"unchecked", "rawtypes"})
    void installsBeforeReturnAndWaitsForViaRemoval(String scenario) throws Exception {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
        Player player = mock(Player.class);
        Logger log = mock(Logger.class);
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);
        when(player.getAddress()).thenReturn(address);
        when(plugin.getLog()).thenReturn(log);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getSessionId(address)).thenReturn("id");
        BukkitLoginSession session = new BukkitLoginSession("Alex", false);
        ConcurrentHashMap<String, BukkitLoginSession> sessions = new ConcurrentHashMap<>();
        sessions.put("id", session);
        when(plugin.getLoginSessions()).thenReturn(sessions);
        when(plugin.getSession(address)).thenAnswer(call -> sessions.get("id"));
        AtomicReference<Runnable> completion = new AtomicReference<>();
        doAnswer(call -> {
            completion.set(call.getArgument(0));
            return null;
        }).when(plugin.getScheduler()).runAsync(any(Runnable.class));

        EmbeddedChannel channel = new EmbeddedChannel();
        ChannelPipeline pipeline = channel.pipeline();
        VerifyResponseTask task = mock(VerifyResponseTask.class);
        LoginKeyExchange exchange = mock(LoginKeyExchange.class);
        Verification verdict = mock(Verification.class);
        doAnswer(call -> {
            pipeline.addLast("decrypt", new ChannelInboundHandlerAdapter());
            pipeline.addLast("encrypt", new ChannelInboundHandlerAdapter());
            return null;
        }).when(exchange).install(any());
        try (MockedStatic<ProtocolLibCompat> compat = mockStatic(ProtocolLibCompat.class)) {
            compat.when(() -> ProtocolLibCompat.getChannel(log, false, player)).thenReturn(channel);
            OptionsLogin login = OptionsLogin.begin(plugin, player);
            assertNull(OptionsLogin.translated(plugin, channel));
            assertNull(ViaBackwardsLogin.translatorDecoder(channel));
            pipeline.addLast("via-decoder", new ChannelInboundHandlerAdapter());
            pipeline.addLast("via-decrypt", new ChannelInboundHandlerAdapter());
            pipeline.addLast("via-encrypt", new ChannelInboundHandlerAdapter());
            field("viaBackwards").set(login, pipeline.get("via-decoder"));
            field("session").set(login, session);
            field("task").set(login, task);
            field("exchange").set(login, exchange);
            field("verified").set(login, verdict);
            AtomicReference phase = (AtomicReference) field("phase").get(login);
            phase.set(Enum.valueOf((Class) phase.get().getClass(), "ACK"));
            assertSame(login, OptionsLogin.translated(plugin, channel));
            if (scenario.equals("async")) {
                assertThrows(IllegalStateException.class, login::acknowledge);
                verifyNoInteractions(exchange);
            } else {
                login.acknowledgeTranslated();
                verify(exchange).install(any());
                assertNotNull(pipeline.get("decrypt"));
                verify(task, never()).completeLogin(any(), any(), any());
                if (!scenario.equals("no-removal")) {
                    pipeline.remove("decrypt");
                    pipeline.remove("encrypt");
                }
                if (scenario.equals("duplicate")) {
                    login.acknowledgeTranslated();
                } else if (scenario.equals("lost-via")) {
                    pipeline.remove("via-encrypt");
                } else if (scenario.equals("replaced")) {
                    sessions.put("id", new BukkitLoginSession("Alex", false));
                }
                channel.runPendingTasks();
                if (scenario.equals("disconnect")) {
                    channel.close();
                }
                if (completion.get() != null) {
                    completion.get().run();
                }
            }
            boolean success = scenario.equals("success");
            assertEquals(success, channel.isActive());
            verify(task, times(success ? 1 : 0)).completeLogin(session, "Alex", verdict);
            if (scenario.equals("replaced")) {
                assertNotNull(sessions.get("id"));
                assertNotSame(session, sessions.get("id"));
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = OptionsLogin.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
