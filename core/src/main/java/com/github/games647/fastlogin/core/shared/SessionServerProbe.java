/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.craftapi.resolver.MojangResolver;

import java.util.Optional;

/**
 * Reachability of Mojang's session server (the one that answers
 * {@code hasJoined}), used to tell a client-side verification failure apart
 * from an authentication outage.
 *
 * <p>The probe is a {@code hasJoined} call with a nonsense name and hash: the
 * session server answers "no such record", which proves it is reachable. It
 * deliberately uses the <em>session</em> host and not the name-lookup host —
 * they are different services and one can be down while the other is fine.</p>
 *
 * <p>Results are cached briefly so an authentication outage costs one probe per
 * window instead of one per failed login; the shared Mojang budget (600 name
 * lookups per 10 minutes) is therefore not a concern.</p>
 */
public final class SessionServerProbe {

    private static final String PROBE_USERNAME = "FastLoginPlus";
    private static final String PROBE_HASH = "flp-reachability-probe";

    private final MojangResolver resolver;
    private final long cacheMillis;

    private long cachedAt;
    private boolean reachable;
    private boolean probing;

    /**
     * @param resolver the resolver whose session check reaches the session server
     * @param cacheMillis how long one answer is reused for
     */
    public SessionServerProbe(MojangResolver resolver, long cacheMillis) {
        this.resolver = resolver;
        this.cacheMillis = cacheMillis;
    }

    /**
     * Whether the session server answers right now. A cached answer younger than
     * the cache window is reused; a first call (or an expired one) probes.
     *
     * @return true only for a confirmed answer; another caller may still be probing
     */
    public boolean isReachable() {
        return tryReachable().orElse(false);
    }

    /** @return the answer, or empty to defer settlement while another caller probes */
    Optional<Boolean> tryReachable() {
        synchronized (this) {
            if (probing) {
                return Optional.empty();
            }
            if (cachedAt != 0 && System.currentTimeMillis() - cachedAt < cacheMillis) {
                return Optional.of(reachable);
            }
            probing = true;
        }

        boolean answered = false;
        try {
            resolver.hasJoined(PROBE_USERNAME, PROBE_HASH, null);
            answered = true;
        } catch (Exception unreachable) {
            // any failure — network, parser, unexpected runtime error — means
            // the session server did not answer us: treat it as unreachable.
            // A bug here must degrade the verdict to "no answer", never throw
            // into the settlement sweep and stall it silently.
            answered = false;
        } finally {
            synchronized (this) {
                reachable = answered;
                cachedAt = System.currentTimeMillis();
                probing = false;
            }
        }
        return Optional.of(answered);
    }
}
