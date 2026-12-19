/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.IpBanManager;
import com.github.games647.fastlogin.core.antibot.PerIpRateLimiter;
import com.github.games647.fastlogin.core.antibot.TrustedIpSet;
import com.google.common.base.Ticker;

/**
 * Tests for the panel anti-bot moderation API: ban/unban against the shared
 * ban truth, the result contract, input validation, audit entries and the
 * connection rejection path.
 */
class WebServerAntiBotApiTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";
    private static final Logger LOGGER = LoggerFactory.getLogger(WebServerAntiBotApiTest.class);

    private final Ticker ticker = mock(Ticker.class);
    private final IpBanManager banManager = new IpBanManager(ticker);
    private final List<String> auditEntries = new CopyOnWriteArrayList<>();

    private AntiBotService antiBot(TrustedIpSet trusted) {
        return antiBot(trusted, true);
    }

    private AntiBotService antiBot(TrustedIpSet trusted, boolean enabled) {
        when(ticker.read()).thenReturn(0L);
        return new AntiBotService(LOGGER, enabled, () -> true, trusted, banManager,
                new PerIpRateLimiter(ticker, 1000, 10_000, 10_000, 300_000), 60_000, ticker);
    }

    /**
     * Start a panel around the given service with a recording audit sink.
     */
    private WebServer start(AntiBotService antiBot) {
        WebServer server = new WebServer(LOGGER, null, antiBot, "test", null);
        server.setAuditSink(auditEntries::add);
        server.start("127.0.0.1", 0, TOKEN);
        return server;
    }

    // ---- ban blocks the next connection; unban restores it ----------------

    @Test
    void banBlocksConnectionsAndUnbanRestoresThem() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            HttpResponse<String> ban = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 600, \"reason\": \"griefing\"}");
            assertEquals(200, ban.statusCode());
            assertTrue(ban.body().contains("\"state\":\"success\""), ban.body());
            assertTrue(ban.body().contains("\"source\":\"panel\""), ban.body());

            InetSocketAddress banned = new InetSocketAddress("203.0.113.9", 25565);
            InetSocketAddress other = new InetSocketAddress("203.0.113.7", 25565);
            assertEquals(AntiBotService.Action.Block, antiBot.onIncomingConnection(banned, "Bot"),
                    "a banned IP must be explicitly rejected");
            assertEquals(AntiBotService.Action.Continue, antiBot.onIncomingConnection(other, "User"),
                    "other addresses are unaffected");

            HttpResponse<String> unban = request("DELETE", server.port(), "/api/antibot/ban/203.0.113.9", null);
            assertEquals(200, unban.statusCode());
            assertTrue(unban.body().contains("\"state\":\"success\""), unban.body());

            assertEquals(AntiBotService.Action.Continue, antiBot.onIncomingConnection(banned, "Bot"),
                    "after unban the next connection must pass without a restart");
        } finally {
            server.stop();
        }
    }

    // ---- re-ban replaces duration and metadata ---------------------------

    @Test
    void reBanOverwritesExpiryAndMetadata() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            assertEquals(200, request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 600, \"reason\": \"first\"}").statusCode());
            assertEquals(200, request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 60, \"reason\": \"second\"}").statusCode());

            List<Map<String, Object>> bans = banManager.getBannedIps();
            assertEquals(1, bans.size());
            assertEquals("second", bans.get(0).get("reason"));
            assertEquals(60_000L, bans.get(0).get("remainingMs"),
                    "the new duration must win, as with rate-limit re-bans");
        } finally {
            server.stop();
        }
    }

    // ---- list carries source, reason and expiry --------------------------

    @Test
    void bannedListCarriesSourceReasonAndExpiry() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 600, \"reason\": \"griefing\"}");

            HttpResponse<String> list = request("GET", server.port(), "/api/antibot/bans", null);
            assertEquals(200, list.statusCode());
            String body = list.body();
            assertTrue(body.contains("\"ip\":\"203.0.113.9\""), body);
            assertTrue(body.contains("\"source\":\"panel\""), body);
            assertTrue(body.contains("\"reason\":\"griefing\""), body);
            assertTrue(body.contains("\"remainingMs\":600000"), body);
            assertTrue(body.contains("\"expiresAtMs\":"), body);
        } finally {
            server.stop();
        }
    }

    // ---- trusted targets are refused ------------------------------------

    @Test
    void trustedTargetIsRefusedWithoutRecordingABan() throws Exception {
        TrustedIpSet trusted = new TrustedIpSet(
                Collections.singleton(InetAddress.getByName("203.0.113.9")));
        AntiBotService antiBot = antiBot(trusted);
        WebServer server = start(antiBot);
        try {
            HttpResponse<String> ban = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 600}");
            assertEquals(400, ban.statusCode(),
                    "a ban that can never take effect must not be reported as success");
            assertTrue(ban.body().contains("\"reason\":\"trusted\""), ban.body());
            assertFalse(banManager.isBanned(InetAddress.getByName("203.0.113.9")),
                    "no ban entry may be recorded for a trusted address");
            assertEquals(1, auditEntries.size(), "a refused action still audits once");
            assertTrue(auditEntries.get(0).contains("refused"), auditEntries.get(0));
        } finally {
            server.stop();
        }
    }

    // ---- disabled protection refuses bans --------------------------------

    @Test
    void disabledAntiBotRefusesBanWithoutRecording() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()), false);
        WebServer server = start(antiBot);
        try {
            HttpResponse<String> ban = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 600}");
            assertEquals(400, ban.statusCode(),
                    "a ban with anti-bot disabled would never block anything");
            assertTrue(ban.body().contains("\"reason\":\"anti-bot-disabled\""), ban.body());
            assertFalse(banManager.isBanned(InetAddress.getByName("203.0.113.9")),
                    "no ban entry may be recorded when the protection is off");
            assertEquals(1, auditEntries.size(), "the refused action still audits once");
            assertTrue(auditEntries.get(0).contains("refused"), auditEntries.get(0));
        } finally {
            server.stop();
        }
    }

    // ---- full ban table surfaces as 500 ---------------------------------

    @Test
    void fullBanTableRefusesWith500() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            for (int i = 0; i < IpBanManager.MAX_BANS; i++) {
                assertTrue(banManager.ban(InetAddress.getByName(
                        "10." + (i / 256) + "." + (i % 256) + ".1"), 60_000));
            }

            HttpResponse<String> ban = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 60}");
            assertEquals(500, ban.statusCode(), "a dropped ban must not be reported as success");
            assertTrue(ban.body().contains("\"reason\":\"ban-list-full\""), ban.body());
        } finally {
            server.stop();
        }
    }

    // ---- unban of an unknown IP -----------------------------------------

    @Test
    void unbanUnknownIpReturns404WithReason() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            HttpResponse<String> unban = request("DELETE", server.port(), "/api/antibot/ban/203.0.113.9", null);
            assertEquals(404, unban.statusCode());
            assertTrue(unban.body().contains("\"state\":\"failed\""), unban.body());
            assertTrue(unban.body().contains("\"reason\":\"not-found\""), unban.body());
        } finally {
            server.stop();
        }
    }

    // ---- input validation -----------------------------------------------

    @Test
    void reasonAndDurationAreValidated() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            HttpResponse<String> nonString = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"reason\": 42}");
            assertEquals(400, nonString.statusCode(),
                    "a non-string reason must be rejected with 400, not 500");

            String longReason = "x".repeat(AntiBotApiHandler.MAX_REASON_LENGTH + 1);
            HttpResponse<String> tooLong = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"reason\": \"" + longReason + "\"}");
            assertEquals(400, tooLong.statusCode());

            HttpResponse<String> nonNumber = request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": \"60\"}");
            assertEquals(400, nonNumber.statusCode(),
                    "a non-number duration must be rejected with 400, not silently defaulted");

            HttpResponse<String> malformed = request("POST", server.port(), "/api/antibot/ban",
                    "{not valid json");
            assertEquals(400, malformed.statusCode(),
                    "an unparseable body must be a clean 400, not an opaque 500: " + malformed.body());
            assertTrue(malformed.body().contains("\"reason\":\"invalid\""), malformed.body());

            assertEquals(0, banManager.banCount(), "rejected requests must not record bans");
        } finally {
            server.stop();
        }
    }

    // ---- audit entries --------------------------------------------------

    @Test
    void everyValidatedActionProducesExactlyOneAuditEntry() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 60, \"reason\": \"griefing\"}");
            assertEquals(1, auditEntries.size());
            String applied = auditEntries.get(0);
            assertTrue(applied.contains("203.0.113.9") && applied.contains("griefing")
                    && applied.contains("60"), applied);

            request("DELETE", server.port(), "/api/antibot/ban/203.0.113.9", null);
            assertEquals(2, auditEntries.size());
            assertTrue(auditEntries.get(1).contains("203.0.113.9"), auditEntries.get(1));

            request("DELETE", server.port(), "/api/antibot/ban/203.0.113.9", null);
            assertEquals(3, auditEntries.size(), "a refused unban still audits once");
            assertTrue(auditEntries.get(2).contains("refused"), auditEntries.get(2));
        } finally {
            server.stop();
        }
    }

    @Test
    void auditUsesTheWiredMessageSource() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = new WebServer(LOGGER, null, antiBot, "test", null);
        server.setAuditSink(auditEntries::add);
        server.setAuditMessages(key -> "ZH " + key + " %ip% %duration% %reason%");
        server.start("127.0.0.1", 0, TOKEN);
        try {
            request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 60, \"reason\": \"griefing\"}");
            assertEquals(1, auditEntries.size());
            assertTrue(auditEntries.get(0).startsWith("ZH web-audit-ban"), auditEntries.get(0));
            assertFalse(auditEntries.get(0).contains("%ip%"), "placeholders must be replaced");
        } finally {
            server.stop();
        }
    }

    // ---- stats only count active bans -----------------------------------

    @Test
    void statsExcludeExpiredBans() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            assertEquals(200, request("POST", server.port(), "/api/antibot/ban",
                    "{\"ip\": \"203.0.113.9\", \"duration\": 60}").statusCode());
            // Ban duration was 60 seconds; advance the shared monotonic ticker
            // past expiry (Ticker returns nanoseconds).
            when(ticker.read()).thenReturn(61_000_000_000L);

            HttpResponse<String> stats = request("GET", server.port(), "/api/antibot/stats", null);

            assertEquals(200, stats.statusCode(), stats.body());
            assertTrue(stats.body().contains("\"banCount\":0"), stats.body());
            assertTrue(banManager.getBannedIps().isEmpty(), "expired ban should be removed");
        } finally {
            server.stop();
        }
    }

    // ---- bearer auth stays ----------------------------------------------

    @Test
    void moderationEndpointsRequireTheBearerToken() throws Exception {
        AntiBotService antiBot = antiBot(new TrustedIpSet(Collections.emptySet()));
        WebServer server = start(antiBot);
        try {
            HttpClient http = HttpClient.newHttpClient();
            HttpRequest ban = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.port() + "/api/antibot/ban"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"ip\": \"203.0.113.9\"}"))
                    .build();
            assertEquals(401, http.send(ban, HttpResponse.BodyHandlers.ofString()).statusCode(),
                    "ban without the token must be rejected");

            HttpRequest unban = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.port() + "/api/antibot/ban/203.0.113.9"))
                    .DELETE()
                    .build();
            assertEquals(401, http.send(unban, HttpResponse.BodyHandlers.ofString()).statusCode(),
                    "unban without the token must be rejected");
            assertEquals(0, banManager.banCount(), "unauthorized requests must not touch the ban list");
        } finally {
            server.stop();
        }
    }

    private HttpResponse<String> request(String method, int port, String path, String body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json");
        if ("POST".equals(method)) {
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body));
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.GET();
        }
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
