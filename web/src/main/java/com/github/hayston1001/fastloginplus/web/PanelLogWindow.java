/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Shared by all requests on one panel. Never retain exchanges, credentials or exceptions. */
final class PanelLogWindow {
    private static final long WINDOW = TimeUnit.SECONDS.toNanos(30);
    private static final int MAX_GROUPS = 128;
    private static final int MAX_SOURCES = 8;

    private final LongSupplier clock;
    private final Consumer<String> warning;
    private final Map<Object, Group> groups = new HashMap<>();
    private final Map<String, Long> sources = new LinkedHashMap<>();
    private long authStart;
    private long unauthorized;
    private long overflowStart;
    private long overflow;
    private boolean stopped;

    PanelLogWindow(LongSupplier clock, Consumer<String> warning) {
        this.clock = clock;
        this.warning = warning;
    }

    synchronized void start() {
        stopped = false;
    }

    synchronized void unauthorized(String source) {
        long now = clock.getAsLong();
        if (unauthorized == 0) {
            authStart = now;
        }
        unauthorized++;
        if (sources.size() < MAX_SOURCES || sources.containsKey(source)) {
            sources.merge(source, 1L, Long::sum);
        }
    }

    synchronized boolean first(Object key, String line, Consumer<String> sink) {
        // Late platform callbacks can outlive the panel's summary timer.
        if (stopped) {
            return true;
        }
        long now = clock.getAsLong();
        Group group = groups.get(key);
        if (group != null && now - group.start < WINDOW) {
            group.repeats++;
            return false;
        }
        if (group != null) {
            group.summarize();
        } else if (groups.size() >= MAX_GROUPS) {
            if (overflow++ == 0) {
                overflowStart = now;
            }
            return false;
        }
        groups.put(key, new Group(now, line, sink));
        return true;
    }

    synchronized void flush(boolean stopping) {
        stopped |= stopping;
        long now = clock.getAsLong();
        groups.values().removeIf(group -> {
            if (!stopping && now - group.start < WINDOW) {
                return false;
            }
            group.summarize();
            return true;
        });
        if (unauthorized > 0 && (stopping || now - authStart >= WINDOW)) {
            long other = unauthorized - sources.values().stream().mapToLong(Long::longValue).sum();
            warning.accept("[WebUI] Authentication failures: " + unauthorized + ", sources: " + sources
                    + (other > 0 ? ", other attempts: " + other : ""));
            sources.clear();
            unauthorized = 0;
        }
        if (overflow > 0 && (stopping || now - overflowStart >= WINDOW)) {
            warning.accept("[WebUI] Additional failures beyond the log group limit: " + overflow);
            overflow = 0;
        }
    }

    private static final class Group {
        private final long start;
        private final String line;
        private final Consumer<String> sink;
        private long repeats;

        private Group(long start, String line, Consumer<String> sink) {
            this.start = start;
            this.line = line;
            this.sink = sink;
        }

        private void summarize() {
            if (repeats > 0) {
                sink.accept(line + " (repeated " + repeats + " more times)");
            }
        }
    }
}
