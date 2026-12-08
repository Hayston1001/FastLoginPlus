/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;

/**
 * Generates a new panel token and persists it durably.
 *
 * <p>Platform code wires the core implementation, which rewrites only the
 * {@code web.token} line of config.yml through an atomic file swap. A failed
 * write must throw so the panel keeps the old token valid.</p>
 */
@FunctionalInterface
public interface TokenRotator {

    /**
     * Generate and persist a new panel token.
     *
     * @return the new token
     * @throws IOException when the new token cannot be persisted
     */
    String rotate() throws IOException;
}
