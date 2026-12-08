/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.time.Instant;

import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.storage.StoredProfile;

/**
 * DTO representing an online player with their login type information.
 */
public class OnlinePlayerInfo {

    private final String name;
    private final String uuid;
    private final String type;
    private final String lastIp;
    private final Instant lastLogin;

    public OnlinePlayerInfo(StoredProfile profile) {
        this.name = profile.getName();
        this.uuid = profile.getDisplayUuid();
        this.type = determineLoginType(profile);
        this.lastIp = profile.getLastIp();
        this.lastLogin = profile.getLastLogin();
    }

    private String determineLoginType(StoredProfile profile) {
        FloodgateState floodgate = profile.getFloodgate();

        if (floodgate == FloodgateState.TRUE || floodgate == FloodgateState.LINKED) {
            return "bedrock";
        }

        if (floodgate == FloodgateState.NOT_MIGRATED) {
            return "unknown";
        }

        // floodgate == FALSE
        if (profile.isOnlinemodePreferred()) {
            return "premium";
        } else {
            return "cracked";
        }
    }

    public String getName() {
        return name;
    }

    public String getUuid() {
        return uuid;
    }

    public String getType() {
        return type;
    }

    public String getLastIp() {
        return lastIp;
    }

    public Instant getLastLogin() {
        return lastLogin;
    }
}
