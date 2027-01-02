/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import com.github.games647.fastlogin.core.shared.PremiumToggleResult;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Audit trail for panel moderation actions.
 *
 * <p>Applied changes are logged individually. Repeated refusals share a summary. Entries are written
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
    static final String TOGGLE = "web-audit-toggle";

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
        defaults.put(PLAYER_DELETE, "[WebUI] Deleted player %name%");
        defaults.put(PLAYER_DELETE_REFUSED, "[WebUI] Delete of player %name% refused: %reason%");
        defaults.put(TOGGLE, "[WebUI] Set login mode for %name% to %mode%: %state% (%detail%)");
        FALLBACK = Collections.unmodifiableMap(defaults);
    }

    private final Consumer<String> sink;
    private final Function<String, String> messages;
    private final PanelLogWindow window;
    private final String source;

    AuditLog(Consumer<String> sink, Function<String, String> messages, PanelLogWindow window, String source) {
        this.sink = sink;
        this.messages = messages;
        this.window = window;
        this.source = source;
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

    private String format(String key, String... replacements) {
        String template = messages == null ? null : messages.apply(key);
        if (template == null || template.isEmpty()) {
            template = FALLBACK.get(key);
        }
        String line = template;
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            line = line.replace(replacements[i], replacements[i + 1]);
        }
        return line;
    }

    private void record(String key, String... replacements) {
        boolean failed = BAN_REFUSED.equals(key) || UNBAN_REFUSED.equals(key)
                || TOKEN_ROTATE_FAILED.equals(key) || PLAYER_DELETE_REFUSED.equals(key);
        write(format(key, replacements), failed ? List.of(source, key, Arrays.asList(replacements)) : null);
    }

    void toggle(String name, boolean premium, PremiumToggleResult result) {
        String mode = premium ? "premium" : "cracked";
        boolean failed = result.getState() == PremiumToggleResult.State.FAILED;
        String detail = failed || result.getState() == PremiumToggleResult.State.PENDING
                ? "reason=" + result.getReasonValue() : "kick=" + result.getKickValue();
        String line = format(TOGGLE, "%mode%", mode, "%state%", result.getState().name(),
                "%detail%", detail, "%name%", name);
        write(line, failed ? List.of(source, mode, name, detail) : null);
    }

    private void write(String text, Object failureKey) {
        String line = text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ") + " (source=" + source + ")";
        if (failureKey == null || window.first(failureKey, line, sink)) {
            sink.accept(line);
        }
    }
}
