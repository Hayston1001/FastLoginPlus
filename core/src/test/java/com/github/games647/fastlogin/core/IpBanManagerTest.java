/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core;

import com.github.games647.fastlogin.core.antibot.IpBanManager;
import com.google.common.base.Ticker;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IpBanManagerTest {

    @Test
    void cleanupKeepsConcurrentRenewals() throws Exception {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress[] addresses = new InetAddress[256];
        for (int i = 0; i < addresses.length; i++) {
            addresses[i] = InetAddress.getByAddress(new byte[] {10, 0, 0, (byte) i});
            assertTrue(manager.ban(addresses[i], 1000));
        }
        ticker.add(Duration.ofSeconds(1));
        CompletableFuture<Void> cleanup = CompletableFuture.runAsync(manager::cleanup);
        for (InetAddress address : addresses) {
            assertTrue(manager.ban(address, 1000));
        }
        cleanup.get(5, TimeUnit.SECONDS);
        for (InetAddress address : addresses) {
            assertTrue(manager.isBanned(address));
        }
    }

    @Test
    void isBannedSeesRenewalAfterExpiredEntryRemovalLosesRace() throws UnknownHostException {
        InetAddress ip = InetAddress.getByName("1.2.3.4");
        FakeTicker clock = new FakeTicker(0);
        AtomicBoolean renewOnNextRead = new AtomicBoolean();
        AtomicReference<IpBanManager> managerRef = new AtomicReference<>();
        Ticker ticker = new Ticker() {
            @Override
            public long read() {
                if (renewOnNextRead.compareAndSet(true, false)) {
                    assertTrue(managerRef.get().ban(ip, 60_000));
                }
                return clock.read();
            }
        };
        IpBanManager manager = new IpBanManager(ticker);
        managerRef.set(manager);

        manager.ban(ip, 1_000);
        clock.add(Duration.ofSeconds(1));
        renewOnNextRead.set(true);

        // isBanned loads the expired entry, then the ticker callback renews it
        // before the conditional removal runs, so that removal must fail.
        assertTrue(manager.isBanned(ip),
                "a renewed ban must stay visible after an expired removal loses the race");
        assertTrue(manager.isBanned(ip));
        org.junit.jupiter.api.Assertions.assertEquals(1, manager.banCount());
    }

    @Test
    void bannedIpShouldBeDetected() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);
        assertTrue(manager.isBanned(ip));
    }

    @Test
    void unbannedIpShouldPass() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        assertFalse(manager.isBanned(ip));
    }

    @Test
    void banShouldExpire() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000); // 60 seconds ban
        assertTrue(manager.isBanned(ip));

        // advance past ban duration
        ticker.add(Duration.ofSeconds(61));
        assertFalse(manager.isBanned(ip));
    }

    @Test
    void banShouldNotExpireEarly() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);

        // advance but not past ban duration
        ticker.add(Duration.ofSeconds(59));
        assertTrue(manager.isBanned(ip));
    }

    @Test
    void differentIpsAreIndependent() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip1 = InetAddress.getByName("1.2.3.4");
        InetAddress ip2 = InetAddress.getByName("5.6.7.8");

        manager.ban(ip1, 60_000);

        assertTrue(manager.isBanned(ip1));
        assertFalse(manager.isBanned(ip2));
    }

    @Test
    void cleanupShouldRemoveExpiredBans() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);
        assertTrue(manager.banCount() == 1);

        ticker.add(Duration.ofSeconds(61));
        manager.cleanup();
        assertTrue(manager.banCount() == 0);
    }

    @Test
    void reBanShouldExtendDuration() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000); // ban until t=60s
        ticker.add(Duration.ofSeconds(30));
        manager.ban(ip, 60_000); // re-ban at t=30s, now expires at t=90s

        // at t=60s: original ban would have expired, but re-ban extends to t=90s
        ticker.add(Duration.ofSeconds(30)); // t=60s
        assertTrue(manager.isBanned(ip), "Should still be banned due to re-ban");

        // at t=91s: re-ban expires
        ticker.add(Duration.ofSeconds(31));
        assertFalse(manager.isBanned(ip), "Should be unbanned after extended duration");
    }

    @Test
    void unbanRemovesTheEntryAndReportsIt() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);
        assertTrue(manager.unban(ip), "a banned IP must be reported as removed");
        assertFalse(manager.isBanned(ip));
        assertFalse(manager.unban(ip), "unbanning an unknown IP must report false");
    }

    @Test
    void bannedIpListCarriesAddressAndRemainingTime() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);
        ticker.add(Duration.ofSeconds(10));

        java.util.List<java.util.Map<String, Object>> bans = manager.getBannedIps();
        org.junit.jupiter.api.Assertions.assertEquals(1, bans.size());
        org.junit.jupiter.api.Assertions.assertEquals("1.2.3.4", bans.get(0).get("ip"));
        org.junit.jupiter.api.Assertions.assertEquals(50_000L, bans.get(0).get("remainingMs"));
    }

    @Test
    void banTableIsCapped() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);

        for (int i = 0; i <= IpBanManager.MAX_BANS + 10; i++) {
            manager.ban(InetAddress.getByName("10." + (i / 256) + "." + (i % 256) + ".1"), 60_000);
        }

        assertTrue(manager.banCount() <= IpBanManager.MAX_BANS,
                "the ban table must not grow beyond its capacity");
    }

    @Test
    void banRecordsSourceAndReason() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        assertTrue(manager.ban(ip, 60_000, IpBanManager.SOURCE_PANEL, "griefing"));

        java.util.Map<String, Object> ban = manager.getBannedIps().get(0);
        org.junit.jupiter.api.Assertions.assertEquals(IpBanManager.SOURCE_PANEL, ban.get("source"));
        org.junit.jupiter.api.Assertions.assertEquals("griefing", ban.get("reason"));
    }

    @Test
    void rateLimitBanRecordsAutoSource() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);

        java.util.Map<String, Object> ban = manager.getBannedIps().get(0);
        org.junit.jupiter.api.Assertions.assertEquals(IpBanManager.SOURCE_AUTO, ban.get("source"));
        org.junit.jupiter.api.Assertions.assertEquals(IpBanManager.AUTO_BAN_REASON, ban.get("reason"));
    }

    @Test
    void reBanReplacesSourceReasonAndExpiry() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);
        ticker.add(Duration.ofSeconds(30));
        assertTrue(manager.ban(ip, 120_000, IpBanManager.SOURCE_PANEL, "operator note"));

        java.util.Map<String, Object> ban = manager.getBannedIps().get(0);
        org.junit.jupiter.api.Assertions.assertEquals(IpBanManager.SOURCE_PANEL, ban.get("source"));
        org.junit.jupiter.api.Assertions.assertEquals("operator note", ban.get("reason"));
        org.junit.jupiter.api.Assertions.assertEquals(120_000L, ban.get("remainingMs"),
                "the re-ban duration must win");
    }

    @Test
    void banReportsWhetherItWasRecorded() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);

        for (int i = 0; i < IpBanManager.MAX_BANS; i++) {
            assertTrue(manager.ban(InetAddress.getByName("10." + (i / 256) + "." + (i % 256) + ".1"), 60_000));
        }

        assertFalse(manager.ban(InetAddress.getByName("192.0.2.1"), 60_000),
                "a new ban on a full table must be reported as dropped");
        assertTrue(manager.ban(InetAddress.getByName("10.0.0.1"), 60_000),
                "re-banning an existing entry must still work on a full table");
    }

    @Test
    void bannedIpListCarriesWallClockExpiryEstimate() throws UnknownHostException {
        FakeTicker ticker = new FakeTicker(0);
        IpBanManager manager = new IpBanManager(ticker);
        InetAddress ip = InetAddress.getByName("1.2.3.4");

        manager.ban(ip, 60_000);
        long before = System.currentTimeMillis();
        java.util.Map<String, Object> ban = manager.getBannedIps().get(0);
        long after = System.currentTimeMillis();

        Object expiresAt = ban.get("expiresAtMs");
        org.junit.jupiter.api.Assertions.assertNotNull(expiresAt);
        long expiry = ((Number) expiresAt).longValue();
        assertTrue(expiry >= before + 60_000 && expiry <= after + 60_000,
                "expiresAtMs must be now plus the remaining ban time");
    }
}
