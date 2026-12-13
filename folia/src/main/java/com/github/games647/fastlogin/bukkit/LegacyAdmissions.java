/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class LegacyAdmissions {
    // Paper changes connection wrappers but retains the socket address object. Weak keys compare
    // by identity, so a new connection reusing the same IP and port cannot match.
    private final Cache<InetSocketAddress, Snapshot> pending = CacheBuilder.newBuilder()
            .weakKeys().maximumSize(16384).expireAfterWrite(3, TimeUnit.MINUTES).build();

    void clear(InetSocketAddress address) {
        if (address != null) {
            pending.invalidate(address);
        }
    }

    void remember(InetSocketAddress address, IdentityClaim claim, UUID attestation) {
        if (address != null) {
            pending.put(address, new Snapshot(claim, attestation));
        }
    }

    Snapshot consume(InetSocketAddress address, String name, UUID uuid) {
        Snapshot snapshot = address == null ? null : pending.asMap().remove(address);
        if (snapshot == null || !snapshot.claim.getPlayerName().equals(name)
                || !snapshot.claim.getForwardedUuid().equals(uuid)
                || !snapshot.claim.isFresh(System.currentTimeMillis())) {
            return null;
        }
        return snapshot;
    }

    static final class Snapshot {
        final IdentityClaim claim;
        final UUID attestation;

        private Snapshot(IdentityClaim claim, UUID attestation) {
            this.claim = claim;
            this.attestation = attestation;
        }
    }
}
