/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;

import io.javalin.http.Context;

/**
 * Handler for the online players API endpoint.
 */
public class OnlineApiHandler {

    private final SQLStorage storage;
    private final Supplier<List<String>> onlinePlayersSupplier;

    public OnlineApiHandler(SQLStorage storage, Supplier<List<String>> onlinePlayersSupplier) {
        this.storage = storage;
        this.onlinePlayersSupplier = onlinePlayersSupplier;
    }

    /**
     * Handle GET /api/online request.
     *
     * @param ctx the Javalin context
     */
    public void handle(Context ctx) {
        // Same null-storage protection as PlayerApiHandler
        if (storage == null) {
            ctx.status(503).json(java.util.Collections.singletonMap("error",
                    "No storage backend configured"));
            return;
        }

        if (onlinePlayersSupplier == null) {
            ctx.json(Collections.emptyList());
            return;
        }

        List<String> onlineNames = onlinePlayersSupplier.get();
        List<OnlinePlayerInfo> result = new ArrayList<>();

        for (String name : onlineNames) {
            StoredProfile profile = storage.loadProfile(name);
            if (profile != null) {
                result.add(new OnlinePlayerInfo(profile));
            }
        }

        ctx.json(result);
    }
}
