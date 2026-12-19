/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Serializes panel player operations per normalized player name and tracks
 * in-flight premium toggles.
 *
 * <p>The panel performs premium toggles through the platform listener, which
 * runs the actual database update asynchronously. A delete must not remove a
 * row while such a toggle is still pending, or a platform implementation that
 * loads its profile with placeholder semantics could recreate the deleted row.
 * The toggle lease stays active until the listener future completes; both the
 * existence check and the delete run under the same per-name lock.</p>
 */
final class PlayerOperationCoordinator {

    private final Object registryLock = new Object();
    private final Map<String, Slot> slots = new HashMap<>();

    /**
     * Run an action while holding the per-name lock.
     *
     * @param name   the player name
     * @param action the action to run
     * @param <T>    the result type
     * @return the action result
     */
    <T> T withNameLock(String name, Supplier<T> action) {
        String key = normalize(name);
        Slot slot;
        synchronized (registryLock) {
            slot = slots.computeIfAbsent(key, ignored -> new Slot());
            slot.holders++;
        }
        slot.lock.lock();
        try {
            return action.get();
        } finally {
            slot.lock.unlock();
            synchronized (registryLock) {
                slot.holders--;
                removeIfUnused(key, slot);
            }
        }
    }

    /**
     * Mark a toggle as in flight for the given player. Callers must hold the
     * per-name lock so the marker is visible before a concurrent delete checks
     * {@link #isToggleActive(String)}.
     *
     * @param name the player name
     * @return the lease that clears the marker exactly once
     */
    ToggleLease beginToggle(String name) {
        String key = normalize(name);
        synchronized (registryLock) {
            Slot slot = slots.computeIfAbsent(key, ignored -> new Slot());
            slot.activeToggles++;
            return new ToggleLease(this, key, slot);
        }
    }

    /**
     * Check whether at least one toggle for the name is still pending.
     *
     * @param name the player name
     * @return true while a toggle lease is active
     */
    boolean isToggleActive(String name) {
        synchronized (registryLock) {
            Slot slot = slots.get(normalize(name));
            return slot != null && slot.activeToggles > 0;
        }
    }

    /**
     * Drop all remembered operation state (panel shutdown).
     */
    void clear() {
        synchronized (registryLock) {
            for (Slot slot : slots.values()) {
                slot.activeToggles = 0;
            }
            slots.entrySet().removeIf(entry -> entry.getValue().holders == 0);
        }
    }

    private void endToggle(String key, Slot slot) {
        synchronized (registryLock) {
            if (slot.activeToggles > 0) {
                slot.activeToggles--;
            }
            removeIfUnused(key, slot);
        }
    }

    private void removeIfUnused(String key, Slot slot) {
        if (slot.holders == 0 && slot.activeToggles == 0) {
            slots.remove(key, slot);
        }
    }

    private static String normalize(String name) {
        return name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Lease representing one pending premium toggle. Ending the lease is
     * idempotent so callers may release it from multiple completion paths.
     */
    static final class ToggleLease {

        private final PlayerOperationCoordinator coordinator;
        private final String key;
        private final Slot slot;
        private final AtomicBoolean ended = new AtomicBoolean();

        private ToggleLease(PlayerOperationCoordinator coordinator, String key, Slot slot) {
            this.coordinator = coordinator;
            this.key = key;
            this.slot = slot;
        }

        /**
         * Release the lease once.
         */
        void end() {
            if (ended.compareAndSet(false, true)) {
                coordinator.endToggle(key, slot);
            }
        }
    }

    private static final class Slot {
        private final ReentrantLock lock = new ReentrantLock();
        private int holders;
        private int activeToggles;
    }
}
