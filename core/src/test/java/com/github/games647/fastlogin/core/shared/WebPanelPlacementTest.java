/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Tests for the web panel placement decision.
 */
class WebPanelPlacementTest {

    @Test
    void standaloneServerWithStorageStarts() {
        assertEquals(WebPanelPlacement.Decision.START,
                WebPanelPlacement.decide(false, true));
    }

    @Test
    void standaloneServerWithoutStorageSkips() {
        assertEquals(WebPanelPlacement.Decision.SKIP_NO_STORAGE,
                WebPanelPlacement.decide(false, false));
    }

    @Test
    void backendBehindProxySkipsEvenWithStorage() {
        assertEquals(WebPanelPlacement.Decision.SKIP_PROXY_BACKEND,
                WebPanelPlacement.decide(true, true),
                "the authoritative list and the relay live on the proxy");
    }

    @Test
    void backendBehindProxySkipsWithoutStorageToo() {
        assertEquals(WebPanelPlacement.Decision.SKIP_PROXY_BACKEND,
                WebPanelPlacement.decide(true, false));
    }
}
