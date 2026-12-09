/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.storage.SQLStorage;

import io.javalin.http.Context;

/**
 * Handler for the server status API endpoint.
 */
public class StatusApiHandler {

    private final String pluginVersion;
    private final SQLStorage storage;
    private final AntiBotService antiBot;
    private final Supplier<List<String>> onlinePlayersSupplier;
    private final String scope;

    /**
     * Creates a status handler for a standalone server (scope {@code server}).
     *
     * @param pluginVersion          the plugin version
     * @param storage                the storage backend
     * @param antiBot                the anti-bot service (may be null)
     * @param onlinePlayersSupplier  the online player name supplier
     */
    public StatusApiHandler(String pluginVersion, SQLStorage storage, AntiBotService antiBot,
                            Supplier<List<String>> onlinePlayersSupplier) {
        this(pluginVersion, storage, antiBot, onlinePlayersSupplier, "server");
    }

    /**
     * Creates a status handler.
     *
     * @param pluginVersion          the plugin version
     * @param storage                the storage backend
     * @param antiBot                the anti-bot service (may be null)
     * @param onlinePlayersSupplier  the online player name supplier
     * @param scope                  where the panel runs: {@code server} or
     *                               {@code proxy}
     */
    public StatusApiHandler(String pluginVersion, SQLStorage storage, AntiBotService antiBot,
                            Supplier<List<String>> onlinePlayersSupplier, String scope) {
        this.pluginVersion = pluginVersion;
        this.storage = storage;
        this.antiBot = antiBot;
        this.onlinePlayersSupplier = onlinePlayersSupplier;
        this.scope = scope;
    }

    /**
     * Handle GET /api/status request.
     *
     * @param ctx the Javalin context
     */
    public void handle(Context ctx) {
        handle(ctx, null);
    }

    void handle(Context ctx, String updateVersion) {
        // Same null-storage protection as PlayerApiHandler
        if (storage == null) {
            ctx.status(503).json(java.util.Collections.singletonMap("error",
                    "No storage backend configured"));
            return;
        }

        Map<String, Object> status = new HashMap<>();
        status.put("version", pluginVersion);
        if (updateVersion != null) {
            status.put("updateVersion", updateVersion);
        }
        status.put("databaseType", storage.getDatabaseType());
        // Real configuration-driven anti-bot state
        status.put("antiBotEnabled", antiBot != null && antiBot.isEnabled());
        // The frontend displays whether the online list covers this server or
        // the whole proxy network.
        status.put("scope", scope == null ? "server" : scope);

        int onlineCount = 0;
        if (onlinePlayersSupplier != null) {
            onlineCount = onlinePlayersSupplier.get().size();
        }
        status.put("onlinePlayers", onlineCount);

        ctx.json(status);
    }
}
