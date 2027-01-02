/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class PanelLogWindowTest {
    private final AtomicLong now = new AtomicLong();
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final PanelLogWindow window = new PanelLogWindow(now::get, lines::add);

    @Test
    void concurrentRefusalsCountOnceAndExpireEvenWithoutNewRequests() {
        AuditLog audit = new AuditLog(lines::add, null, window, "127.0.0.1");
        IntStream.range(0, 1000).parallel().forEach(i -> audit.unbanRefused("192.0.2.1", "not-found"));
        now.set(TimeUnit.SECONDS.toNanos(29));
        window.flush(false);
        assertEquals(1, lines.size());
        now.set(TimeUnit.SECONDS.toNanos(30));
        window.flush(false);
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).contains("999 more times"));
        audit.unbanRefused("192.0.2.1", "not-found");
        window.flush(true);
        assertEquals(3, lines.size());
    }

    @Test
    void groupingUsesStructuredFactsEvenWhenTemplatesAreIdentical() {
        AuditLog a = new AuditLog(lines::add, key -> "same", window, "127.0.0.1");
        AuditLog b = new AuditLog(lines::add, key -> "same", window, "127.0.0.2");
        a.banRefused("192.0.2.1", "trusted");
        a.banRefused("192.0.2.1", "trusted");
        a.banRefused("192.0.2.2", "trusted");
        a.banRefused("192.0.2.1", "ban-list-full");
        b.banRefused("192.0.2.1", "trusted");
        a.unbanApplied("192.0.2.1");
        a.unbanApplied("192.0.2.1");
        assertEquals(6, lines.size());
        window.flush(true);
        window.flush(true);
        assertEquals(7, lines.size());
    }

    @Test
    void credentialsAreCountedPerWindowAndRestartResumesGrouping() {
        window.unauthorized("127.0.0.1");
        window.unauthorized("127.0.0.1");
        now.set(TimeUnit.SECONDS.toNanos(30));
        window.flush(false);
        assertEquals(List.of("[WebUI] Authentication failures: 2, sources: {127.0.0.1=2}"), lines);
        window.flush(true);
        assertTrue(window.first("late", "late", lines::add));
        window.start();
        assertTrue(window.first("late", "late", lines::add));
        assertFalse(window.first("late", "late", lines::add));
    }

    @Test
    void manySourcesAndDistinctFailuresHaveBoundedOutput() {
        for (int i = 0; i < 1000; i++) {
            window.unauthorized("source-" + i);
            window.first(i, "failure", lines::add);
        }
        assertTrue(lines.isEmpty());
        window.flush(true);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).contains("Authentication failures: 1000"));
        assertTrue(lines.get(0).contains("other attempts: 992"));
        assertFalse(lines.get(0).contains("source-8"));
        assertTrue(lines.get(1).contains("872"));
    }
}
