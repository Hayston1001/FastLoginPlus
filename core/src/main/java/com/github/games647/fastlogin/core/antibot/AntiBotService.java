/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.antibot;

import com.github.games647.fastlogin.core.shared.PlayerAddressLog;
import com.google.common.base.Ticker;
import org.slf4j.Logger;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class AntiBotService {

    private static final int CLEANUP_INTERVAL = 100;
    private static final long WARNING_INTERVAL_MS = 10_000;
    private final AtomicLong lastWarningMs = new AtomicLong(Long.MIN_VALUE);

    private final Logger logger;
    private final PlayerAddressLog addressLog;

    /** Uptime clock shared with the limiters — must not be mixed with epoch time. */
    private final Ticker ticker;

    private final boolean enabled;
    private final RateLimiter globalLimiter;

    private final TrustedIpSet trustedIpSet;
    private final IpBanManager ipBanManager;
    private final PerIpRateLimiter perIpLimiter;
    private final long banDurationMs;
    // atomic: onIncomingConnection runs on connection/Netty threads — a plain
    // int would lose increments and skew the cleanup cadence
    private final AtomicInteger connectionCount = new AtomicInteger();

    // CHECKSTYLE.OFF: ParameterNumber - enabled flag, shared clock and all layers
    public AntiBotService(Logger logger, boolean enabled, RateLimiter globalLimiter,
                         TrustedIpSet trustedIpSet,
                         IpBanManager ipBanManager, PerIpRateLimiter perIpLimiter,
                         long banDurationMs, Ticker ticker) {
        this(logger, enabled, globalLimiter, trustedIpSet, ipBanManager, perIpLimiter,
                banDurationMs, ticker, new PlayerAddressLog(false));
    }

    public AntiBotService(Logger logger, boolean enabled, RateLimiter globalLimiter,
                         TrustedIpSet trustedIpSet, IpBanManager ipBanManager, PerIpRateLimiter perIpLimiter,
                         long banDurationMs, Ticker ticker, PlayerAddressLog addressLog) {
        this.logger = logger;
        this.addressLog = addressLog;
        this.enabled = enabled;
        this.globalLimiter = globalLimiter;
        this.trustedIpSet = trustedIpSet;
        this.ipBanManager = ipBanManager;
        this.perIpLimiter = perIpLimiter;
        this.banDurationMs = banDurationMs;
        this.ticker = ticker;
    }
    // CHECKSTYLE.ON: ParameterNumber

    /**
     * Check an incoming connection through the multi-layer anti-bot pipeline.
     *
     * <p>Check order:
     * <ol>
     *   <li>Trusted IP → allow immediately</li>
     *   <li>Banned IP → reject</li>
     *   <li>Global rate limit → reject if exceeded</li>
     *   <li>Per-IP rate limit → ban + reject if exceeded</li>
     * </ol>
     *
     * @param clientAddress the client's socket address
     * @param username      the player's username
     * @return the action to take
     */
    public Action onIncomingConnection(InetSocketAddress clientAddress, String username) {
        if (!enabled) {
            return Action.Continue;
        }

        // Periodic cleanup every N connections. Two threads may both observe
        // the threshold — the cleanup itself is idempotent (and the per-IP lazy
        // path is throttled), so a rare double-run is acceptable.
        if (connectionCount.updateAndGet(count -> (count + 1) % CLEANUP_INTERVAL) == 0) {
            // same uptime clock as the limiters' internal Ticker — epoch
            // millis would make every entry look expired and wipe the
            // per-IP state on every cleanup
            long nowMs = ticker.read() / 1_000_000;
            perIpLimiter.cleanup(nowMs);
            ipBanManager.cleanup();
        }

        InetAddress address = clientAddress.getAddress();

        // 1. trusted IP — always allow
        if (trustedIpSet.isTrusted(address)) {
            return Action.Continue;
        }

        // 2. banned IP — reject
        if (ipBanManager.isBanned(address)) {
            logUsername("Anti-Bot: banned IP rejected - {} ({})", username, clientAddress);
            return Action.Block;
        }

        // 3. global rate limit (check before per-IP to avoid wasting per-IP quota)
        if (!globalLimiter.tryAcquire()) {
            logUsername("Anti-Bot: global join limit - {} ({})", username, clientAddress);
            return Action.Block;
        }

        // 4. per-IP rate limit
        if (!perIpLimiter.tryAcquire(address)) {
            ipBanManager.ban(address, banDurationMs);
            logUsername("Anti-Bot: per-IP limit exceeded, banning {} ({}) for {}ms",
                    username, clientAddress, banDurationMs);
            return Action.Block;
        }

        return Action.Continue;
    }

    /**
     * Sanitize a username for safe logging.
     * Strips control characters and limits length to prevent log injection.
     *
     * @param username the raw username
     * @return sanitized username safe for logging
     */
    private static String sanitizeUsername(String username) {
        if (username == null) {
            return "<null>";
        }
        // strip non-printable chars (newlines, ANSI escapes, etc.), limit to 32 chars
        String sanitized = username.replaceAll("[\\p{Cc}\\p{Cf}]", "");
        if (sanitized.length() > 32) {
            sanitized = sanitized.substring(0, 32) + "...";
        }
        return sanitized.isEmpty() ? "<empty>" : sanitized;
    }

    private void logUsername(String format, String username, InetSocketAddress address, Object... extraArgs) {
        // Share a single budget across addresses and rejection reasons.
        long nowMs = ticker.read() / 1_000_000;
        long previous = lastWarningMs.get();
        if (nowMs < previous + WARNING_INTERVAL_MS || !lastWarningMs.compareAndSet(previous, nowMs)) {
            return;
        }
        Object[] args = new Object[extraArgs.length + 2];
        args[0] = sanitizeUsername(username);
        args[1] = addressLog.format(address);
        System.arraycopy(extraArgs, 0, args, 2, extraArgs.length);
        logger.warn(format, args);
    }

    /**
     * Whether the anti-bot protection is enabled by configuration.
     *
     * @return true when the anti-bot layers are active
     */
    public boolean isEnabled() {
        return enabled;
    }

    public IpBanManager getIpBanManager() {
        return ipBanManager;
    }

    /**
     * Get the trusted address set that bypasses all checks, including bans.
     *
     * @return the trusted IP set
     */
    public TrustedIpSet getTrustedIpSet() {
        return trustedIpSet;
    }

    /**
     * Get the per-IP rate limiter.
     *
     * @return the per-IP rate limiter
     */
    public PerIpRateLimiter getPerIpLimiter() {
        return perIpLimiter;
    }

    /**
     * Get the global rate limiter.
     *
     * @return the global rate limiter
     */
    public RateLimiter getGlobalLimiter() {
        return globalLimiter;
    }

    /**
     * Get the ban duration in milliseconds.
     *
     * @return the ban duration
     */
    public long getBanDurationMs() {
        return banDurationMs;
    }

    public enum Action {
        Block,

        Continue
    }
}
