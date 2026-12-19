/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.IpBanManager;
import com.github.games647.fastlogin.core.antibot.TrustedIpSet;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handler for the anti-bot API endpoints.
 */
public class AntiBotApiHandler {

    // InetAddress.getByName() performs blocking DNS for anything that is not an
    // IP literal, so a hostname input would stall a panel request thread until
    // the lookup times out (thread-pool exhaustion). Inputs are therefore
    // matched against these literal patterns before resolution; a string that
    // matches is parsed by the JDK as a pure literal and never hits DNS.
    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern IPV6_PATTERN = Pattern.compile(
            "^([0-9a-fA-F]{1,4}:){7,7}[0-9a-fA-F]{1,4}$"
            + "|^([0-9a-fA-F]{1,4}:){1,7}:$"
            + "|^([0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{1,4}$"
            + "|^([0-9a-fA-F]{1,4}:){1,5}(:[0-9a-fA-F]{1,4}){1,2}$"
            + "|^([0-9a-fA-F]{1,4}:){1,4}(:[0-9a-fA-F]{1,4}){1,3}$"
            + "|^([0-9a-fA-F]{1,4}:){1,3}(:[0-9a-fA-F]{1,4}){1,4}$"
            + "|^([0-9a-fA-F]{1,4}:){1,2}(:[0-9a-fA-F]{1,4}){1,5}$"
            + "|^[0-9a-fA-F]{1,4}:((:[0-9a-fA-F]{1,4}){1,6})$"
            + "|^:((:[0-9a-fA-F]{1,4}){1,7}|:)$"
            + "|^::(ffff(:0{1,4}){0,1}:){0,1}((25[0-5]|(2[0-4]|1{0,1}[0-9]){0,1}[0-9])\\.){3,3}"
            + "(25[0-5]|(2[0-4]|1{0,1}[0-9]){0,1}[0-9])$"
            + "|^([0-9a-fA-F]{1,4}:){1,4}:((25[0-5]|(2[0-4]|1{0,1}[0-9]){0,1}[0-9])\\.){3,3}"
            + "(25[0-5]|(2[0-4]|1{0,1}[0-9]){0,1}[0-9])$");

    // Longest temporary ban the panel may set (30 days)
    static final long MAX_BAN_DURATION_SECONDS = 2_592_000L;

    // Longest operator note stored with a panel ban
    static final int MAX_REASON_LENGTH = 200;

    private final AntiBotService antiBot;
    private final AuditLog audit;

    public AntiBotApiHandler(AntiBotService antiBot, AuditLog audit) {
        this.antiBot = antiBot;
        this.audit = audit;
    }

    /**
     * Handle GET /api/antibot/stats request.
     *
     * @param ctx the panel context
     */
    public void handleStats(PanelContext ctx) {
        IpBanManager banManager = antiBot.getIpBanManager();
        // Expired entries are pruned lazily; remove them before counting so the
        // statistics only report bans that are still active.
        banManager.cleanup();

        Map<String, Object> stats = new HashMap<>();
        // Report the real configuration-driven state
        stats.put("enabled", antiBot.isEnabled());
        stats.put("banCount", banManager.banCount());

        ctx.json(stats);
    }

    /**
     * Handle GET /api/antibot/bans request.
     *
     * @param ctx the panel context
     */
    public void handleListBans(PanelContext ctx) {
        IpBanManager banManager = antiBot.getIpBanManager();
        List<Map<String, Object>> bans = banManager.getBannedIps();

        ctx.json(bans);
    }

    /**
     * Handle POST /api/antibot/ban request.
     *
     * <p>Expects JSON body: {"ip": "x.x.x.x", "duration": 300, "reason": "..."},
     * where duration is optional (default 300 seconds) and reason is an
     * optional operator note. Responses follow the panel result contract:
     * 200 with {@code state=success} when the ban is recorded, 400/500 with
     * {@code state=failed} and a machine-readable {@code reason} otherwise.</p>
     *
     * @param ctx the panel context
     */
    public void handleBan(PanelContext ctx) {
        Map<String, Object> body;
        try {
            body = JsonCodec.readObject(ctx.body());
        } catch (Exception e) {
            // An unparseable body is a client error with the standard result
            // shape, not an opaque 500
            fail(ctx, 400, "invalid", "Request body must be a JSON object");
            return;
        }

        // Type-check before casting: a non-string "ip" would otherwise throw
        // ClassCastException (HTTP 500) instead of a proper 400
        if (!(body.get("ip") instanceof String)) {
            fail(ctx, 400, "invalid", "Missing or invalid 'ip' field (string expected)");
            return;
        }

        String ip = ((String) body.get("ip")).trim();
        if (ip.isEmpty()) {
            fail(ctx, 400, "invalid", "Missing 'ip' field");
            return;
        }

        // Reject hostnames before resolution - resolving them would block the
        // request thread on DNS
        if (!isIpLiteral(ip)) {
            fail(ctx, 400, "invalid", "Invalid IP address (literal IP required)");
            return;
        }

        long durationMs = 300_000; // Default 5 minutes
        Object durationObj = body.get("duration");
        if (durationObj != null && !(durationObj instanceof Number)) {
            fail(ctx, 400, "invalid", "Invalid 'duration' field (number expected)");
            return;
        }
        if (durationObj instanceof Number) {
            long seconds = ((Number) durationObj).longValue();
            if (seconds <= 0 || seconds > MAX_BAN_DURATION_SECONDS) {
                // Reject non-positive and absurd durations
                fail(ctx, 400, "invalid", "duration must be between 1 and "
                        + MAX_BAN_DURATION_SECONDS + " seconds");
                return;
            }
            durationMs = seconds * 1000;
        }

        String reason = readReason(ctx, body.get("reason"));
        if (reason == null) {
            return;
        }

        try {
            InetAddress address = InetAddress.getByName(ip);
            // A trusted address bypasses bans at every entry point, so banning
            // one could never take effect. Refuse instead of recording a ban
            // the panel would misleadingly report as active.
            TrustedIpSet trustedIpSet = antiBot.getTrustedIpSet();
            if (trustedIpSet.isTrusted(address)) {
                audit.banRefused(ip, "trusted");
                fail(ctx, 400, "trusted",
                        "IP is in the anti-bot trusted list; remove it there before banning");
                return;
            }
            // Same honesty rule when the protection is disabled: every check
            // short-circuits to Continue, so a recorded ban would block
            // nothing.
            if (!antiBot.isEnabled()) {
                audit.banRefused(ip, "anti-bot-disabled");
                fail(ctx, 400, "anti-bot-disabled",
                        "Anti-bot protection is disabled; a ban would have no effect");
                return;
            }

            IpBanManager banManager = antiBot.getIpBanManager();
            boolean recorded = banManager.ban(address, durationMs,
                    IpBanManager.SOURCE_PANEL, reason);
            if (!recorded) {
                audit.banRefused(ip, "ban-list-full");
                fail(ctx, 500, "ban-list-full", "Ban list is full");
                return;
            }
            audit.banApplied(ip, durationMs, reason);

            Map<String, Object> result = new HashMap<>();
            result.put("state", "success");
            result.put("success", true);
            result.put("ip", ip);
            result.put("durationMs", durationMs);
            result.put("source", IpBanManager.SOURCE_PANEL);
            result.put("reason", reason);
            ctx.json(result);
        } catch (UnknownHostException e) {
            fail(ctx, 400, "invalid", "Invalid IP address");
        }
    }

    /**
     * Handle DELETE /api/antibot/ban/:ip request.
     *
     * <p>Removes the ban (no matter whether it came from the rate limit or a
     * panel action). Responses follow the panel result contract: 200 with
     * {@code state=success} when a ban was removed, 404 with
     * {@code state=failed} when the IP is not banned.</p>
     *
     * @param ctx the panel context
     */
    public void handleUnban(PanelContext ctx) {
        String ip = ctx.pathParam("ip");

        // Same literal-only rule as ban - no DNS on request threads
        if (!isIpLiteral(ip)) {
            fail(ctx, 400, "invalid", "Invalid IP address (literal IP required)");
            return;
        }

        try {
            InetAddress address = InetAddress.getByName(ip);
            IpBanManager banManager = antiBot.getIpBanManager();
            boolean removed = banManager.unban(address);

            if (removed) {
                audit.unbanApplied(ip);
                Map<String, Object> result = new HashMap<>();
                result.put("state", "success");
                result.put("success", true);
                result.put("ip", ip);
                ctx.json(result);
            } else {
                audit.unbanRefused(ip, "not-found");
                fail(ctx, 404, "not-found", "IP not found in ban list");
            }
        } catch (UnknownHostException e) {
            fail(ctx, 400, "invalid", "Invalid IP address");
        }
    }

    /**
     * Validate and sanitize the optional operator note of a ban request.
     *
     * @param ctx  the panel context (for writing a 400 response)
     * @param raw  the raw {@code reason} body field (may be absent)
     * @return the sanitized note (possibly empty), or {@code null} after
     *         writing a 400 response
     */
    private static String readReason(PanelContext ctx, Object raw) {
        if (raw == null) {
            return "";
        }
        if (!(raw instanceof String)) {
            fail(ctx, 400, "invalid", "Invalid 'reason' field (string expected)");
            return null;
        }
        // Strip control characters: the note is stored, shown in the panel and
        // written to the audit log
        String reason = ((String) raw).replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        if (reason.length() > MAX_REASON_LENGTH) {
            fail(ctx, 400, "invalid", "reason must be at most " + MAX_REASON_LENGTH + " characters");
            return null;
        }
        return reason;
    }

    private static void fail(PanelContext ctx, int status, String reason, String error) {
        Map<String, Object> body = new HashMap<>();
        body.put("state", "failed");
        body.put("success", false);
        body.put("reason", reason);
        body.put("error", error);
        ctx.status(status).json(body);
    }

    /**
     * Check whether the input is an IPv4 or IPv6 literal.
     *
     * <p>Only literals are ever handed to {@code InetAddress.getByName()}, so
     * the call can never trigger a DNS lookup.</p>
     *
     * @param input the candidate IP string (never null or empty)
     * @return true when the input is a syntactically valid IP literal
     */
    private static boolean isIpLiteral(String input) {
        if (input.indexOf(':') >= 0) {
            return IPV6_PATTERN.matcher(input).matches();
        }

        Matcher matcher = IPV4_PATTERN.matcher(input);
        if (!matcher.matches()) {
            return false;
        }

        for (int i = 1; i <= matcher.groupCount(); i++) {
            if (Integer.parseInt(matcher.group(i)) > 255) {
                return false;
            }
        }
        return true;
    }
}
