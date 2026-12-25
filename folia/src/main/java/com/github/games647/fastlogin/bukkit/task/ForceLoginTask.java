/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.task;

import com.github.games647.fastlogin.bukkit.BukkitLoginSession;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.bukkit.event.BukkitFastLoginAutoLoginEvent;
import com.github.games647.fastlogin.core.PremiumStatus;
import com.github.games647.fastlogin.core.message.SuccessMessage;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.ForceLoginManagement;
import com.github.games647.fastlogin.core.shared.LoginSession;
import com.github.games647.fastlogin.core.shared.event.FastLoginAutoLoginEvent;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.metadata.FixedMetadataValue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Folia-adapted ForceLoginTask.
 *
 * Checks online status on the player's owning region.
 */
public class ForceLoginTask extends ForceLoginManagement<Player, CommandSender, BukkitLoginSession, FastLoginBukkit> {

    public ForceLoginTask(FastLoginCore<Player, CommandSender, FastLoginBukkit> core, Player player,
                          BukkitLoginSession session) {
        super(core, player, session);
    }

    @Override
    public void run() {
        FastLoginBukkit plugin = core.getPlugin();
        if (!plugin.isServerFullyStarted() || plugin.getProxyBedrockPreLogin() != null
                && plugin.getProxyBedrockPreLogin().isHandled(player)) {
            return;
        }
        player.setMetadata(core.getPlugin().getName(), new FixedMetadataValue(plugin, true));

        if (session != null && !session.getUsername().equals(player.getName())) {
            String playerName = player.getName();
            plugin.getLog().warn("Player username {} is not matching session {}", playerName, session.getUsername());
            return;
        }

        if (core.getAuthPluginHook() == null) {
            return;
        }
        super.run();
        if (session == null || !player.isOnline()) {
            return;
        }

        PremiumStatus status = PremiumStatus.CRACKED;
        if (isOnlineMode()) {
            status = PremiumStatus.PREMIUM;
        }

        plugin.getPremiumPlayers().put(player.getUniqueId(), status);

        StoredProfile profile = session.getProfile();
        if (profile != null) {
            FloodgateState floodgate = profile.getFloodgate();
            if (floodgate != null) {
                plugin.getPlayerFloodgateState().put(player.getUniqueId(), floodgate);
            }
        }
    }

    @Override
    public FastLoginAutoLoginEvent callFastLoginAutoLoginEvent(LoginSession session, StoredProfile profile) {
        BukkitFastLoginAutoLoginEvent event = new BukkitFastLoginAutoLoginEvent(session, profile);
        core.getPlugin().getServer().getPluginManager().callEvent(event);
        return event;
    }

    @Override
    public void onForceActionSuccess(LoginSession session) {
        if (this.session.isVerifiedPremium() && core.getPlugin().markConfirmedAccount(player, session.getUuid())) {
            forceLogin(player);
        }
        if (core.getPlugin().getBungeeManager().isEnabled()) {
            core.getPlugin().getBungeeManager().sendPluginMessage(player, new SuccessMessage());
        }
    }

    @Override
    public String getName(Player player) {
        return player.getName();
    }

    @Override
    public void denyLogin(Player player, String message) {
        player.getScheduler().run(core.getPlugin(), task -> player.kickPlayer(message), null);
    }

    @Override
    protected void notifyPasswordLogin() {
        player.getScheduler().run(core.getPlugin(), task -> core.getPlugin().sendPasswordNotice(player), null);
    }

    @Override
    protected void notifyPremiumPolicyDisabled() {
        player.getScheduler().run(core.getPlugin(), task -> core.getPlugin().sendPremiumPolicyNotice(player), null);
    }

    @Override
    public boolean isOnline(Player player) {
        return checkOnline(player, 5, TimeUnit.SECONDS);
    }

    boolean checkOnline(Player player, long timeout, TimeUnit unit) {
        FastLoginBukkit plugin = core.getPlugin();
        FutureTask<Boolean> check = new FutureTask<>(player::isOnline);
        try {
            if (Bukkit.isOwnedByCurrentRegion(player)) {
                check.run();
            } else if (player.getScheduler().run(plugin, task -> check.run(), () -> check.cancel(false)) == null) {
                return false;
            }
            try {
                return check.get(timeout, unit);
            } catch (TimeoutException delayed) {
                if (!check.cancel(false)) {
                    // Completion or retirement won the race with the timeout.
                    return check.get();
                }
                // A delayed tick does not imply a disconnect. A reconnect has a different Player instance.
                plugin.getLog().warn("Region online check timed out for {}; checking the current connection",
                        player.getUniqueId());
                return plugin.isEnabled() && plugin.getServer().getPlayer(player.getUniqueId()) == player;
            }
        } catch (CancellationException retired) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            plugin.getLog().error("Interrupted while checking online status for {}", player.getName(), ex);
            return false;
        } catch (ExecutionException | RuntimeException ex) {
            plugin.getLog().error("Failed to perform thread-safe online check for {}", player.getName(), ex);
            return false;
        } finally {
            check.cancel(false);
        }
    }

    @Override
    public boolean isOnlineMode() {
        return session.isVerifiedPremium();
    }

    @Override
    protected boolean usesStandaloneJavaDecision() {
        // A standalone Floodgate compatibility session may set the legacy
        // premium flag, but does not carry a verified Mojang UUID.
        return !core.getPlugin().getBungeeManager().isEnabled() && session.getUuid() != null;
    }
}
