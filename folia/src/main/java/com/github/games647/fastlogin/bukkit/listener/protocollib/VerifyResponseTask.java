/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.injector.netty.channel.NettyChannelInjector;
import io.netty.channel.Channel;
import com.comphenix.protocol.injector.packet.PacketRegistry;
import com.comphenix.protocol.reflect.EquivalentConverter;
import com.comphenix.protocol.reflect.FuzzyReflection;
import com.comphenix.protocol.reflect.accessors.Accessors;
import com.comphenix.protocol.reflect.accessors.ConstructorAccessor;
import com.comphenix.protocol.reflect.accessors.FieldAccessor;
import com.comphenix.protocol.utility.MinecraftReflection;
import com.comphenix.protocol.utility.MinecraftVersion;
import com.comphenix.protocol.wrappers.BukkitConverters;
import com.comphenix.protocol.wrappers.Converters;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import com.comphenix.protocol.wrappers.WrappedGameProfile;
import com.comphenix.protocol.wrappers.WrappedProfilePublicKey.WrappedProfileKeyData;
import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.craftapi.model.auth.Verification;
import com.github.games647.craftapi.model.skin.SkinProperty;
import com.github.games647.craftapi.resolver.MojangResolver;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.bukkit.InetUtils;
import com.github.games647.fastlogin.bukkit.listener.protocollib.packet.ClientPublicKey;
import org.bukkit.entity.Player;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static com.comphenix.protocol.PacketType.Login.Client.START;
import static com.comphenix.protocol.PacketType.Login.Server.DISCONNECT;

public class VerifyResponseTask implements Runnable {

    private static final String ENCRYPTION_CLASS_NAME = "MinecraftEncryption";
    private static final String ADDRESS_VERIFY_WARNING = "This indicates the use of reverse-proxy like HAProxy, "
            + "TCPShield, BungeeCord, Velocity, etc. "
            + "By default (configurable in the config) this plugin requests Mojang to verify the connecting IP "
            + "to this server with the one used to log into Minecraft to prevent MITM attacks. In "
            + "order to work this security feature, the actual client IP needs to be forwarding "
            + "(keyword IP forwarding). This process will also be useful for other server "
            + "features like IP banning, so that it doesn't ban the proxy IP.";

    private final FastLoginBukkit plugin;
    private final PacketEvent packetEvent;
    private final KeyPair serverKey;

    private final Player player;

    private final BukkitLoginSession session;

    private final byte[] sharedSecret;
    private final OptionsLogin options;
    private Channel translated;

    // resolved once per server version and published as one immutable holder,
    // so no thread can observe a half-initialised set of methods
    private static volatile EncryptionMethods encryptionMethods;

    private static final class EncryptionMethods {

        private final Method keyMethod;
        private final Method encryptionMethod;
        private final Method cipherMethod;

        private EncryptionMethods(Method keyMethod, Method encryptionMethod, Method cipherMethod) {
            this.keyMethod = keyMethod;
            this.encryptionMethod = encryptionMethod;
            this.cipherMethod = cipherMethod;
        }
    }

    public VerifyResponseTask(FastLoginBukkit plugin, PacketEvent packetEvent,
                              Player player, BukkitLoginSession session,
                              byte[] sharedSecret, KeyPair keyPair) {
        this.plugin = plugin;
        this.packetEvent = packetEvent;
        this.player = player;
        this.session = session;
        this.sharedSecret = Arrays.copyOf(sharedSecret, sharedSecret.length);
        this.serverKey = keyPair;
        this.options = null;
    }

    VerifyResponseTask(FastLoginBukkit plugin, Player player, BukkitLoginSession session, OptionsLogin options) {
        this.plugin = plugin;
        this.player = player;
        this.session = session;
        this.options = options;
        this.packetEvent = null;
        this.sharedSecret = null;
        this.serverKey = null;
    }

    @Override
    public void run() {
        try {
            verifyResponse(session);
        } finally {
            // Cancel the original ENCRYPTION_BEGIN packet so the vanilla handler never sees it.
            // Without this, the vanilla handler would try to enable encryption again (already done
            // by us), causing Netty pipeline state corruption and chunk rendering issues on first login.
            synchronized (packetEvent.getAsyncMarker().getProcessingLock()) {
                packetEvent.setCancelled(true);
            }

            ProtocolLibrary.getProtocolManager().getAsynchronousManager()
                .signalPacketTransmission(packetEvent);
        }
    }

    private void verifyResponse(BukkitLoginSession session) {
        PrivateKey privateKey = serverKey.getPrivate();

        SecretKey loginKey;
        try {
            loginKey = EncryptionUtil.decryptSharedKey(privateKey, sharedSecret);
        } catch (GeneralSecurityException securityEx) {
            disconnect("error-kick", "Cannot decrypt received contents", securityEx);
            return;
        }

        if (!installEncryption(loginKey)) {
            return;
        }

        String serverId = EncryptionUtil.getServerIdHashString("", loginKey, serverKey.getPublic());
        verifySession(serverId);
    }

    void verifyTranslated(Channel channel, String digest) {
        translated = channel;
        verifySession(digest);
    }

    private boolean active() {
        if (translated != null) {
            return translated.isActive() && plugin.isEnabled() && plugin.getSession(player.getAddress()) == session;
        }
        return options == null || options.active();
    }

    static long retryValue(Object value, long fallback) {
        if (value instanceof Number || value instanceof String) {
            try {
                return Long.parseLong(value.toString().trim());
            } catch (NumberFormatException ignored) {
                // Use the template default for malformed or overflowing values.
            }
        }
        return fallback;
    }

    void verifySession(String serverId) {
        String requestedUsername = session.getRequestUsername();
        InetSocketAddress socketAddress = player.getAddress();
        long count = retryValue(plugin.getCore().getConfig().get("mojang-retry-count"), 3);
        int retryCount = count >= Integer.MAX_VALUE ? 3 : (int) Math.max(1, count);
        long delay = retryValue(plugin.getCore().getConfig().get("mojang-retry-delay"), 500);
        long retryDelay = Math.max(0, Math.min(delay, 10_000L));

        MojangResolver resolver = plugin.getCore().getResolver();
        InetAddress address = socketAddress.getAddress();

        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Verifying session for {} ...", requestedUsername);
        }
        for (int attempt = 1; attempt <= retryCount; attempt++) {
            if (!active()) {
                return;
            }
            // The player may have disconnected (e.g. the user cancelled the connection)
            // while this async task was queued or during a previous retry. Abort instead
            // of querying Mojang for a player that is no longer connecting.
            if (!ProtocolLibCompat.isConnectionActive(plugin.getLog(), plugin.getCore().isDebug(), player)) {
                plugin.getLog().info("Player {} disconnected during session verification, aborting",
                        requestedUsername);
                // "could not tell": a player who left is not a failed
                // verification — nothing recorded, nothing kicked
                plugin.getCore().dropPendingVerification(requestedUsername);
                return;
            }

            try {
                Optional<Verification> response = resolver.hasJoined(requestedUsername, serverId, address);
                if (!active()) {
                    return;
                }
                if (response.isPresent()) {
                    Verification result = response.get();
                    if (translated != null && (!requestedUsername.equalsIgnoreCase(result.getName())
                            || result.getId() == null)) {
                        translated.close();
                    } else if (options == null) {
                        completeLogin(session, requestedUsername, result);
                    } else if (requestedUsername.equalsIgnoreCase(result.getName()) && result.getId() != null) {
                        options.apply(result);
                    }
                    return;
                }

                // HTTP 204 — Mojang explicitly rejected the session, no point retrying
                //user tried to fake an authentication
                // the definitive "not premium" verdict: the only thing
                // that counts towards the same-name cracked observation
                plugin.getCore().recordDefiniteFailure(requestedUsername);
                disconnect(
                        "invalid-session",
                        "Session server rejected incoming connection for GameProfile {} ({}). Possible reasons are "
                                + "1) Client IP address contacting Mojang and server during server join were different "
                                + "(Do you use a reverse proxy? -> Enable IP forwarding, "
                                + "or disable the feature in the config). "
                                + "2) Player is offline, but tried to bypass the authentication "
                                + "3) Client uses an outdated username for connecting (Fix: Restart client)",
                        requestedUsername, plugin.getCore().getAddressLog().format(address)
                );

                if (InetUtils.isLocalAddress(address)) {
                    plugin.getLog().warn(
                            "The incoming request for player {} uses a local IP address",
                            requestedUsername
                    );
                } else {
                    plugin.getLog().warn("If you think this is an error, please verify that the incoming "
                            + "IP address {} is not associated with a server hosting company.",
                            plugin.getCore().getAddressLog().format(address));
                }

                plugin.getLog().warn(ADDRESS_VERIFY_WARNING);
                return;
            } catch (IOException ioEx) {
                if (!active()) {
                    return;
                }
                plugin.getLog().warn("Session server request failed for {} (attempt {}/{}): {}",
                        requestedUsername, attempt, retryCount, plugin.getCore().getAddressLog().sessionError(ioEx));

                if (attempt < retryCount) {
                    try {
                        // Exponential backoff: base delay * 2^(attempt-1), capped at 10 seconds
                        long backoff = Math.min(retryDelay << Math.min(attempt - 1, 14), 10_000L);
                        Thread.sleep(backoff);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        // "could not tell": an authentication problem, not
                        // a failed identity — nothing recorded, tell the player so
                        plugin.getCore().dropPendingVerification(requestedUsername);
                        disconnect("auth-server-unreachable",
                                "Interrupted during session server retry for {}", requestedUsername);
                        return;
                    }
                } else {
                    // "could not tell": an authentication problem, not
                    // a failed identity — nothing recorded, tell the player so
                    plugin.getCore().dropPendingVerification(requestedUsername);
                    disconnect("auth-server-unreachable",
                            "Failed to connect to session server after {} attempts for {}",
                            retryCount, requestedUsername);
                }
            }
        }
    }

    private boolean installEncryption(SecretKey loginKey) {
        Channel channel = ProtocolLibCompat.getChannel(plugin.getLog(), plugin.getCore().isDebug(), player);
        if (channel == null || !channel.isActive()) {
            plugin.getCore().dropPendingVerification(session.getRequestUsername());
            return false;
        }

        try {
            // ProtocolLib holds the intercepted original packet until run() cancels and signals it.
            // Mutate the pipeline on its event loop, but wait only on this async worker. Even an
            // interrupted worker must not send a disconnect before cipher installation finishes.
            if (channel.eventLoop().inEventLoop()) {
                return channel.isActive() && enableEncryption(loginKey);
            }
            return channel.eventLoop().submit(() -> channel.isActive() && enableEncryption(loginKey))
                    .syncUninterruptibly().getNow();
        } catch (Exception ex) {
            disconnect("error-kick", "Cannot enable encryption for {}", session.getRequestUsername(), ex);
            return false;
        }
    }

    void completeLogin(BukkitLoginSession session, String requestedUsername, Verification verification) {
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Profile {} has a verified premium account", requestedUsername);
        }
        String realUsername = verification.getName();
        if (realUsername == null) {
            // a 200 with no usable verdict: "could not tell" — nothing recorded
            plugin.getCore().dropPendingVerification(requestedUsername);
            disconnect("invalid-session", "Username field null for {}", requestedUsername);
            return;
        }

        SkinProperty[] properties = verification.getProperties();
        if (properties.length > 0) {
            session.setSkinProperty(properties[0]);
        }

        session.setVerifiedUsername(realUsername);
        session.setUuid(verification.getId());
        // The pre-login event reports the UUID the connection will actually carry: the spoofed
        // Mojang UUID when premiumUuid is on, and the name-derived offline UUID otherwise (the
        // one seeded when the session was created for the handshake).
        if (plugin.getConfig().getBoolean("premiumUuid")) {
            session.setConnectionUuid(verification.getId());
        }
        session.setVerifiedPremium(true);
        // this connection passed the Mojang verification: it refutes any
        // pending same-name cracked suspicion for the name
        plugin.getCore().resetVerificationState(realUsername);
        // refresh the session cache: its TTL starts at the pre-login write, so
        // a slow Mojang answer could otherwise let it expire before
        // PlayerJoinEvent and drop the player into the password flow
        if (options == null && translated == null) {
            plugin.putSession(player.getAddress(), session);
        } else if (!plugin.getLoginSessions().replace(plugin.getSessionId(player.getAddress()), session, session)) {
            if (translated != null) {
                translated.close();
            } else {
                options.abort();
            }
            return;
        }

        boolean allowPremiumUuid = plugin.prepareVerifiedAccount(requestedUsername, session);
        UUID connectionUuid = session.getConnectionUuid();
        if (!allowPremiumUuid) {
            connectionUuid = UUIDAdapter.generateOfflineId(realUsername);
            session.setConnectionUuid(connectionUuid);
        }

        // Encryption was installed before contacting Mojang. Keep the remaining pipeline work
        // (UUID spoof and fake START injection) on the event loop without installing it again.
        Channel channel = ProtocolLibCompat.getChannel(plugin.getLog(), plugin.getCore().isDebug(), player);
        if (channel == null || !channel.isActive()) {
            disconnect("error-kick", "Channel unavailable for {}", requestedUsername);
            return;
        }

        String username = realUsername;
        UUID uuid = verification.getId();
        final UUID loginUuid = allowPremiumUuid ? uuid : connectionUuid;
        ClientPublicKey clientKey = session.getClientPublicKey();
        channel.eventLoop().execute(() -> {
            if (options != null) {
                options.resume(username, loginUuid);
                return;
            }
            if (!channel.isActive() || !active() || (translated != null && !ViaLogin.release(channel, session))) {
                return;
            }

            if (allowPremiumUuid) {
                setPremiumUUID(uuid);
            }
            receiveFakeStartPacket(username, clientKey, loginUuid);
        });
    }

    private void setPremiumUUID(UUID premiumUUID) {
        if (plugin.getConfig().getBoolean("premiumUuid") && premiumUUID != null) {
            try {
                Object networkManager = getNetworkManager();
                //https://github.com/bergerkiller/CraftSource/blob/master/net.minecraft.server/NetworkManager.java#L69

                Class<?> managerClass = networkManager.getClass();
                FieldAccessor accessor = Accessors.getFieldAccessorOrNull(managerClass, "spoofedUUID", UUID.class);
                accessor.set(networkManager, premiumUUID);
            } catch (Exception exc) {
                plugin.getLog().error("Error setting premium uuid of {}", session.getRequestUsername(), exc);
            }
        }
    }

    //try to get the networkManager from ProtocolLib
    Object getNetworkManager() throws ClassNotFoundException {
        NettyChannelInjector injectorContainer = ProtocolLibCompat.getInjector(
                plugin.getLog(), plugin.getCore().isDebug(), player);

        FieldAccessor accessor = Accessors.getFieldAccessorOrNull(
                NettyChannelInjector.class, "networkManager", Object.class
        );
        return accessor.get(injectorContainer);
    }

    boolean enableEncryption(SecretKey loginKey) throws IllegalArgumentException {
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Enabling onlinemode encryption for {} from {}", session.getRequestUsername(),
                    plugin.getCore().getAddressLog().format(player.getAddress()));
        }
        // Initialize method reflections
        EncryptionMethods methods = resolveEncryptionMethods();

        try {
            Object networkManager = this.getNetworkManager();

            // If cipherMethod is null - use old encryption (pre MC 1.16.4), otherwise use the new cipher one
            if (methods.keyMethod != null) {
                // Encrypt/decrypt packet flow, this behaviour is expected by the client
                methods.keyMethod.invoke(networkManager, loginKey);
            } else {
                // Create ciphers from login key
                Object decryptionCipher = methods.cipherMethod.invoke(null, Cipher.DECRYPT_MODE, loginKey);
                Object encryptionCipher = methods.cipherMethod.invoke(null, Cipher.ENCRYPT_MODE, loginKey);

                // Encrypt/decrypt packet flow, this behaviour is expected by the client
                methods.encryptionMethod.invoke(networkManager, decryptionCipher, encryptionCipher);
            }
        } catch (Exception ex) {
            disconnect("error-kick", "Couldn't enable encryption", ex);
            return false;
        }

        return true;
    }

    private static EncryptionMethods resolveEncryptionMethods() {
        EncryptionMethods resolved = encryptionMethods;
        if (resolved != null) {
            return resolved;
        }

        Class<?> networkManagerClass = MinecraftReflection.getNetworkManagerClass();
        Method keyMethod;
        Method encryptionMethod = null;
        Method cipherMethod = null;
        try {
            // Try to get the old (pre MC 1.16.4) encryption method
            keyMethod = FuzzyReflection.fromClass(networkManagerClass)
                    .getMethodByParameters("a", SecretKey.class);
        } catch (IllegalArgumentException exception) {
            keyMethod = null;
            // Get the new encryption method
            encryptionMethod = FuzzyReflection.fromClass(networkManagerClass)
                    .getMethodByParameters("a", Cipher.class, Cipher.class);

            Class<?> encryptionClass = MinecraftReflection.getMinecraftClass(
                    "util." + ENCRYPTION_CLASS_NAME, ENCRYPTION_CLASS_NAME
            );

            // Get the needed Cipher helper method (used to generate ciphers from login key)
            cipherMethod = FuzzyReflection.fromClass(encryptionClass)
                    .getMethodByParameters("a", int.class, Key.class);
        }

        resolved = new EncryptionMethods(keyMethod, encryptionMethod, cipherMethod);
        encryptionMethods = resolved;
        return resolved;
    }

    private void disconnect(String reasonKey, String logMessage, Object... arguments) {
        // The async verification can outlive the connection (e.g. the user cancelled the
        // login while Mojang was still answering). Don't log a scary error or kick a ghost.
        if (!ProtocolLibCompat.isConnectionActive(plugin.getLog(), plugin.getCore().isDebug(), player)) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Skipping disconnect for {}: connection already closed",
                        session.getRequestUsername());
            }
            return;
        }

        plugin.getLog().error(logMessage, arguments);
        kickPlayer(plugin.getCore().getMessage(reasonKey));
    }

    @SuppressWarnings("deprecation") // kickPlayer needed — login state, kick(Component) won't work
    void kickPlayer(String reason) {
        try {
            PacketContainer kickPacket = new PacketContainer(DISCONNECT);
            kickPacket.getChatComponents().write(0, WrappedChatComponent.fromText(reason));
            //send kick packet at login state
            //the normal event.getPlayer.kickPlayer(String) method does only work at play state
            ProtocolLibrary.getProtocolManager().sendServerPacket(player, kickPacket);
            //tell the server that we want to close the connection
            player.kickPlayer("Disconnect");
        } catch (Exception ex) {
            // The player already disconnected while the async session verification was running
            // (e.g. the user cancelled the connection). ProtocolLib throws an NPE when resolving
            // the NetworkManager of a player whose connection is closed — nothing left to kick.
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Cannot kick {}: connection already closed ({})",
                        session.getRequestUsername(), ex.getClass().getSimpleName());
            }
        }
    }

    //fake a new login packet in order to let the server handle all the other stuff
    void receiveFakeStartPacket(String username, ClientPublicKey clientKey, UUID uuid) {
        PacketContainer startPacket;
        if (new MinecraftVersion(1, 20, 2).atOrAbove()) {
            startPacket = new PacketContainer(START);
            startPacket.getStrings().write(0, username);
            startPacket.getUUIDs().write(0, uuid);
        } else if (new MinecraftVersion(1, 19, 3).atOrAbove()) {
            startPacket = new PacketContainer(START);
            startPacket.getStrings().write(0, username);
            startPacket.getOptionals(Converters.passthrough(UUID.class)).write(0, Optional.of(uuid));
        } else if (new MinecraftVersion(1, 19, 0).atOrAbove()) {
            startPacket = new PacketContainer(START);
            startPacket.getStrings().write(0, username);

            EquivalentConverter<WrappedProfileKeyData> converter = BukkitConverters.getWrappedPublicKeyDataConverter();
            Optional<WrappedProfileKeyData> wrappedKey = Optional.ofNullable(clientKey).map(key ->
                    new WrappedProfileKeyData(clientKey.expiry(), clientKey.key(), clientKey.signature())
            );

            startPacket.getOptionals(converter).write(0, wrappedKey);
        } else {
            //uuid is ignored by the packet definition
            WrappedGameProfile fakeProfile = new WrappedGameProfile(UUID.randomUUID(), username);

            Class<?> profileHandleType = fakeProfile.getHandleType();
            Class<?> packetHandleType = PacketRegistry.getPacketClassFromType(START);
            ConstructorAccessor startCons = Accessors.getConstructorAccessorOrNull(packetHandleType, profileHandleType);
            startPacket = new PacketContainer(START, startCons.invoke(fakeProfile.getHandle()));
        }

        //we don't want to handle our own packets so ignore filters
        ProtocolLibrary.getProtocolManager().receiveClientPacket(player, startPacket, false);
    }
}
