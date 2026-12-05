/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core;

import com.github.games647.fastlogin.core.antibot.IpBanManager;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IpBanManagerTest {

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
}
