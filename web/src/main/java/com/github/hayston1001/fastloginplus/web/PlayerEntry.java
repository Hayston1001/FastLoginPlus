/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.time.Instant;

import com.github.games647.fastlogin.core.storage.StoredProfile;

/**
 * DTO for a single player entry in the player database API response.
 *
 * <p>Unlike {@link StoredProfile} which relies on Jackson getter auto-discovery,
 * this class explicitly defines every serialized field. This guarantees that
 * {@code displayUuid} (which computes the offline UUID for cracked players)
 * always appears in the JSON output.</p>
 */
public class PlayerEntry {

    // Use public fields — Jackson serializes them directly, no getter discovery needed
    public final String name;
    public final String id;
    public final String displayUuid;
    public final boolean premium;
    public final String floodgate;
    public final String lastIp;
    public final Instant lastLogin;

    /**
     * Creates a player entry from a stored profile.
     *
     * @param p the stored profile
     */
    public PlayerEntry(StoredProfile p) {
        this.name = p.getName();
        this.id = p.getId() != null ? p.getId().toString() : null;
        this.displayUuid = p.getDisplayUuid();
        this.premium = p.isOnlinemodePreferred();
        this.floodgate = p.getFloodgate().name();
        this.lastIp = p.getLastIp();
        this.lastLogin = p.getLastLogin();
    }
}
