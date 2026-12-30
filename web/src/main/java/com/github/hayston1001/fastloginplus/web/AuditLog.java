/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Audit trail for panel moderation actions.
 *
 * <p>Every ban/unban request that passes input validation produces exactly
 * one entry, recording the outcome (applied or refused). Entries are written
 * through the configured sink (the plugin log by default) and formatted from
 * the server message files when a message source is wired, falling back to
 * built-in English text.</p>
 */
final class AuditLog {

    static final String BAN = "web-audit-ban";
    static final String BAN_REFUSED = "web-audit-ban-refused";
    static final String UNBAN = "web-audit-unban";
    static final String UNBAN_REFUSED = "web-audit-unban-refused";
    static final String TOKEN_ROTATE = "web-audit-token-rotate";
    static final String TOKEN_ROTATE_FAILED = "web-audit-token-rotate-failed";
    static final String PLAYER_DELETE = "web-audit-player-delete";
    static final String PLAYER_DELETE_REFUSED = "web-audit-player-delete-refused";

    // Built-in English defaults, mirroring messages_en.yml so embedders
    // without the message files still get readable audit lines.
    private static final Map<String, String> FALLBACK;

    static {
        Map<String, String> defaults = new HashMap<>();
        defaults.put(BAN, "[WebUI] Banned IP %ip% for %duration%s (reason: %reason%)");
        defaults.put(BAN_REFUSED, "[WebUI] Ban of IP %ip% refused: %reason%");
        defaults.put(UNBAN, "[WebUI] Unbanned IP %ip%");
        defaults.put(UNBAN_REFUSED, "[WebUI] Unban of IP %ip% refused: %reason%");
        defaults.put(TOKEN_ROTATE, "[WebUI] Panel token rotated");
        defaults.put(TOKEN_ROTATE_FAILED, "[WebUI] Panel token rotation failed: %reason%");
        defaults.put(PLAYER_DELETE, "[WebUI] Deleted the FastLoginPlus record for %name%");
        defaults.put(PLAYER_DELETE_REFUSED, "[WebUI] Refused to delete the FastLoginPlus record for %name%: %reason%");
        FALLBACK = Collections.unmodifiableMap(defaults);
    }

    private final Consumer<String> sink;
    private final Function<String, String> messages;

    /**
     * Create an audit log.
     *
     * @param sink     receives each formatted entry
     * @param messages message source keyed like the message files, or null to
     *                 use the built-in English defaults
     */
    AuditLog(Consumer<String> sink, Function<String, String> messages) {
        this.sink = sink;
        this.messages = messages;
    }

    void banApplied(String ip, long durationMs, String reason) {
        record(BAN, "%ip%", ip,
                "%duration%", String.valueOf(durationMs / 1000),
                "%reason%", reason.isEmpty() ? "-" : reason);
    }

    void banRefused(String ip, String code) {
        record(BAN_REFUSED, "%ip%", ip, "%reason%", code);
    }

    void unbanApplied(String ip) {
        record(UNBAN, "%ip%", ip);
    }

    void unbanRefused(String ip, String code) {
        record(UNBAN_REFUSED, "%ip%", ip, "%reason%", code);
    }

    /**
     * Record a successful panel token rotation. The token itself must never
     * appear in an audit line.
     */
    void tokenRotated() {
        record(TOKEN_ROTATE);
    }

    void tokenRotateFailed(String code) {
        record(TOKEN_ROTATE_FAILED, "%reason%", code);
    }

    void playerDeleteApplied(String name) {
        record(PLAYER_DELETE, "%name%", name);
    }

    void playerDeleteRefused(String name, String code) {
        record(PLAYER_DELETE_REFUSED, "%name%", name, "%reason%", code);
    }

    private void record(String key, String... replacements) {
        String template = messages == null ? null : messages.apply(key);
        if (template == null || template.isEmpty()) {
            template = FALLBACK.get(key);
        }
        String line = template;
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            line = line.replace(replacements[i], replacements[i + 1]);
        }
        sink.accept(line);
    }
}
