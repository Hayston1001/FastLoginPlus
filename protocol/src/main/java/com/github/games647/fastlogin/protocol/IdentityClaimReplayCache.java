/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.protocol;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;

/**
 * Remembers identity-claim nonces for the freshness window so a captured
 * claim cannot be presented twice.
 *
 * <p>The cache is bounded. When it is full after pruning expired entries new
 * nonces are rejected: a full cache must not silently start accepting
 * replays.</p>
 */
public final class IdentityClaimReplayCache {

    /** Enough for a large network's login rate inside one freshness window. */
    public static final int DEFAULT_CAPACITY = 16_384;

    private final int capacity;
    private final long retentionMillis;
    private final Set<UUID> seen = new HashSet<>();
    // Concurrent callers can sample time in a different order from lock acquisition.
    private final PriorityQueue<Entry> oldestFirst = new PriorityQueue<>(Comparator.comparingLong(e -> e.time));

    private static final class Entry {
        private final UUID nonce;
        private final long time;

        Entry(UUID nonce, long time) {
            this.nonce = nonce;
            this.time = time;
        }
    }

    public IdentityClaimReplayCache() {
        this(DEFAULT_CAPACITY, IdentityClaim.MAX_AGE_MILLIS);
    }

    /**
     * @param capacity maximum remembered nonces
     * @param retentionMillis how long one nonce stays remembered
     */
    public IdentityClaimReplayCache(int capacity, long retentionMillis) {
        if (capacity <= 0 || retentionMillis <= 0L) {
            throw new IllegalArgumentException("Cache capacity and retention must be positive");
        }
        this.capacity = capacity;
        this.retentionMillis = retentionMillis;
    }

    /**
     * Records a nonce.
     *
     * @param nonce the claim nonce
     * @param now current time in epoch milliseconds
     * @return true when the nonce is new and the claim may be accepted
     */
    public synchronized boolean register(UUID nonce, long now) {
        Objects.requireNonNull(nonce, "nonce");
        prune(now);
        if (seen.size() >= capacity || !seen.add(nonce)) {
            return false;
        }
        oldestFirst.add(new Entry(nonce, now));
        return true;
    }

    /**
     * @return number of remembered nonces
     */
    public synchronized int size() {
        return seen.size();
    }

    private void prune(long now) {
        while (!oldestFirst.isEmpty() && oldestFirst.peek().time < now - retentionMillis) {
            seen.remove(oldestFirst.remove().nonce);
        }
    }
}
