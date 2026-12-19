/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.compat;

import com.github.games647.fastlogin.bukkit.BungeeManager;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.PendingRelayStore;
import com.google.common.util.concurrent.Striped;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthMePremiumMutationTest {

    private final FastLoginBukkit plugin = mock(FastLoginBukkit.class);
    private final PendingRelayStore relays = mock(PendingRelayStore.class);
    private final AuthMeVersionDetector version = mock(AuthMeVersionDetector.class);
    private final AuthMePremiumIntegrator accounts = new AuthMePremiumIntegrator(plugin, version);
    private final Source source = new Source();

    @BeforeEach
    void setup() throws Exception {
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        when(plugin.getCore()).thenReturn(mock(FastLoginCore.class));
        when(plugin.getBungeeManager()).thenReturn(mock(BungeeManager.class));
        when(plugin.getPendingRelayStore()).thenReturn(relays);
        when(version.isAuthMePresent()).thenReturn(true);
        when(version.isAuthMe6()).thenReturn(true);
        field("dataSource").set(accounts, source);
        field("bungeeSender").set(accounts, new Sender());
        Striped<?> locks = (Striped<?>) field("placeholderLocks").get(accounts);
        source.monitor = locks.get("testuser");
    }

    private static Field field(String name) throws Exception {
        Field field = AuthMePremiumIntegrator.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Test
    void existingRowReportsSuccessAndRejectedUpdatesRestoreTheCachedOwner() {
        UUID owner = UUID.randomUUID();
        source.row = new Row();
        assertTrue(accounts.markPlayerAsPremium("TestUser", owner));
        source.accept = false;
        assertFalse(accounts.markPlayerAsPremium("TestUser", UUID.randomUUID()));
        assertEquals(owner, source.row.getPremiumUuid());
        assertEquals(2, source.lockedReads);
    }

    @Test
    void stampResultDistinguishesUpdatedFromFailure() {
        UUID owner = UUID.randomUUID();
        source.row = new Row();
        assertEquals(AuthMePremiumIntegrator.StampResult.UPDATED,
                accounts.stampPremium("TestUser", owner));
        source.accept = false;
        assertEquals(AuthMePremiumIntegrator.StampResult.FAILED,
                accounts.stampPremium("TestUser", UUID.randomUUID()));
        assertEquals(owner, source.row.getPremiumUuid());
    }

    @Test
    void rechecksCrackedOverrideUnderTheSameLockBeforeWriting() {
        accounts.setCrackedOverrideCheck(name -> {
            assertTrue(Thread.holdsLock(source.monitor));
            return name.equals("testuser");
        });
        assertFalse(accounts.markPlayerAsPremium("TestUser", UUID.randomUUID()));
        assertEquals(0, source.reads);
    }

    @Test
    void cleanupAndReleaseShareTheCaseInsensitiveMonitor() {
        accounts.ensureNotPremium("TestUser", true);
        accounts.clearPlayerPremium("TESTUSER");
        assertEquals(AuthMePremiumIntegrator.ReleaseOutcome.ALREADY_ABSENT,
                accounts.releaseUnusablePlaceholder("testuser", UUID.randomUUID()));
        assertEquals(3, source.lockedReads);
    }

    @Test
    void standaloneRetiresStaleNoticeWithoutQueueingAnotherAttempt() {
        assertFalse(accounts.notifyProxyPremiumUnset("TestUser"));
        verify(relays).removePremiumNotice("TestUser");
        verify(relays, never()).queuePremiumNotice(anyString(), anyBoolean());
        verify(plugin, never()).schedulePremiumRelay(anyString());
    }

    @Test
    void standaloneSetNoticeAlsoRetiresWithoutQueueing() {
        assertFalse(accounts.notifyProxyPremiumSet("TestUser"));
        verify(relays).removePremiumNotice("TestUser");
        verify(relays, never()).queuePremiumNotice(anyString(), anyBoolean());
        verify(plugin, never()).schedulePremiumRelay(anyString());
    }

    public static final class Sender {
        public boolean isEnabled() {
            return true;
        }
    }

    public static final class Source {
        private Row row;
        private Object monitor;
        private boolean accept = true;
        private int reads;
        private int lockedReads;

        public Row getAuth(String name) {
            reads++;
            if (Thread.holdsLock(monitor)) {
                lockedReads++;
            }
            return row;
        }

        public boolean updatePremiumUuid(Row updated) {
            return accept;
        }
    }

    public static final class Row {
        private UUID uuid;

        public UUID getPremiumUuid() {
            return uuid;
        }

        public void setPremiumUuid(UUID uuid) {
            this.uuid = uuid;
        }
    }
}
