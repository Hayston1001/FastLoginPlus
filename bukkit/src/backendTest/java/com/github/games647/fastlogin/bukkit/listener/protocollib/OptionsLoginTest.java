// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Hayston1001

package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.github.games647.craftapi.model.auth.Verification;
import com.github.games647.craftapi.model.skin.SkinProperty;
import com.github.games647.craftapi.resolver.MojangResolver;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import io.netty.channel.embedded.EmbeddedChannel;
import net.md_5.bungee.config.Configuration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SuppressWarnings({"rawtypes", "unchecked"})
class OptionsLoginTest {
    private final FastLoginBukkit plugin = mock(FastLoginBukkit.class);
    private final FastLoginCore core = mock(FastLoginCore.class);
    private final Player player = mock(Player.class);
    private final Logger log = mock(Logger.class);
    private final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);

    OptionsLoginTest() {
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getLog()).thenReturn(log);
        when(player.getAddress()).thenReturn(address);
    }

    @Test
    void prematureAckClosesOnlyOriginalChannelAndCannotResumeOnReconnect() {
        EmbeddedChannel first = new EmbeddedChannel();
        EmbeddedChannel second = new EmbeddedChannel();
        try (MockedStatic<ProtocolLibCompat> compat = mockStatic(ProtocolLibCompat.class)) {
            compat.when(() -> ProtocolLibCompat.getChannel(log, false, player)).thenReturn(first, second);
            OptionsLogin old = OptionsLogin.begin(plugin, player);
            assertThrows(IllegalStateException.class, old::acknowledge);
            assertFalse(first.isActive());
            OptionsLogin retry = OptionsLogin.begin(plugin, player);
            assertSame(retry, OptionsLogin.current(plugin, player));
            old.abort();
            assertTrue(second.isActive());
            assertThrows(IllegalStateException.class, () -> OptionsLogin.begin(plugin, player));
            assertFalse(second.isActive());
        } finally {
            first.finishAndReleaseAll();
            second.finishAndReleaseAll();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"verified", "replaced", "wrong-name", "missing-uuid"})
    void onlyCurrentMatchingVerdictCanRequestOptionsAndNoneCanResumeBeforeAck(String scenario) throws Exception {
        Configuration config = new Configuration();
        config.set("mojang-retry-count", 1);
        config.set("mojang-retry-delay", 0);
        when(core.getConfig()).thenReturn(config);
        MojangResolver resolver = mock(MojangResolver.class);
        when(core.getResolver()).thenReturn(resolver);
        BukkitLoginSession session = new BukkitLoginSession("Alex", false);
        OptionsLogin options = mock(OptionsLogin.class);
        when(options.active()).thenReturn(true, !scenario.equals("replaced"));
        Verification result = new Verification(scenario.equals("missing-uuid") ? null : UUID.randomUUID(),
                scenario.equals("wrong-name") ? "Other" : "Alex", new SkinProperty[0]);
        when(resolver.hasJoined("Alex", "digest", address.getAddress())).thenReturn(Optional.of(result));
        try (MockedStatic<ProtocolLibCompat> compat = mockStatic(ProtocolLibCompat.class)) {
            compat.when(() -> ProtocolLibCompat.isConnectionActive(log, false, player)).thenReturn(true);
            new VerifyResponseTask(plugin, player, session, options).verifySession("digest");
        }
        verify(options, times(scenario.equals("verified") ? 1 : 0)).apply(result);
        verify(plugin, never()).prepareVerifiedAccount(anyString(), any());
        verify(core, never()).recordDefiniteFailure(anyString());
        verify(core, never()).resetVerificationState(anyString());
    }
}
