/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.compat;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;

import org.bukkit.Bukkit;

import java.lang.reflect.Method;

/** Delivers AuthMe premium-state notifications to the proxy or queues them for relay. */
final class AuthMeProxyNotifier {

    interface SenderLookup {
        Object get() throws Exception;
    }

    private AuthMeProxyNotifier() {
    }

    /**
     * Resolves AuthMe's {@code BungeeSender} and invokes the given premium notification on
     * it. Silently no-ops when AuthMe's proxy integration is disabled (there is no remote
     * cache to update) and warns when the sender cannot be resolved at all.
     *
     * <p>AuthMe can only deliver this message while a player is online to carry it; its
     * {@code BungeeSender} picks one and otherwise drops the notification after a warning of
     * its own. Instead of sending into that void, the notification is queued and relayed once
     * anybody reaches the play phase. This matters most for {@code premium.unset}: the proxy's
     * premium set drives {@code forceOnlineMode()}, so losing that direction locks a demoted
     * player out until the proxy restarts.</p>
     *
     * @param plugin       the FastLoginPlus plugin
     * @param senderLookup resolves AuthMe's {@code BungeeSender}
     * @param playerName   the player name
     * @param methodName   the {@code BungeeSender} method to invoke
     * @param action       short action label used in log messages
     * @param isSet        true for {@code premium.set}, false for {@code premium.unset}
     * @return true if the notification was handed to AuthMe
     */
    static boolean notifyProxyPremium(FastLoginBukkit plugin, SenderLookup senderLookup,
                                      String playerName, String methodName, String action, boolean isSet) {
        try {
            Object sender = senderLookup.get();
            boolean proxyEnabled = false;
            if (sender != null) {
                Method isEnabled = sender.getClass().getMethod("isEnabled");
                proxyEnabled = Boolean.TRUE.equals(isEnabled.invoke(sender));
            }

            // AuthMe picks its carrier from the very same list (its BukkitService delegates
            // straight to Bukkit#getOnlinePlayers), so this probe cannot count a player that
            // AuthMe would not. BungeeManager is the second gate: AuthMe's bungeecord hook
            // being on does not prove a proxy is in front of this server, and queueing for a
            // proxy that never answers would only rotate the entry forever.
            if (proxyEnabled && !plugin.getBungeeManager().isEnabled()) {
                plugin.getPendingRelayStore().removePremiumNotice(playerName);
                warnProxyCacheStale(plugin, playerName, action);
                return false;
            }
            boolean carrierAvailable = proxyEnabled && !Bukkit.getOnlinePlayers().isEmpty();

            switch (AuthMePremiumIntegrator.decideProxySync(sender != null, proxyEnabled, carrierAvailable)) {
                case WARN:
                    warnProxyCacheStale(plugin, playerName, action);
                    return false;
                case SKIP:
                    // No proxy integration configured - nothing to keep in sync.
                    return false;
                case QUEUE:
                    if (plugin.getPendingRelayStore().queuePremiumNotice(playerName, isSet)) {
                        // schedule a retry only for a newly queued entry - an entry already
                        // waiting has a live retry task, which reads the latest state at
                        // send time
                        plugin.schedulePremiumRelay(playerName);
                        plugin.getLog().info("Queued AuthMe premium.{} for {} — no online player "
                                + "available as message carrier; relaying once one is",
                            action, playerName);
                    }
                    return false;
                default:
                    Method notify = sender.getClass().getMethod(methodName, String.class);
                    notify.invoke(sender, playerName);
                    // a direct send supersedes anything still queued for the same player
                    plugin.getPendingRelayStore().removePremiumNotice(playerName);
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Sent premium.{} notification to proxy for {}",
                            action, playerName);
                    }
                    return true;
            }
        } catch (Exception e) {
            warnProxyCacheStale(plugin, playerName, action);
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("notifyProxyPremium({}) failed: {}", action, e);
            }
            return false;
        }
    }

    /**
     * Warns that the proxy's premium cache could not be updated. The cracked direction is
     * the dangerous one: a stale entry makes the proxy force online-mode for a player who
     * is no longer premium, locking them out until the proxy resyncs.
     *
     * @param plugin     the FastLoginPlus plugin
     * @param playerName the player name
     * @param action     short action label used in the message
     */
    private static void warnProxyCacheStale(FastLoginBukkit plugin, String playerName, String action) {
        plugin.getLog().warn(
            "Could not send the AuthMe premium.{} message for {}. If AuthMe runs on both the "
                + "proxy and the backend, the proxy premium cache is now stale: a player switched "
                + "to cracked stays forced into online-mode and cannot join until the proxy "
                + "restarts with a player online to trigger the resync.",
            action, playerName);
    }
}
