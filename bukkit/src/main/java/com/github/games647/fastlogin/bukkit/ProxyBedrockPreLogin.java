/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.hooks.PreLoginAuthPlugin;
import com.github.games647.fastlogin.core.hooks.bedrock.BedrockSession;
import com.github.games647.fastlogin.core.hooks.bedrock.FloodgatePreLoginAuth;
import com.github.games647.fastlogin.protocol.BedrockClaim;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.bukkit.entity.Player;

import java.net.SocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Proxy-first AuthMe bridge. No optional Floodgate API is linked here. */
public final class ProxyBedrockPreLogin {
    private final FastLoginBukkit plugin;
    // LOWEST and HIGHEST run on the same event thread. Configure may use another thread.
    private final Cache<Thread, Capture> captures = CacheBuilder.newBuilder().weakKeys().maximumSize(4096)
            .expireAfterWrite(2, TimeUnit.MINUTES).build();
    private final Cache<SocketAddress, Capture> admitted = CacheBuilder.newBuilder().weakKeys().maximumSize(4096)
            .expireAfterWrite(2, TimeUnit.MINUTES).build();
    private final Cache<UUID, Boolean> usedNonces = CacheBuilder.newBuilder()
            .expireAfterWrite(125, TimeUnit.SECONDS).build();
    private final Cache<SocketAddress, Decision> decisions = CacheBuilder.newBuilder().maximumSize(4096)
            .expireAfterWrite(2, TimeUnit.MINUTES).build();
    private final Cache<Player, Decision> handledPlayers = CacheBuilder.newBuilder().weakKeys()
            .maximumSize(4096).build();

    public ProxyBedrockPreLogin(FastLoginBukkit plugin) {
        this.plugin = plugin;
    }

    // Capture the live, pre-cache profile. Absence clears every reconnect's old pending state.
    public void capture(String name, UUID uuid, Object profile) {
        captures.invalidate(Thread.currentThread());
        if (!plugin.getBungeeManager().isEnabled()) {
            return;
        }
        try {
            List<String> values = SpigotProfileReader.readProfile(profile, "pre-login").bedrock;
            if (!values.isEmpty()) {
                // Even a malformed declaration must not fall back to local policy or Java auto-auth.
                String wire = values.size() == 1 ? values.get(0) : null;
                BedrockClaim claim = verify(wire, name, uuid);
                if (claim != null && !consumeNonce(claim.getNonce())) {
                    claim = null;
                }
                captures.put(Thread.currentThread(), new Capture(name, uuid, wire, claim));
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            debug("Could not read early Bedrock facts for {}", name);
        }
    }

    public boolean hasDeclaration(String name, UUID uuid) {
        Capture capture = captures.getIfPresent(Thread.currentThread());
        return capture != null && capture.name.equals(name) && capture.uuid.equals(uuid);
    }

    public boolean hasTrustedDeclaration(String name, UUID uuid) {
        Capture capture = captures.getIfPresent(Thread.currentThread());
        return capture != null && capture.claim != null && capture.name.equals(name) && capture.uuid.equals(uuid);
    }

    /**
     * Consumes this login thread's captured declaration and binds it to the client socket.
     *
     * @param name the logging-in player's name
     * @param uuid the connection UUID
     * @param client the client socket address, or null
     * @return null when no declaration was captured, otherwise whether its claim was verified
     */
    public Boolean admit(String name, UUID uuid, SocketAddress client) {
        Capture capture = captures.asMap().remove(Thread.currentThread());
        if (capture == null || !capture.name.equals(name) || !capture.uuid.equals(uuid)) {
            return null;
        }
        if (client != null) {
            admitted.put(client, capture);
        }
        return capture.claim != null;
    }

    // Return true for Bedrock declarations, including rejected ones, to exclude Java fallback.
    public boolean configure(Object profile, String name, UUID uuid, SocketAddress address) {
        if (address != null && !admitted.asMap().containsKey(address)) {
            Capture capture = captures.asMap().remove(Thread.currentThread());
            if (capture != null && capture.name.equals(name) && capture.uuid.equals(uuid)) {
                admitted.put(address, capture);
            }
        }
        return configure(profile, name, uuid, address, address);
    }

    public boolean configure(Object profile, String name, UUID uuid, SocketAddress address, SocketAddress client) {
        if (!plugin.getBungeeManager().isEnabled()) {
            return false;
        }
        Capture captured = client == null ? null : admitted.asMap().remove(client);
        List<String> values;
        try {
            values = SpigotProfileReader.readProfile(profile, "configure").bedrock;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            if (captured != null && address != null) {
                decisions.put(address, new Decision(uuid, address));
            }
            return captured != null;
        }
        if (captured == null && values.isEmpty()) {
            return false;
        }
        if (address == null) {
            return true;
        }
        Decision decision = new Decision(uuid, address);
        decisions.put(address, decision);
        if (captured == null || captured.claim == null || !captured.name.equals(name)
                || !captured.uuid.equals(uuid) || values.size() != 1
                || !captured.wire.equals(values.get(0)) || verify(captured.wire, name, uuid) == null) {
            debug("Rejected unbound, unsigned or stale proxy Bedrock facts for {}", name);
            return true;
        }
        execute(name, captured.claim, decision);
        return true;
    }

    private void execute(String name, BedrockClaim claim, Decision decision) {
        AuthPlugin<Player> hook = plugin.getCore().getAuthPluginHook();
        if (!(hook instanceof PreLoginAuthPlugin)) {
            decision.outcome = FloodgatePreLoginAuth.Outcome.UNSUPPORTED;
        } else if (plugin.isServerFullyStarted()) {
            decision.outcome = new FloodgatePreLoginAuth(plugin.getCore()).handle(name,
                    new BedrockSession(claim.isLinked(), claim.getAutoLogin(), claim.getAutoRegister(),
                             claim.getAllowConflict()), (PreLoginAuthPlugin) hook,
                    claim.isLinked() ? decision.uuid : null);
            debug("Proxy Bedrock pre-login for {}: {}", name, decision.outcome);
        }
    }

    /**
     * Ownership suppresses alternatives; it does not mean authentication was requested or completed.
     *
     * @param player the actual connection's player
     * @return whether a Bedrock declaration owns this connection's decision
     */
    public boolean isHandled(Player player) {
        return decision(player) != null;
    }

    public FloodgatePreLoginAuth.Outcome getOutcome(Player player) {
        Decision decision = decision(player);
        return decision == null ? null : decision.outcome;
    }

    public boolean isAuthenticationRequested(Player player) {
        FloodgatePreLoginAuth.Outcome outcome = getOutcome(player);
        return outcome == FloodgatePreLoginAuth.Outcome.LOGIN_REQUESTED
                || outcome == FloodgatePreLoginAuth.Outcome.REGISTERED_AND_LOGIN_REQUESTED;
    }

    private Decision decision(Player player) {
        if (handledPlayers.getIfPresent(player) != null) {
            return handledPlayers.getIfPresent(player);
        }
        // Spigot has no usable PLAY connection during PlayerLoginEvent. Only Paper's configure
        // decisions need the full-address handoff; Spigot binds the actual Player directly.
        if (!plugin.isPaper()) {
            return null;
        }
        SocketAddress raw = player.spigot() == null ? null : player.spigot().getRawAddress();
        Decision request = raw == null ? null : decisions.getIfPresent(raw);
        if (request != null && request.uuid.equals(player.getUniqueId())
                && request.address != null && request.address.equals(player.spigot().getRawAddress())) {
            handledPlayers.put(player, request);
            decisions.asMap().remove(raw, request);
            return request;
        }
        return null;
    }

    /**
     * Inspect the actual Spigot login Player before Java admission or local Floodgate policy.
     *
     * @param player the live login player, not a cached profile carrier
     * @return whether a declaration was found, or profile access failed closed
     */
    public boolean inspectSpigot(Player player) {
        if (plugin.isPaper() || !plugin.getBungeeManager().isEnabled()) {
            return false;
        }
        if (handledPlayers.getIfPresent(player) != null) {
            return true;
        }
        List<String> values;
        try {
            values = SpigotProfileReader.read(player).bedrock;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // An unreadable live profile cannot prove absence of a declaration.
            handledPlayers.put(player, new Decision(player.getUniqueId(), null));
            return true;
        }
        if (values.isEmpty()) {
            return false;
        }
        Decision decision = new Decision(player.getUniqueId(), null);
        handledPlayers.put(player, decision);
        String wire = values.size() == 1 ? values.get(0) : null;
        BedrockClaim claim = verify(wire, player.getName(), player.getUniqueId());
        if (claim != null && consumeNonce(claim.getNonce())) {
            decision.claim = claim;
            decision.wire = wire;
        }
        return true;
    }

    public boolean isTrustedSpigot(Player player) {
        Decision decision = handledPlayers.getIfPresent(player);
        return decision != null && decision.claim != null && decision.uuid.equals(player.getUniqueId());
    }

    /**
     * Called only after all login admission checks; never invokes a Player-based auth API.
     *
     * @param player the admitted connection's player
     * @return whether declaration ownership excludes the compatibility fallback
     */
    public boolean loginSpigot(Player player) {
        Decision decision = handledPlayers.getIfPresent(player);
        if (decision == null) {
            return false;
        }
        if (!isTrustedSpigot(player) || decision.executed) {
            return true;
        }
        decision.executed = true;
        try {
            List<String> values = SpigotProfileReader.read(player).bedrock;
            if (values.size() == 1 && decision.wire.equals(values.get(0))
                    && verify(decision.wire, player.getName(), player.getUniqueId()) != null) {
                execute(player.getName(), decision.claim, decision);
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            debug("Could not revalidate live Bedrock facts for {}", player.getName());
        }
        return true;
    }

    private BedrockClaim verify(String wire, String name, UUID uuid) {
        try {
            return BedrockClaim.verify(wire, name, uuid, plugin.getBungeeManager().getAllowedProxyIds(),
                    System.currentTimeMillis(), plugin.getClaimKeys());
        } catch (RuntimeException rejected) {
            return null;
        }
    }

    private boolean consumeNonce(UUID nonce) {
        synchronized (usedNonces) {
            usedNonces.cleanUp();
            // Do not evict a still-live nonce to make room: saturation must fail closed.
            return usedNonces.size() < 65536
                    && usedNonces.asMap().putIfAbsent(nonce, Boolean.TRUE) == null;
        }
    }

    private void debug(String message, Object... args) {
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info(message, args);
        }
    }

    private static final class Capture {
        private final String name;
        private final UUID uuid;
        private final String wire;
        private final BedrockClaim claim;

        private Capture(String name, UUID uuid, String wire, BedrockClaim claim) {
            this.name = name;
            this.uuid = uuid;
            this.wire = wire;
            this.claim = claim;
        }
    }

    private static final class Decision {
        private final UUID uuid;
        private final SocketAddress address;
        private volatile FloodgatePreLoginAuth.Outcome outcome;
        private BedrockClaim claim;
        private String wire;
        private boolean executed;

        private Decision(UUID uuid, SocketAddress address) {
            this.uuid = uuid;
            this.address = address;
        }
    }
}
