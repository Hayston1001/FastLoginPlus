// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Hayston1001

package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.events.PacketContainer;
import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.craftapi.model.auth.Verification;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.storage.StoredProfile;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.util.AttributeKey;
import org.bukkit.entity.Player;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One 26.4 exchange per channel. Never route a key or acknowledgement by socket address alone. */
final class OptionsLogin {
    private enum Phase {
        START, KEY, VERIFY, ACK, INSTALL, DONE, FAILED
    }

    private static final AttributeKey<OptionsLogin> LOGIN = AttributeKey.valueOf("fastloginplus:options-login");
    private static final SecureRandom RANDOM = new SecureRandom();
    static final boolean MODERN = hasOptions();
    static final PacketType ACK = mapping(PacketType.Login.Client.class, "OPTIONS_APPLIED");
    private static final PacketType APPLY = mapping(PacketType.Login.Server.class, "APPLY_OPTIONS");

    private final AtomicReference<Phase> phase = new AtomicReference<>(Phase.START);
    private final FastLoginBukkit plugin;
    private final Channel channel;
    private final Player player;
    private final InetSocketAddress address;
    private BukkitLoginSession session;
    private LoginKeyExchange exchange;
    private Verification verified;
    private VerifyResponseTask task;
    private volatile ChannelHandler viaBackwards;

    private OptionsLogin(FastLoginBukkit plugin, Player player, Channel channel) {
        this.plugin = plugin;
        this.player = player;
        this.channel = channel;
        this.address = player.getAddress();
    }

    private static boolean hasOptions() {
        try {
            Class.forName("net.minecraft.network.protocol.login.ServerboundOptionsAppliedPacket", false,
                    OptionsLogin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException legacy) {
            return false;
        }
    }

    private static PacketType mapping(Class<?> owner, String name) {
        if (MODERN) {
            try {
                PacketType type = (PacketType) owner.getField(name).get(null);
                return type.isSupported() ? type : null;
            } catch (ReflectiveOperationException ignored) {
                // A legacy ProtocolLib may still be present. Never send an RSA packet on this server.
            }
        }
        return null;
    }

    static PacketType[] types(PacketType start, PacketType key) {
        return ACK == null ? new PacketType[]{start, key} : new PacketType[]{start, key, ACK};
    }

    static OptionsLogin begin(FastLoginBukkit plugin, Player player) {
        Channel channel = ProtocolLibCompat.getChannel(plugin.getLog(), plugin.getCore().isDebug(), player);
        if (channel == null || !channel.isActive()) {
            throw new IllegalStateException("Missing login channel");
        }
        OptionsLogin login = new OptionsLogin(plugin, player, channel);
        if (channel.attr(LOGIN).setIfAbsent(login) != null) {
            channel.close();
            throw new IllegalStateException("Repeated login start");
        }
        channel.closeFuture().addListener(future -> {
            OptionsLogin active = channel.attr(LOGIN).getAndSet(null);
            if (active != null) {
                active.abort();
            }
        });
        return login;
    }

    static OptionsLogin current(FastLoginBukkit plugin, Player player) {
        Channel channel = ProtocolLibCompat.getChannel(plugin.getLog(), plugin.getCore().isDebug(), player);
        OptionsLogin login = channel == null ? null : channel.attr(LOGIN).get();
        if (login == null || login.plugin != plugin) {
            throw new IllegalStateException("No active login");
        }
        return login;
    }

    static OptionsLogin translated(FastLoginBukkit plugin, Channel channel) {
        OptionsLogin login = channel == null ? null : channel.attr(LOGIN).get();
        return login != null && login.plugin == plugin && login.viaBackwards != null ? login : null;
    }

    void request(String username, boolean registered, StoredProfile profile) throws ReflectiveOperationException {
        if (ACK == null || APPLY == null || !PacketType.Login.Client.ENCRYPTION_BEGIN.isSupported()) {
            throw new IllegalStateException("ProtocolLib lacks 26.4 login packet mappings");
        }
        viaBackwards = ViaBackwardsLogin.translatorDecoder(channel);
        long salt = RANDOM.nextLong();
        exchange = new LoginKeyExchange(RANDOM, salt);
        PacketType type = PacketType.Login.Server.ENCRYPTION_BEGIN;
        Object packet = exchange.request(type.getPacketClass());
        session = new BukkitLoginSession(username, new byte[0], null, registered, profile);
        session.setConnectionUuid(UUIDAdapter.generateOfflineId(username));
        if (!channel.isActive() || !plugin.isEnabled()
                || plugin.getLoginSessions().putIfAbsent(plugin.getSessionId(address), session) != null) {
            throw new IllegalStateException("Stale login");
        }
        // Only an explicit negative hasJoined response counts. A dropped key exchange or ACK is inconclusive.
        transition(Phase.START, Phase.KEY);
        channel.eventLoop().schedule(this::abort, 30, TimeUnit.SECONDS);
        send(type, packet);
    }

    void respond(Object packet) throws ReflectiveOperationException {
        transition(Phase.KEY, Phase.VERIFY);
        String serverDigest = exchange.authenticate(packet, session.getRequestUsername());
        String digest = viaBackwards == null ? serverDigest : translatedDigest(serverDigest);
        task = new VerifyResponseTask(plugin, player, session, this);
        plugin.getScheduler().runAsync(() -> {
            try {
                task.verifySession(digest);
            } finally {
                if (phase.get() == Phase.VERIFY) {
                    abort();
                }
            }
        });
    }

    private String translatedDigest(String serverDigest) throws ReflectiveOperationException {
        ViaBackwardsLogin.checkCiphers(channel.pipeline(), viaBackwards, false);
        return ViaBackwardsLogin.clientDigest(ViaLogin.redirects(viaBackwards.getClass().getClassLoader()),
                serverDigest);
    }

    void apply(Verification result) {
        try {
            Object options = APPLY.getPacketClass().getConstructor(byte.class).newInstance((byte) 1);
            verified = result;
            transition(Phase.VERIFY, Phase.ACK);
            send(APPLY, options);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot request login encryption", ex);
        }
    }

    private void send(PacketType type, Object packet) {
        ProtocolLibrary.getProtocolManager().sendServerPacket(player, new PacketContainer(type, packet));
    }

    void acknowledge() {
        if (viaBackwards != null) {
            abort();
            throw new IllegalStateException("Missed synchronous ViaBackwards acknowledgement");
        }
        transition(Phase.ACK, Phase.INSTALL);
        finishAcknowledgement();
    }

    void acknowledgeTranslated() {
        try {
            transition(Phase.ACK, Phase.INSTALL);
            if (!channel.eventLoop().inEventLoop()) {
                throw new IllegalStateException("ViaBackwards acknowledgement outside channel event loop");
            }
            // Via removes the server ciphers as soon as its synthetic ACK returns.
            ViaBackwardsLogin.checkCiphers(channel.pipeline(), viaBackwards, false);
            exchange.install(task.getNetworkManager());
            ViaBackwardsLogin.checkCiphers(channel.pipeline(), viaBackwards, true);
            finishAcknowledgement();
        } catch (Exception ex) {
            abort();
            plugin.getLog().error("Cannot enable ViaBackwards login encryption", ex);
        }
    }

    private void finishAcknowledgement() {
        channel.eventLoop().execute(() -> {
            try {
                if (!active()) {
                    abort();
                    return;
                }
                if (viaBackwards == null) {
                    exchange.install(task.getNetworkManager());
                } else {
                    ViaBackwardsLogin.checkCiphers(channel.pipeline(), viaBackwards, false);
                }
                plugin.getScheduler().runAsync(() -> {
                    try {
                        if (active()) {
                            task.completeLogin(session, session.getRequestUsername(), verified);
                        } else {
                            abort();
                        }
                    } catch (RuntimeException ex) {
                        abort();
                        throw ex;
                    }
                });
            } catch (Exception ex) {
                plugin.getLog().error("Cannot enable login encryption", ex);
                abort();
            }
        });
    }

    void resume(String username, UUID uuid) {
        try {
            if (!active()) {
                abort();
                return;
            }
            Object connection = task.getNetworkManager();
            connection.getClass().getField("spoofedUUID").set(connection, session.getConnectionUuid());
            PacketType type = PacketType.Login.Client.START;
            Object hello = type.getPacketClass().getConstructor(String.class, UUID.class).newInstance(username, uuid);
            ProtocolLibrary.getProtocolManager().receiveClientPacket(player, new PacketContainer(type, hello), false);
            if (phase.compareAndSet(Phase.INSTALL, Phase.DONE)) {
                channel.attr(LOGIN).compareAndSet(this, null);
            }
        } catch (Exception ex) {
            plugin.getLog().error("Cannot resume verified login", ex);
            abort();
        }
    }

    boolean active() {
        return channel.isActive() && plugin.isEnabled() && phase.get() != Phase.FAILED
                && plugin.getSession(address) == session;
    }

    private void transition(Phase from, Phase to) {
        if (!phase.compareAndSet(from, to) || !active()) {
            abort();
            throw new IllegalStateException("Unexpected login transition from " + from);
        }
    }

    void abort() {
        Phase previous = phase.getAndUpdate(value -> value == Phase.DONE ? Phase.DONE : Phase.FAILED);
        if (previous != Phase.DONE) {
            if (session != null) {
                plugin.getLoginSessions().remove(plugin.getSessionId(address), session);
            }
            channel.close();
        }
    }
}
