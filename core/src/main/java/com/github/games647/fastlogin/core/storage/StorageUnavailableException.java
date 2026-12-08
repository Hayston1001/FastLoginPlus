/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

/**
 * Signals that the storage backend could not be reached (SQL error) while
 * reading aggregate data.
 *
 * <p>Callers must not treat this as "no data" - silently rendering an empty
 * list hides outages from the admin. WebUI handlers map this to a 503
 * response with an error body instead.</p>
 */
public class StorageUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception with a message and cause.
     *
     * @param message the detail message
     * @param cause   the underlying SQL (or other) failure
     */
    public StorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
