/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core;

import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.AntiBotService.Action;
import com.github.games647.fastlogin.core.antibot.IpBanManager;
import com.github.games647.fastlogin.core.antibot.PerIpRateLimiter;
import com.github.games647.fastlogin.core.antibot.TickingRateLimiter;
import com.github.games647.fastlogin.core.antibot.TrustedIpSet;
import com.github.games647.fastlogin.core.shared.PlayerAddressLog;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

class AntiBotServiceTest {

    private static final Logger logger = LoggerFactory.getLogger(AntiBotServiceTest.class);

    private InetSocketAddress addr(String ip) {
        return new InetSocketAddress(ip, 25565);
    }

    @Test
    void rejectionWarningsAreBoundedAcrossAddressesAndReasons() {
        FakeTicker ticker = new FakeTicker(0);
        Logger log = mock(Logger.class);
        IpBanManager bans = new IpBanManager(ticker);
        AntiBotService service = new AntiBotService(log, true, () -> false,
                new TrustedIpSet(Collections.emptySet()), bans,
                new PerIpRateLimiter(ticker, 1, 1000, 1, 1000), 60_000, ticker);
        bans.ban(addr("1.2.3.4").getAddress(), 60_000);
        for (int i = 0; i < 200; i++) {
            assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "bot"));
            assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.5"), "other"));
        }
        assertEquals(1, mockingDetails(log).getInvocations().size());
        ticker.add(Duration.ofSeconds(10));
        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.5"), "next"));
        assertEquals(2, mockingDetails(log).getInvocations().size());
    }

    @Test
    void rejectionLogsRespectAddressSettingWithoutChangingBans() {
        for (boolean enabled : new boolean[]{false, true}) {
            FakeTicker ticker = new FakeTicker(0);
            Logger log = mock(Logger.class);
            IpBanManager bans = new IpBanManager(ticker);
            PlayerAddressLog policy = new PlayerAddressLog(enabled);
            AntiBotService service = new AntiBotService(log, true, () -> true,
                    new TrustedIpSet(Collections.emptySet()), bans,
                    new PerIpRateLimiter(ticker, 1, 1000, 1, 1000), 60_000, ticker, policy);
            InetSocketAddress endpoint = addr("2001:db8::1");
            assertEquals(Action.Continue, service.onIncomingConnection(endpoint, "first"));
            assertEquals(Action.Block, service.onIncomingConnection(endpoint, "next"));
            assertTrue(bans.isBanned(endpoint.getAddress()));
            assertArrayEquals(new Object[]{"Anti-Bot: per-IP limit exceeded, banning {} ({}) for {}ms",
                    "next", enabled ? endpoint.toString() : "<hidden>", 60_000L},
                    mockingDetails(log).getInvocations().iterator().next().getArguments());
            String message = "Request failed: ?ip=192.0.2.1";
            assertEquals(enabled ? message : "IOException", policy.sessionError(new IOException(message)));
        }
    }

    // --- enabled flag ---
    @Test
    void disabledServiceShouldAlwaysContinue() {
        FakeTicker ticker = new FakeTicker(0);
        AntiBotService service = new AntiBotService(
                logger, false, () -> true,
                new TrustedIpSet(Collections.emptySet()),
                new IpBanManager(ticker),
                new PerIpRateLimiter(ticker, 1, 1000, 1, 1000),
                60_000, ticker
        );

        // Even after many connections, disabled service always allows
        for (int i = 0; i < 100; i++) {
            assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "bot" + i));
        }
    }

    @Test
    void enabledServiceShouldEnforceLimits() {
        FakeTicker ticker = new FakeTicker(0);
        AntiBotService service = new AntiBotService(
                logger, true, () -> true,
                new TrustedIpSet(Collections.emptySet()),
                new IpBanManager(ticker),
                new PerIpRateLimiter(ticker, 2, 10_000, 100, 300_000),
                60_000, ticker
        );

        // First 2 should pass (burst limit = 2)
        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "user1"));
        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "user2"));
        // 3rd should be blocked -> banned
        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "user3"));
        // Now banned
        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "user4"));
    }

    @Test
    void longWindowLimitShouldBlockAndBan() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager bans = new IpBanManager(ticker);
        AntiBotService service = new AntiBotService(logger, true, () -> true,
                new TrustedIpSet(Collections.emptySet()), bans,
                new PerIpRateLimiter(ticker, 100, 1_000, 1, 300_000), 60_000, ticker);

        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "user1"));
        ticker.add(Duration.ofSeconds(2));
        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "user2"));
        assertTrue(bans.isBanned(InetAddress.getByName("1.2.3.4")));
    }

    @Test
    void bannedIpShouldBlockWithoutConsumingGlobalQuota() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager bans = new IpBanManager(ticker);
        bans.ban(InetAddress.getByName("1.2.3.4"), 60_000);
        AntiBotService service = new AntiBotService(logger, true, () -> {
            throw new AssertionError("A banned IP must not reach the global limiter");
        }, new TrustedIpSet(Collections.emptySet()), bans,
                new PerIpRateLimiter(ticker, 10, 10_000, 20, 300_000), 60_000, ticker);

        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "banned"));
    }

    // --- check order (global before per-IP) ---
    @Test
    void globalLimitShouldNotConsumePerIpQuota() {
        FakeTicker ticker = new FakeTicker(0);
        // global limit = 1, per-IP burst = 10
        TickingRateLimiter globalLimit = new TickingRateLimiter(ticker, 1, 60_000);
        AntiBotService service = new AntiBotService(
                logger, true, globalLimit,
                new TrustedIpSet(Collections.emptySet()),
                new IpBanManager(ticker),
                new PerIpRateLimiter(ticker, 10, 10_000, 100, 300_000),
                60_000, ticker
        );

        // First request from IP A passes both
        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "user1"));
        // Second request from IP A: global limit hit -> Block
        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "user2"));

        // IP A should NOT be banned (global rejection shouldn't trigger per-IP ban)
        // Advance time to expire global limiter
        ticker.add(Duration.ofSeconds(61));
        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "user3"));
    }

    // --- Trusted IP bypass ---
    @Test
    void trustedIpShouldBypassAllChecks() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        InetAddress trusted = InetAddress.getByName("10.0.0.1");
        IpBanManager bans = new IpBanManager(ticker);
        bans.ban(trusted, 60_000);
        AntiBotService service = new AntiBotService(
                logger, true, () -> false,  // global always rejects
                new TrustedIpSet(Collections.singleton(trusted)),
                bans,
                new PerIpRateLimiter(ticker, 0, 1000, 0, 1000),  // per-IP always rejects
                60_000, ticker
        );

        // Trusted IP should pass even though all limiters would reject
        for (int i = 0; i < 100; i++) {
            assertEquals(Action.Continue,
                    service.onIncomingConnection(new InetSocketAddress(trusted, 25565), "admin"));
        }
    }

    // --- username sanitization ---
    @Test
    void maliciousUsernameShouldNotCrashLogging() {
        FakeTicker ticker = new FakeTicker(0);
        AntiBotService service = new AntiBotService(
                logger, true, () -> true,
                new TrustedIpSet(Collections.emptySet()),
                new IpBanManager(ticker),
                new PerIpRateLimiter(ticker, 1, 1000, 1, 1000),
                60_000, ticker
        );

        // First call passes (burst=1 allows 1), 2nd call hits per-IP limit -> Block + logging
        assertEquals(Action.Continue,
                service.onIncomingConnection(addr("1.2.3.4"), "evil\n\ruser"));
        assertEquals(Action.Block,
                service.onIncomingConnection(addr("1.2.3.4"), "\u001b[31mred\u001b[0m"));
        // IP is now banned — 3rd call should also be blocked
        StringBuilder longName = new StringBuilder(200);
        for (int i = 0; i < 200; i++) {
            longName.append('A');
        }
        assertEquals(Action.Block,
                service.onIncomingConnection(addr("1.2.3.4"), longName.toString()));
    }

    // --- regression: periodic cleanup must use the limiter's uptime clock ---
    @Test
    void perIpEntriesShouldSurvivePeriodicCleanup() {
        FakeTicker ticker = new FakeTicker(0);
        // burst window 1h — the burst state must survive the periodic cleanup
        PerIpRateLimiter perIpLimiter = new PerIpRateLimiter(ticker, 2, 3_600_000, 1_000, 600_000);
        AntiBotService service = new AntiBotService(
                logger, true, () -> true,
                new TrustedIpSet(Collections.emptySet()),
                new IpBanManager(ticker),
                perIpLimiter,
                60_000, ticker
        );

        // connections 1-2 pass; 3 exceeds the burst limit and bans the IP;
        // 4-100 hit the ban check — the 100th call fires the periodic cleanup
        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "u1"));
        assertEquals(Action.Continue, service.onIncomingConnection(addr("1.2.3.4"), "u2"));
        for (int i = 3; i <= 100; i++) {
            assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "u" + i));
        }

        // advance past the ban duration but well within the burst window:
        // the per-IP entry must still be alive (pre-fix the epoch-millis cleanup
        // wiped it, resetting the burst state and letting u101 through)
        ticker.add(Duration.ofMillis(60_001));
        assertEquals(Action.Block, service.onIncomingConnection(addr("1.2.3.4"), "u101"));
    }
}
