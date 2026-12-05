/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.antibot;

import com.google.common.base.Ticker;

import java.net.InetAddress;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages temporary IP bans with automatic expiration.
 *
 * <p>Expired entries are cleaned up lazily during {@link #isBanned}.</p>
 */
public class IpBanManager {

    private final Ticker ticker;
    private final ConcurrentHashMap<InetAddress, Long> bans;

    // Hard ceiling on active bans - auto-bans happen on top of the admin
    // endpoint, so a table flood must be bounded
    public static final int MAX_BANS = 10_000;

    public IpBanManager(Ticker ticker) {
        this.ticker = ticker;
        this.bans = new ConcurrentHashMap<>();
    }

    /**
     * Ban an IP address for the specified duration.
     *
     * @param address    the IP to ban
     * @param durationMs ban duration in milliseconds
     */
    public void ban(InetAddress address, long durationMs) {
        long nowMs = ticker.read() / 1_000_000;
        if (bans.size() >= MAX_BANS && !bans.containsKey(address)) {
            // try to free expired entries first; if the table is still full,
            // drop the new ban - bounded memory wins over remembering every
            // attacker IP forever
            cleanup();
            if (bans.size() >= MAX_BANS) {
                return;
            }
        }
        bans.put(address, nowMs + durationMs);
    }

    /**
     * Check if an IP address is currently banned.
     *
     * @param address the IP to check
     * @return true if banned and not yet expired
     */
    public boolean isBanned(InetAddress address) {
        Long unbanTime = bans.get(address);
        if (unbanTime == null) {
            return false;
        }

        long nowMs = ticker.read() / 1_000_000;
        if (nowMs >= unbanTime) {
            // expired — remove and return not banned
            bans.remove(address, unbanTime);
            return false;
        }

        return true;
    }

    /**
     * Remove all expired ban entries.
     */
    public void cleanup() {
        long nowMs = ticker.read() / 1_000_000;
        Iterator<Map.Entry<InetAddress, Long>> it = bans.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<InetAddress, Long> entry = it.next();
            if (nowMs >= entry.getValue()) {
                it.remove();
            }
        }
    }

    /**
     * Get the number of currently active bans (including not-yet-expired).
     * Intended for testing and monitoring.
     *
     * @return the number of active ban entries
     */
    public int banCount() {
        return bans.size();
    }

    /**
     * Remove a ban for the specified IP address.
     *
     * @param address the IP to unban
     * @return true if the IP was banned and has been removed
     */
    public boolean unban(InetAddress address) {
        return bans.remove(address) != null;
    }

    /**
     * Get a list of currently banned IP addresses and how long each ban
     * is still going to last.
     *
     * <p>Expired entries are cleaned up lazily during this call.</p>
     *
     * @return a list of maps containing "ip" and "remainingMs" keys
     */
    public java.util.List<java.util.Map<String, Object>> getBannedIps() {
        cleanup();

        java.util.List<java.util.Map<String, Object>> result = new java.util.ArrayList<>();
        long nowMs = ticker.read() / 1_000_000;

        for (java.util.Map.Entry<InetAddress, Long> entry : bans.entrySet()) {
            java.util.Map<String, Object> banInfo = new java.util.HashMap<>();
            banInfo.put("ip", entry.getKey().getHostAddress());
            banInfo.put("remainingMs", entry.getValue() - nowMs);
            result.add(banInfo);
        }

        return result;
    }
}
