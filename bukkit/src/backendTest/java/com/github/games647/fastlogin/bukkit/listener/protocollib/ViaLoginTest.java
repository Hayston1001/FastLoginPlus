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
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SuppressWarnings({"rawtypes", "unchecked"})
class ViaLoginTest {
    private static final String DIGEST = "0123456789ABCDEFGHIJKLMNOPQRSTUV01234567";

    @Test
    void consumesOnlyTheChallengedKeyAndInstallsEncryptionBeforeReturning() throws Exception {
        VerifyResponseTask task = mock(VerifyResponseTask.class);
        KeyPair keys = EncryptionUtil.generateKeyPair();
        SecretKey key = new SecretKeySpec(new byte[16], "AES");
        Cipher rsa = Cipher.getInstance("RSA");
        rsa.init(Cipher.ENCRYPT_MODE, keys.getPublic());
        byte[] token = {1, 2, 3, 4};
        byte[] nonce = rsa.doFinal(token);
        byte[] secret = rsa.doFinal(key.getEncoded());
        String hash = EncryptionUtil.getServerIdHashString("", key, keys.getPublic());
        Map<String, String> redirects = new HashMap<>();
        redirects.put("other", DIGEST);
        redirects.put(hash, DIGEST);
        assertThrows(GeneralSecurityException.class,
                () -> ViaLogin.accept(keys, new byte[4], nonce, secret, redirects, task));
        verifyNoInteractions(task);
        when(task.enableEncryption(key)).thenReturn(true);
        assertEquals(DIGEST, ViaLogin.accept(keys, token, nonce, secret, redirects, task));
        verify(task).enableEncryption(key);
        assertEquals(DIGEST, redirects.get("other"));
        assertThrows(GeneralSecurityException.class,
                () -> ViaLogin.accept(keys, token, nonce, secret, redirects, task));
        verifyNoMoreInteractions(task);
    }

    @ParameterizedTest
    @ValueSource(strings = {"verified", "replaced", "disconnected", "disabled", "wrong-name", "missing-uuid"})
    void onlyCurrentMatchingMojangResultResumesLogin(String scenario) throws Exception {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class);
        FastLoginCore core = mock(FastLoginCore.class);
        Player player = mock(Player.class);
        Logger log = mock(Logger.class);
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);
        BukkitLoginSession session = new BukkitLoginSession("Alex", false);
        EmbeddedChannel channel = new EmbeddedChannel();
        Configuration config = new Configuration();
        config.set("mojang-retry-count", 1);
        config.set("mojang-retry-delay", 0);
        MojangResolver resolver = mock(MojangResolver.class);
        when(player.getAddress()).thenReturn(address);
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getLog()).thenReturn(log);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getConfig()).thenReturn(mock(FileConfiguration.class));
        ConcurrentMap<String, BukkitLoginSession> sessions = new ConcurrentHashMap<>();
        when(plugin.getSessionId(address)).thenReturn("id");
        when(plugin.getLoginSessions()).thenReturn(sessions);
        when(plugin.getSession(address)).thenAnswer(call -> sessions.get("id"));
        ViaLogin.bind(channel, plugin, player, session);
        BukkitLoginSession replacement = new BukkitLoginSession("Alex", false);
        when(core.getConfig()).thenReturn(config);
        when(core.getResolver()).thenReturn(resolver);
        Verification result = new Verification(scenario.equals("missing-uuid") ? null : UUID.randomUUID(),
                scenario.equals("wrong-name") ? "Other" : "Alex", new SkinProperty[0]);
        when(resolver.hasJoined("Alex", DIGEST, address.getAddress())).thenAnswer(call -> {
            if (scenario.equals("replaced")) {
                sessions.put("id", replacement);
            } else if (scenario.equals("disconnected")) {
                channel.close();
            } else if (scenario.equals("disabled")) {
                when(plugin.isEnabled()).thenReturn(false);
            }
            return Optional.of(result);
        });
        VerifyResponseTask task = spy(new VerifyResponseTask(plugin, player, session, null));
        doNothing().when(task).receiveFakeStartPacket(anyString(), any(), any());
        try (MockedStatic<ProtocolLibCompat> compat = mockStatic(ProtocolLibCompat.class)) {
            compat.when(() -> ProtocolLibCompat.isConnectionActive(log, false, player)).thenReturn(true);
            compat.when(() -> ProtocolLibCompat.getChannel(log, false, player)).thenReturn(channel);
            task.verifyTranslated(channel, DIGEST);
            channel.runPendingTasks();
            verify(resolver).hasJoined("Alex", DIGEST, address.getAddress());
            verify(task, times(scenario.equals("verified") ? 1 : 0)).receiveFakeStartPacket(eq("Alex"), any(), any());
            assertEquals(scenario.equals("verified"), session.isVerifiedPremium());
            verify(core, never()).recordDefiniteFailure(anyString());
        } finally {
            channel.finishAndReleaseAll();
        }
        if (scenario.equals("replaced")) {
            assertSame(replacement, sessions.get("id"));
        }
    }
}
