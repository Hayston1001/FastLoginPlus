// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Hayston1001

package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketEvent;
import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.util.AttributeKey;
import org.bukkit.entity.Player;

import javax.crypto.SecretKey;
import java.lang.reflect.Field;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Map;

import static com.comphenix.protocol.PacketType.Login.Client.ENCRYPTION_BEGIN;

/** ViaVersion 5.13.1 translates a 26.4 key exchange into a synthetic legacy key packet. */
final class ViaLogin extends PacketAdapter {
    private static final String VIA = "com.viaversion.viaversion.";
    private static final String TRANSLATOR = VIA + "protocols.v26_3to26_4.";
    private static final AttributeKey<BukkitLoginSession> SESSION =
            AttributeKey.valueOf("fastloginplus:via-login");

    private final FastLoginBukkit owner;
    private final KeyPair keys;

    private ViaLogin(FastLoginBukkit plugin, KeyPair keys) {
        super(params().plugin(plugin).types(ENCRYPTION_BEGIN).optionAsync());
        this.owner = plugin;
        this.keys = keys;
    }

    static void register(FastLoginBukkit plugin, KeyPair keys) {
        if (plugin.getServer().getPluginManager().getPlugin("ViaVersion") == null) {
            return;
        }
        if (!OptionsLogin.MODERN) {
            ProtocolLibrary.getProtocolManager().addPacketListener(new ViaLogin(plugin, keys));
        } else if (OptionsLogin.ACK != null) {
            ProtocolLibrary.getProtocolManager().addPacketListener(new ViaBackwardsLogin(plugin));
        }
    }

    static boolean request(FastLoginBukkit plugin, Player player, ProtocolLibLoginSource source,
                           StoredProfile profile, String username, boolean registered, PacketEvent start) {
        Channel channel = ProtocolLibCompat.getChannel(plugin.getLog(), plugin.getCore().isDebug(), player);
        ChannelHandler decoder = channel == null ? null : channel.pipeline().get("via-decoder");
        if (decoder == null) {
            return false;
        }
        try {
            ClassLoader loader = decoder.getClass().getClassLoader();
            Class<?> translator;
            try {
                translator = loader.loadClass(TRANSLATOR + "Protocol26_3To26_4");
            } catch (ClassNotFoundException olderVia) {
                return false;
            }
            Object user = decoder.getClass().getMethod("connection").invoke(decoder);
            Object info = user.getClass().getMethod("getProtocolInfo").invoke(user);
            Object pipeline = info.getClass().getMethod("getPipeline").invoke(info);
            if (!Boolean.TRUE.equals(pipeline.getClass().getMethod("contains", Class.class)
                    .invoke(pipeline, translator))) {
                return false;
            }

            // Publish the challenge before sending it. Only an explicit Mojang rejection counts as a failure.
            BukkitLoginSession session = new BukkitLoginSession(username, source.prepareToken(),
                    source.getClientKey(), registered, profile);
            session.setConnectionUuid(UUIDAdapter.generateOfflineId(username));
            bind(channel, plugin, player, session);
            source.sendRequest();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            channel.close();
            plugin.getLog().error("Cannot start ViaVersion login for {}", username, ex);
        }
        synchronized (start.getAsyncMarker().getProcessingLock()) {
            start.setCancelled(true);
        }
        return true;
    }

    static void bind(Channel channel, FastLoginBukkit plugin, Player player, BukkitLoginSession session) {
        String id = plugin.getSessionId(player.getAddress());
        if (!channel.isActive() || !plugin.isEnabled() || channel.attr(SESSION).setIfAbsent(session) != null
                || plugin.getLoginSessions().putIfAbsent(id, session) != null) {
            throw new IllegalStateException("Stale ViaVersion login");
        }
        channel.closeFuture().addListener(future -> {
            if (channel.attr(SESSION).getAndSet(null) == session) {
                plugin.getLoginSessions().remove(id, session);
            }
        });
    }

    @Override
    public void onPacketReceiving(PacketEvent event) {
        Player player = event.getPlayer();
        Channel channel = ProtocolLibCompat.getChannel(owner.getLog(), owner.getCore().isDebug(), player);
        BukkitLoginSession session = channel == null ? null : channel.attr(SESSION).get();
        if (session == null || event.isCancelled()) {
            return;
        }
        event.setCancelled(true);
        try {
            if (!channel.eventLoop().inEventLoop() || !channel.isActive() || !owner.isEnabled()
                    || owner.getSession(player.getAddress()) != session || !session.startVerification()) {
                channel.close();
                return;
            }
            byte[] nonce = event.getPacket().getByteArrays().read(1);
            byte[] secret = event.getPacket().getByteArrays().read(0);
            ClassLoader loader = channel.pipeline().get("via-decoder").getClass().getClassLoader();
            VerifyResponseTask task = new VerifyResponseTask(owner, player, session, null);
            String digest = accept(keys, session.getVerifyToken(), nonce, secret, redirects(loader), task);
            // Via swaps both handlers immediately after this callback returns. Wait for that swap.
            ChannelHandler decrypt = channel.pipeline().get("decrypt");
            ChannelHandler encrypt = channel.pipeline().get("encrypt");
            channel.eventLoop().execute(() -> {
                if (!channel.isActive() || !owner.isEnabled() || owner.getSession(player.getAddress()) != session
                        || !replaced(channel, "decrypt", decrypt) || !replaced(channel, "encrypt", encrypt)) {
                    channel.close();
                    return;
                }
                owner.getScheduler().runAsync(() -> task.verifyTranslated(channel, digest));
            });
        } catch (GeneralSecurityException | ReflectiveOperationException | RuntimeException ex) {
            channel.close();
            owner.getLog().warn("Cannot complete ViaVersion key exchange for {}", session.getRequestUsername(), ex);
        }
    }

    private static boolean replaced(Channel channel, String name, ChannelHandler previous) {
        ChannelHandler current = channel.pipeline().get(name);
        return previous != null && current != null && current != previous;
    }

    static boolean release(Channel channel, BukkitLoginSession session) {
        return channel.attr(SESSION).compareAndSet(session, null);
    }

    static String accept(KeyPair keys, byte[] token, byte[] nonce, byte[] secret, Map<?, ?> redirects,
                         VerifyResponseTask task) throws GeneralSecurityException {
        if (!EncryptionUtil.verifyNonce(token, keys.getPrivate(), nonce)) {
            throw new GeneralSecurityException("Invalid ViaVersion challenge");
        }
        SecretKey key = EncryptionUtil.decryptSharedKey(keys.getPrivate(), secret);
        String hash = EncryptionUtil.getServerIdHashString("", key, keys.getPublic());
        Object digest = redirects.remove(hash);
        if (!(digest instanceof String) || !((String) digest).matches("[0-9A-V]{40}")) {
            throw new GeneralSecurityException("Missing ViaVersion session redirect");
        }
        if (!task.enableEncryption(key)) {
            throw new GeneralSecurityException("Cannot install server ciphers");
        }
        return (String) digest;
    }

    // Via clears its per-channel keys before emitting the packet. Its authlib proxy consumes this
    // one-shot mapping in hasJoinedServer; FLP uses its own Mojang client instead.
    static Map<?, ?> redirects(ClassLoader loader) throws ReflectiveOperationException {
        Object manager = loader.loadClass(VIA + "api.Via").getMethod("getManager").invoke(null);
        Object providers = manager.getClass().getMethod("getProviders").invoke(manager);
        Class<?> type = loader.loadClass(TRANSLATOR + "provider.SessionAuthenticationProvider");
        Object provider = providers.getClass().getMethod("get", Class.class).invoke(providers, type);
        Field field = loader.loadClass(VIA + "bukkit.providers.BukkitSessionAuthenticationProvider")
                .getDeclaredField("redirects");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(provider);
    }
}
