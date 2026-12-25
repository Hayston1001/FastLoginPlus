/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.github.games647.fastlogin.core.shared.PlayerAddressLog;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerifyResponseTaskDiagnosticTest {

    @Test
    void defaultProxyAgnosticModeOmitsIpForwardingAdvice() throws Exception {
        String message = VerifyResponseTask.sessionRejectionDiagnostic(
                "TestUser", publicAddress(), new PlayerAddressLog(false), true);
        assertTrue(message.contains("TestUser"));
        assertTrue(message.contains("address=<hidden>"));
        assertFalse(message.contains("IP forwarding"));
        assertFalse(message.contains("203.0.113.5"));
    }

    @Test
    void ipv4AddressVerificationDescribesMismatchAsAPossibility() throws Exception {
        String local = VerifyResponseTask.sessionRejectionDiagnostic(
                "TestUser", new InetSocketAddress("127.0.0.1", 25565).getAddress(),
                new PlayerAddressLog(false), false);
        assertTrue(local.contains("local client address"));
        assertTrue(local.contains("check IP forwarding"));

        String remote = VerifyResponseTask.sessionRejectionDiagnostic(
                "TestUser", publicAddress(), new PlayerAddressLog(true), false);
        assertTrue(remote.contains("203.0.113.5"));
        assertTrue(remote.contains("An IP mismatch is also possible"));
        assertTrue(remote.contains("check IP forwarding"));
    }

    @Test
    void ipv6NeverSuggestsIpForwardingEvenWhenAddressVerificationIsEnabled() throws Exception {
        InetAddress loopbackV6 = new InetSocketAddress("::1", 25565).getAddress();
        String message = VerifyResponseTask.sessionRejectionDiagnostic(
                "TestUser", loopbackV6, new PlayerAddressLog(false), false);
        assertFalse(message.contains("IP forwarding"));
        assertFalse(message.contains("local client address"));
        assertFalse(message.contains("IP mismatch"));
    }

    private static InetAddress publicAddress() throws Exception {
        return new InetSocketAddress("203.0.113.5", 25565).getAddress();
    }
}
