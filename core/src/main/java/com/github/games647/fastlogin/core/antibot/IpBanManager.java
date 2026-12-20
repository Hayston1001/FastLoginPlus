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

    /** Source recorded for bans created by the anti-bot rate limit. */
    public static final String SOURCE_AUTO = "auto";

    /** Source recorded for bans created through the management panel. */
    public static final String SOURCE_PANEL = "panel";

    /** Reason recorded for bans created by the anti-bot rate limit. */
    public static final String AUTO_BAN_REASON = "rate-limit";

    private final Ticker ticker;
    private final ConcurrentHashMap<InetAddress, BanEntry> bans;

    // Hard ceiling on active bans - auto-bans happen on top of the admin
    // endpoint, so a table flood must be bounded
    public static final int MAX_BANS = 10_000;

    public IpBanManager(Ticker ticker) {
        this.ticker = ticker;
        this.bans = new ConcurrentHashMap<>();
    }

    /**
     * Ban an IP address on behalf of the anti-bot rate limit.
     *
     * @param address    the IP to ban
     * @param durationMs ban duration in milliseconds
     * @return true if the ban was recorded, false if the table is full
     */
    public boolean ban(InetAddress address, long durationMs) {
        return ban(address, durationMs, SOURCE_AUTO, AUTO_BAN_REASON);
    }

    /**
     * Ban an IP address for the specified duration, recording who issued the
     * ban and why.
     *
     * <p>An existing entry is replaced (the new duration and metadata win),
     * which is how re-bans have always extended a ban.</p>
     *
     * @param address    the IP to ban
     * @param durationMs ban duration in milliseconds
     * @param source     who issued the ban (see {@link #SOURCE_AUTO}/{@link #SOURCE_PANEL})
     * @param reason     human-readable reason, may be empty
     * @return true if the ban was recorded, false if the table is full and the
     *         address is not already banned
     */
    public boolean ban(InetAddress address, long durationMs, String source, String reason) {
        long nowMs = ticker.read() / 1_000_000;
        if (bans.size() >= MAX_BANS && !bans.containsKey(address)) {
            // try to free expired entries first; if the table is still full,
            // drop the new ban - bounded memory wins over remembering every
            // attacker IP forever
            cleanup();
            if (bans.size() >= MAX_BANS) {
                return false;
            }
        }
        bans.put(address, new BanEntry(nowMs + durationMs,
                source == null ? "" : source, reason == null ? "" : reason));
        return true;
    }

    /**
     * Check if an IP address is currently banned.
     *
     * @param address the IP to check
     * @return true if banned and not yet expired
     */
    public boolean isBanned(InetAddress address) {
        BanEntry entry = bans.get(address);
        while (entry != null) {
            long nowMs = ticker.read() / 1_000_000;
            if (nowMs < entry.unbanTimeMs) {
                return true;
            }

            // expired - remove only if this exact entry is still current
            if (bans.remove(address, entry)) {
                return false;
            }

            // a concurrent ban replaced the expired entry (for example with a
            // renewal); re-check the current entry instead of reporting the
            // stale expired state
            entry = bans.get(address);
        }
        return false;
    }

    /**
     * Remove all expired ban entries.
     */
    public void cleanup() {
        long nowMs = ticker.read() / 1_000_000;
        Iterator<Map.Entry<InetAddress, BanEntry>> it = bans.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<InetAddress, BanEntry> entry = it.next();
            if (nowMs >= entry.getValue().unbanTimeMs) {
                bans.remove(entry.getKey(), entry.getValue());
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
     * Get a list of currently banned IP addresses with their metadata and how
     * long each ban is still going to last.
     *
     * <p>Expired entries are cleaned up lazily during this call.</p>
     *
     * @return a list of maps containing "ip", "remainingMs", "expiresAtMs",
     *         "source" and "reason" keys
     */
    public java.util.List<java.util.Map<String, Object>> getBannedIps() {
        cleanup();

        java.util.List<java.util.Map<String, Object>> result = new java.util.ArrayList<>();
        long nowMs = ticker.read() / 1_000_000;

        for (java.util.Map.Entry<InetAddress, BanEntry> entry : bans.entrySet()) {
            BanEntry ban = entry.getValue();
            long remainingMs = ban.unbanTimeMs - nowMs;
            java.util.Map<String, Object> banInfo = new java.util.HashMap<>();
            banInfo.put("ip", entry.getKey().getHostAddress());
            banInfo.put("remainingMs", remainingMs);
            // Wall-clock estimate for display only; expiry is enforced on the
            // shared monotonic ticker, so a clock adjustment does not extend
            // or shorten an actual ban.
            banInfo.put("expiresAtMs", System.currentTimeMillis() + remainingMs);
            banInfo.put("source", ban.source);
            banInfo.put("reason", ban.reason);
            result.add(banInfo);
        }

        return result;
    }

    /**
     * A single ban record: when the ban expires (on the shared monotonic
     * ticker) plus who issued it and why.
     */
    private static final class BanEntry {

        private final long unbanTimeMs;
        private final String source;
        private final String reason;

        BanEntry(long unbanTimeMs, String source, String reason) {
            this.unbanTimeMs = unbanTimeMs;
            this.source = source;
            this.reason = reason;
        }
    }
}
