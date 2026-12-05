/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

/**
 * Decides whether the web panel may start on the current process.
 *
 * <p>The panel must run on the side that owns the authoritative player list:
 * the proxy in a proxy setup, or the standalone server itself. A backend
 * behind a proxy therefore skips the panel even when it has a local storage
 * backend, and any process without storage cannot serve player endpoints.</p>
 */
public final class WebPanelPlacement {

    /**
     * Panel placement decision.
     */
    public enum Decision {
        START,
        SKIP_PROXY_BACKEND,
        SKIP_NO_STORAGE
    }

    private WebPanelPlacement() {
        // utility class
    }

    /**
     * Decide whether the panel may start.
     *
     * @param backendBehindProxy true when this process is a backend server in
     *                           a proxy setup
     * @param hasStorage         true when a player list storage is available
     * @return the decision; only {@link Decision#START} allows the panel
     */
    public static Decision decide(boolean backendBehindProxy, boolean hasStorage) {
        if (backendBehindProxy) {
            return Decision.SKIP_PROXY_BACKEND;
        }
        if (!hasStorage) {
            return Decision.SKIP_NO_STORAGE;
        }
        return Decision.START;
    }
}
