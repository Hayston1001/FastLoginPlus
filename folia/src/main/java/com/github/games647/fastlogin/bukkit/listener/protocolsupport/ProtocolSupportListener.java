/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocolsupport;

import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.bukkit.event.BukkitFastLoginPreLoginEvent;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.AntiBotService.Action;

import com.github.games647.fastlogin.bukkit.event.BukkitFastLoginAntiBotEvent;
import com.github.games647.fastlogin.core.shared.JoinManagement;
import com.github.games647.fastlogin.core.shared.event.FastLoginPreLoginEvent;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import protocolsupport.api.events.ConnectionCloseEvent;
import protocolsupport.api.events.PlayerLoginStartEvent;
import protocolsupport.api.events.PlayerProfileCompleteEvent;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public class ProtocolSupportListener extends JoinManagement<Player, CommandSender, ProtocolLoginSource>
        implements Listener {

    private final FastLoginBukkit plugin;
    private final AntiBotService antiBotService;
    private final Cache<InetSocketAddress, ProtocolLoginSource> connections = CacheBuilder.newBuilder()
            .expireAfterWrite(2, TimeUnit.MINUTES).build();

    public ProtocolSupportListener(FastLoginBukkit plugin, AntiBotService antiBotService) {
        super(plugin.getCore(), plugin.getCore().getAuthPluginHook(), plugin.getBedrockService());

        this.plugin = plugin;
        this.antiBotService = antiBotService;
    }

    @EventHandler
    public void onLoginStart(PlayerLoginStartEvent loginStartEvent) {
        if (loginStartEvent.isLoginDenied() || plugin.getCore().getAuthPluginHook() == null) {
            return;
        }

        String username = loginStartEvent.getConnection().getProfile().getName();
        InetSocketAddress address = loginStartEvent.getConnection().getRawAddress();
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Incoming login request for {} from {}", username,
                    plugin.getCore().getAddressLog().format(address));
        }

        Action action = antiBotService.onIncomingConnection(address, username);
        if (action != Action.Continue) {
            BukkitFastLoginAntiBotEvent antiBotEvent =
                    new BukkitFastLoginAntiBotEvent(address, username, action);
            plugin.getServer().getPluginManager().callEvent(antiBotEvent);
            if (antiBotEvent.isCancelled()) {
                action = Action.Continue;
            }
        }

        switch (action) {
            case Block:
                String message = plugin.getCore().getMessage("kick-antibot");
                loginStartEvent.denyLogin(message);
                break;
            case Continue:
            default:
                //remove old data every time on a new login in order to keep the session only for one person
                ProtocolLoginSource source = new ProtocolLoginSource(loginStartEvent);
                synchronized (connections) {
                    connections.put(address, source);
                    plugin.removeSession(address);
                }
                // ProtocolSupport consumes the denial and online mode immediately on event return.
                super.onLogin(username, source);
                break;
        }
    }

    @EventHandler
    public void onConnectionClosed(ConnectionCloseEvent closeEvent) {
        InetSocketAddress address = closeEvent.getConnection().getRawAddress();
        synchronized (connections) {
            ProtocolLoginSource source = connections.getIfPresent(address);
            if (source == null || source.getLoginStartEvent().getConnection() == closeEvent.getConnection()) {
                connections.invalidate(address);
                plugin.removeSession(address);
            }
        }
    }

    @EventHandler
    public void onPropertiesResolve(PlayerProfileCompleteEvent profileCompleteEvent) {
        InetSocketAddress address = profileCompleteEvent.getConnection().getRawAddress();

        ProtocolLoginSource source = connections.getIfPresent(address);
        if (source == null || source.getLoginStartEvent().getConnection() != profileCompleteEvent.getConnection()) {
            return;
        }
        BukkitLoginSession session = source.takePending();
        if (session == null) {
            return;
        }

        if (profileCompleteEvent.getConnection().getProfile().isOnlineMode()) {
            session.setVerifiedPremium(true);
            // Same reason as the proxy paths: carry the verified Mojang UUID into the session.
            // ProtocolSupport applies the offline rewrite below to this very profile object once
            // the event returns, so afterwards neither resolvePremiumUuid source is v4 and AuthMe
            // would never get a premium_uuid written.
            UUID connectionUuid = profileCompleteEvent.getConnection().getProfile().getUUID();
            session.setUuid(connectionUuid);
            // this connection passed the Mojang verification: it refutes any
            // pending same-name cracked suspicion for the name
            String username = Optional.ofNullable(profileCompleteEvent.getForcedName())
                    .orElse(profileCompleteEvent.getConnection().getProfile().getName());
            plugin.getCore().resetVerificationState(username);

            if (!plugin.getConfig().getBoolean("premiumUuid")) {
                // The forced offline UUID is what the pre-login event reports for this
                // connection, so the session has to carry that identifier, not the Mojang one.
                UUID offlineUuid = UUIDAdapter.generateOfflineId(username);
                session.setConnectionUuid(offlineUuid);
                profileCompleteEvent.setForcedUUID(offlineUuid);
            } else {
                session.setConnectionUuid(connectionUuid);
            }
        }
        // Start the join cache lifetime only after the handshake, and never revive a closed connection.
        synchronized (connections) {
            if (connections.getIfPresent(address) == source) {
                plugin.putSession(address, session);
            }
        }
    }

    @Override
    public FastLoginPreLoginEvent callFastLoginPreLoginEvent(String username, ProtocolLoginSource source,
                                                             StoredProfile profile) {
        BukkitFastLoginPreLoginEvent event = new BukkitFastLoginPreLoginEvent(username, source, profile);
        plugin.getServer().getPluginManager().callEvent(event);
        return event;
    }

    @Override
    public void requestPremiumLogin(ProtocolLoginSource source, StoredProfile profile, String username,
                                    boolean registered) {
        source.enableOnlinemode();

        plugin.getCore().markPendingVerification(username);

        BukkitLoginSession playerSession = new BukkitLoginSession(username, registered, profile);
        // Connection UUID the pre-login event will report while the offline UUID is still in
        // place; onPropertiesResolve updates it when the premium UUID is kept instead.
        playerSession.setConnectionUuid(UUIDAdapter.generateOfflineId(username));
        source.setPending(playerSession);
    }

    @Override
    public void startCrackedSession(ProtocolLoginSource source, StoredProfile profile, String username) {
        plugin.prepareCrackedAccount(username, profile.isExistingPlayer());
        BukkitLoginSession loginSession = new BukkitLoginSession(username, profile);
        loginSession.setConnectionUuid(UUIDAdapter.generateOfflineId(username));
        source.setPending(loginSession);
    }
}
