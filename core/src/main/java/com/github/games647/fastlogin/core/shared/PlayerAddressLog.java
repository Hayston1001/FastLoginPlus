/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

/** Formats player endpoints only at the logging boundary. */
public final class PlayerAddressLog {

    private final boolean enabled;

    public PlayerAddressLog(boolean enabled) {
        this.enabled = enabled;
    }

    public String format(Object address) {
        return enabled ? String.valueOf(address) : "<hidden>";
    }

    // Session server errors may include the request URL with the player's IP.
    public String sessionError(Exception failure) {
        return enabled ? failure.getMessage() : failure.getClass().getSimpleName();
    }
}
