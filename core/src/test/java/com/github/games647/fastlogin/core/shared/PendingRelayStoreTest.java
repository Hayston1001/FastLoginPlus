/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class PendingRelayStoreTest {

    @TempDir
    Path tempDir;

    private Logger logger() {
        return mock(Logger.class);
    }

    @Test
    void pausedToggleResumesOnceAndFailedSendCannotRestoreSupersededValue() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        assertTrue(store.queueToggle("Steve", true));
        store.pauseToggle("Steve");
        assertTrue(store.queueToggle("Steve", true));
        assertFalse(store.queueToggle("Steve", true));
        assertThrows(IllegalStateException.class, () -> store.relayToggle("Steve", value -> {
            assertTrue(value);
            assertFalse(store.queueToggle("Steve", false));
            throw new IllegalStateException("carrier gone");
        }));
        PendingRelayStore restarted = new PendingRelayStore(tempDir, logger());
        assertTrue(restarted.load());
        assertFalse(restarted.getToggle("Steve"));
    }

    @Test
    void successfulSendAcknowledgesOnlyItsOwnEntry() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Steve", true);
        assertTrue(store.relayToggle("Steve", value -> {
            assertNull(store.relayToggle("Steve", ignored -> { throw new AssertionError(); }));
            store.queueToggle("Steve", false);
            store.queueToggle("Steve", true);
        }));
        assertTrue(store.getToggle("Steve"));
        assertTrue(store.relayToggle("Steve", value -> assertTrue(value)));
        assertFalse(store.hasPending());
    }

    @Test
    void pausedDeletesAndPremiumNoticesResumeOnce() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        assertTrue(store.queueDelete("Notch"));
        store.pauseDelete("Notch");
        assertTrue(store.queueDelete("Notch"));
        assertFalse(store.queueDelete("Notch"));
        assertTrue(store.queuePremiumNotice("Steve", true));
        store.pausePremiumNotice("Steve");
        assertTrue(store.queuePremiumNotice("Steve", true));
        assertFalse(store.queuePremiumNotice("Steve", true));
    }

    @Test
    void invalidEntriesAreQuarantinedBeforeReplacingMemory() throws Exception {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Alex", false);
        for (String json : new String[]{"{\"toggles\":{\"Steve\":null}}", "{\"deletes\":[null]}",
                "{\"premiumNotices\":{\"Steve\":\"oops\"}}", "{\"toggleTimes\":{\"Steve\":null}}", "null"}) {
            Files.write(tempDir.resolve("pending-relay.json"), json.getBytes("UTF-8"));
            assertFalse(store.load());
            assertTrue(Files.exists(tempDir.resolve("pending-relay.json.corrupt")));
            assertFalse(Files.exists(tempDir.resolve("pending-relay.json")));
            assertNull(store.getToggle("Alex"));
        }
    }

    @Test
    void toggleQueuePersistsAcrossRestart() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        assertFalse(store.hasPending());

        store.queueToggle("Steve", true);
        store.queueToggle("Alex", false);
        assertTrue(Files.exists(tempDir.resolve("pending-relay.json")));

        // simulate a backend restart: new store instance, same folder
        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());
        assertEquals(Boolean.TRUE, restored.getToggle("Steve"));
        assertEquals(Boolean.FALSE, restored.getToggle("Alex"));
        assertTrue(restored.hasPending());
    }

    @Test
    void deleteQueuePersistsAcrossRestart() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueDelete("Notch");
        store.queueDelete("Herobrine");

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());
        assertTrue(restored.containsDelete("Notch"));
        assertTrue(restored.containsDelete("Herobrine"));
        assertFalse(restored.containsDelete("Dinnerbone"));
    }

    @Test
    void clearToggleRemovesAndPersists() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Steve", true);

        assertTrue(store.clearToggle("Steve"));
        assertFalse(store.hasPending());

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertFalse(restored.load());
        assertNull(restored.getToggle("Steve"));
    }

    @Test
    void clearMissingEntryReturnsFalseAndKeepsFile() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Steve", true);

        assertFalse(store.clearToggle("SomeoneElse"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());
        assertEquals(Boolean.TRUE, restored.getToggle("Steve"));
    }

    @Test
    void clearDeleteReturnsFalseForMissingEntry() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueDelete("Notch");

        assertFalse(store.clearDelete("Herobrine"));
        assertTrue(store.clearDelete("Notch"));
        assertFalse(store.hasPending());
    }

    @Test
    void corruptFileMovedAsideAndLoadsEmpty() throws Exception {
        Files.write(tempDir.resolve("pending-relay.json"), "{not valid json".getBytes("UTF-8"));

        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        assertFalse(store.load());
        assertFalse(store.hasPending());
        assertTrue(Files.exists(tempDir.resolve("pending-relay.json.corrupt")));
    }

    @Test
    void clearAllRemovesEverything() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Steve", true);
        store.queueDelete("Notch");

        store.clearAll();
        assertFalse(store.hasPending());

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertFalse(restored.load());
    }

    @Test
    void removeToggleReturnsCurrentValueAndClearsEntry() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Steve", true);
        // a newer command overwrote the value while the retry task was pending
        store.queueToggle("Steve", false);

        assertEquals(Boolean.FALSE, store.removeToggle("Steve"));
        assertFalse(store.hasPending());
        assertNull(store.removeToggle("Steve"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertFalse(restored.load());
    }

    @Test
    void queueToggleReturnsTrueOnlyForNewEntries() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());

        assertTrue(store.queueToggle("Steve", true));
        // same value again — a retry task already exists for the entry
        assertFalse(store.queueToggle("Steve", true));
        // value change — still covered by the existing retry task (it reads
        // the current value at send time), so no new task is needed
        assertFalse(store.queueToggle("Steve", false));

        assertEquals(Boolean.FALSE, store.getToggle("Steve"));
    }

    @Test
    void queueDeleteReturnsTrueOnlyForNewEntries() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());

        assertTrue(store.queueDelete("Notch"));
        assertFalse(store.queueDelete("Notch"));
        assertTrue(store.containsDelete("Notch"));
    }

    @Test
    void premiumNoticeQueuePersistsAcrossRestart() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queuePremiumNotice("Steve", false);
        store.queuePremiumNotice("Alex", true);

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());
        assertEquals(Boolean.FALSE, restored.getPremiumNotice("Steve"));
        assertEquals(Boolean.TRUE, restored.getPremiumNotice("Alex"));
        assertTrue(restored.hasPending());
    }

    @Test
    void queuePremiumNoticeReturnsTrueOnlyForNewEntries() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());

        assertTrue(store.queuePremiumNotice("Steve", false));
        // same state again — a retry task already exists for the entry
        assertFalse(store.queuePremiumNotice("Steve", false));
        // state change — still covered by the existing retry task (it reads the
        // current value at send time), so no new task is needed
        assertFalse(store.queuePremiumNotice("Steve", true));

        assertEquals(Boolean.TRUE, store.getPremiumNotice("Steve"));
    }

    @Test
    void removePremiumNoticeReturnsCurrentValueAndClearsEntry() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queuePremiumNotice("Steve", false);
        // a newer toggle overwrote the state while the retry task was pending
        store.queuePremiumNotice("Steve", true);

        assertEquals(Boolean.TRUE, store.removePremiumNotice("Steve"));
        assertFalse(store.hasPending());
        assertNull(store.removePremiumNotice("Steve"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertFalse(restored.load());
    }

    @Test
    void premiumNoticeAndToggleShareNeitherSlotNorLifetime() {
        // The two messages go to different caches on the proxy via different channels,
        // so clearing one must never drop the other.
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queueToggle("Steve", false);
        store.queuePremiumNotice("Steve", false);

        assertTrue(store.clearPremiumNotice("Steve"));
        assertEquals(Boolean.FALSE, store.getToggle("Steve"));
        assertTrue(store.hasPending());

        assertTrue(store.clearToggle("Steve"));
        assertFalse(store.hasPending());
    }

    @Test
    void clearAllRemovesPremiumNoticesToo() {
        PendingRelayStore store = new PendingRelayStore(tempDir, logger());
        store.queuePremiumNotice("Steve", false);

        store.clearAll();
        assertFalse(store.hasPending());

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertFalse(restored.load());
    }

    @Test
    void loadKeepsTogglesFromAFileWrittenBeforePremiumNoticesExisted() throws Exception {
        // Downgrade/rollback shape: an older build wrote the file without the
        // premiumNotices field. Reading it must not lose the entries it does have.
        Files.write(tempDir.resolve("pending-relay.json"),
            "{\"toggles\":{\"Steve\":true},\"deletes\":[\"Notch\"]}".getBytes("UTF-8"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());
        assertEquals(Boolean.TRUE, restored.getToggle("Steve"));
        assertTrue(restored.containsDelete("Notch"));
        assertTrue(restored.premiumNotices().isEmpty());
    }

    @Test
    void preTimestampFileStartsAgingAtLoad() throws Exception {
        Files.write(tempDir.resolve("pending-relay.json"),
            "{\"toggles\":{\"Steve\":true}}".getBytes("UTF-8"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());

        // the migrated entry counts as freshly queued, not as arbitrarily old
        assertTrue(restored.isRecentPremiumToggle("Steve",
                PendingRelayStore.PENDING_PREMIUM_RELAXATION_MILLIS));
    }

    @Test
    void staleEntriesAreDroppedOnLoad() throws Exception {
        long old = System.currentTimeMillis()
                - PendingRelayStore.MAX_ENTRY_AGE_MILLIS - 60_000L;
        Files.write(tempDir.resolve("pending-relay.json"),
            ("{\"toggles\":{\"Steve\":true},\"toggleTimes\":{\"Steve\":" + old + "},"
                + "\"deletes\":[\"Notch\"],\"deleteTimes\":{\"Notch\":" + old + "}}").getBytes("UTF-8"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertFalse(restored.load());
        assertFalse(restored.containsToggle("Steve"));
        assertFalse(restored.containsDelete("Notch"));
        assertFalse(restored.hasPending());
    }

    @Test
    void onlyRecentPremiumTogglesRelaxTheAdmissionCheck() throws Exception {
        long now = System.currentTimeMillis();
        long stale = now - PendingRelayStore.PENDING_PREMIUM_RELAXATION_MILLIS - 60_000L;
        Files.write(tempDir.resolve("pending-relay.json"),
            ("{\"toggles\":{\"Steve\":true,\"Alex\":false},"
                + "\"toggleTimes\":{\"Steve\":" + stale + ",\"Alex\":" + now + "}}").getBytes("UTF-8"));

        PendingRelayStore restored = new PendingRelayStore(tempDir, logger());
        assertTrue(restored.load());

        // still queued for relay, but too old to reopen the UUID-mismatch exception
        assertEquals(Boolean.TRUE, restored.getToggle("Steve"));
        assertFalse(restored.isRecentPremiumToggle("Steve",
                PendingRelayStore.PENDING_PREMIUM_RELAXATION_MILLIS));
        // a cracked toggle never relaxes it, however recent
        assertFalse(restored.isRecentPremiumToggle("Alex",
                PendingRelayStore.PENDING_PREMIUM_RELAXATION_MILLIS));
    }
}
