/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.IpBanManager;
import com.github.games647.fastlogin.core.antibot.TrustedIpSet;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;
import com.google.common.base.Ticker;

/**
 * Regression tests for the WebUI security hardening: opt-in CORS, the per-IP
 * rate-limit table with its race-free monotonic clock, strict player lookups
 * (no INSERT for unknown players), literal-only IP bans and storage outages
 * surfacing as 503.
 */
class WebServerHardeningTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";

    private SQLStorage storage;
    private WebServer server;
    private HttpClient client;
    private String baseUri;

    @BeforeEach
    void startServer() {
        StoredProfile alice = new StoredProfile(1L, UUID.randomUUID(), "Alice", false,
                FloodgateState.FALSE, "203.0.113.7", java.time.Instant.now());

        storage = mock(SQLStorage.class);
        when(storage.loadAllProfiles(anyInt(), anyInt())).thenReturn(List.of(alice));
        when(storage.countProfiles(any())).thenReturn(1);
        when(storage.getDatabaseType()).thenReturn("sqlite");

        server = new WebServer(LoggerFactory.getLogger("WebServerHardeningTest"),
                storage, null, "test", null);
        server.start("127.0.0.1", 0, TOKEN);
        baseUri = "http://127.0.0.1:" + server.port();
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    private HttpResponse<String> get(String path, String bearerToken, String origin) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUri + path)).GET();
        if (bearerToken != null) {
            request.header("Authorization", "Bearer " + bearerToken);
        }
        if (origin != null) {
            request.header("Origin", origin);
        }

        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> request(String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUri + path))
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .build();

        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    // ---- CORS is opt-in, never anyHost ------------------------------------

    @Test
    void crossOriginRequestGetsNoCorsHeaderWithoutWhitelist() throws Exception {
        HttpResponse<String> response = get("/api/players", TOKEN, "http://evil.example");

        assertEquals(200, response.statusCode());
        assertFalse(response.headers().firstValue("Access-Control-Allow-Origin").isPresent(),
                "ACAO must not be present without an explicit whitelist");
    }

    @Test
    void whitelistOnlyAllowsConfiguredOrigins() throws Exception {
        WebServer whitelisted = new WebServer(LoggerFactory.getLogger("WebServerHardeningTest"),
                storage, null, "test", null);
        whitelisted.start("127.0.0.1", 0, TOKEN, List.of("http://allowed.example"));

        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + whitelisted.port();

            HttpRequest allowed = HttpRequest.newBuilder(URI.create(base + "/api/players"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Origin", "http://allowed.example")
                    .GET().build();
            HttpResponse<String> allowedResponse = http.send(allowed, HttpResponse.BodyHandlers.ofString());
            assertEquals("http://allowed.example",
                    allowedResponse.headers().firstValue("Access-Control-Allow-Origin").orElse(null),
                    "whitelisted origin must receive ACAO");

            HttpRequest evil = HttpRequest.newBuilder(URI.create(base + "/api/players"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Origin", "http://evil.example")
                    .GET().build();
            HttpResponse<String> evilResponse = http.send(evil, HttpResponse.BodyHandlers.ofString());
            assertFalse(evilResponse.headers().firstValue("Access-Control-Allow-Origin").isPresent(),
                    "non-whitelisted origin must not receive ACAO");
        } finally {
            whitelisted.stop();
        }
    }

    // ---- per-IP rate-limit table is swept ---------------------------------

    @Test
    void idleRateLimitEntriesAreEvictedBySweep() {
        for (int i = 0; i < 20; i++) {
            assertTrue(server.checkRateLimit("10.0.0." + i),
                    "fresh IP must pass the rate limiter");
        }
        assertEquals(20, server.trackedIpCount());

        // advance the monotonic clock beyond the idle threshold (5 minutes)
        server.sweepRateLimiters(System.nanoTime() + WebServer.IDLE_SWEEP_NANOS * 2);

        assertEquals(0, server.trackedIpCount(),
                "idle entries must be evicted by the sweep");
    }

    // ---- window race + monotonic clock ------------------------------------

    @Test
    void concurrentRequestsCannotExceedTheRateLimit() throws Exception {
        int threads = 100;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();

        Thread[] workers = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            workers[i] = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    return;
                }
                if (server.checkRateLimit("198.51.100.7")) {
                    allowed.incrementAndGet();
                }
            });
            workers[i].start();
        }

        start.countDown();
        for (Thread worker : workers) {
            worker.join();
        }

        assertTrue(allowed.get() <= 10,
                "at most 10 requests per window must pass, got " + allowed.get());
    }

    private void runLockInMock() {
        when(storage.withNameLock(anyString(),
                org.mockito.ArgumentMatchers.<java.util.function.Supplier<Object>>any()))
                .thenAnswer(invocation -> {
            java.util.function.Supplier<?> supplier = invocation.getArgument(1);
            return supplier.get();
            });
    }

    // ---- strict lookups, no INSERT for unknown players --------------------

    @Test
    void getUnknownPlayerReturns404() throws Exception {
        when(storage.findProfileByName("Ghost")).thenReturn(null);

        HttpResponse<String> response = request("GET", "/api/players/Ghost", null);

        assertEquals(404, response.statusCode());
        verify(storage, never()).save(any());
    }

    @Test
    void toggleUnknownPlayerWithoutListenerReturns404AndSavesNothing() throws Exception {
        when(storage.findProfileByName("Ghost")).thenReturn(null);
        runLockInMock();

        HttpResponse<String> response =
                request("PUT", "/api/players/Ghost/premium", "{}");

        assertEquals(404, response.statusCode(),
                "unknown players must not be created by the WebUI fallback");
        verify(storage, never()).save(any(StoredProfile.class));
    }

    @Test
    void failedSaveIsReportedAsError() throws Exception {
        StoredProfile bob = new StoredProfile(2L, UUID.randomUUID(), "Bob", true,
                FloodgateState.FALSE, "203.0.113.8", java.time.Instant.now());
        when(storage.findProfileByName("Bob")).thenReturn(bob);
        when(storage.saveQuietly(any(StoredProfile.class))).thenReturn(false);
        runLockInMock();

        HttpResponse<String> response = request("PUT", "/api/players/Bob/cracked", "{}");

        assertEquals(500, response.statusCode(),
                "a failed save must not be reported as success");
        assertTrue(response.body().contains("error"));
    }

    // ---- pagination arithmetic and pushdown -------------------------------

    @Test
    void hugePageNumberDoesNotOverflowIntoNegativeOffset() throws Exception {
        when(storage.loadAllProfiles(Integer.MAX_VALUE, 20)).thenReturn(List.of());
        when(storage.countProfiles(null)).thenReturn(1);

        HttpResponse<String> response =
                request("GET", "/api/players?page=2147483647&size=20", null);

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"players\":[]"), response.body());
        assertTrue(response.body().contains("\"total\":1"), response.body());
        verify(storage).loadAllProfiles(Integer.MAX_VALUE, 20);
    }

    @Test
    void paginationForwardsComputedPositiveOffsetAndSize() throws Exception {
        HttpResponse<String> response = request("GET", "/api/players?page=2&size=5", null);

        assertEquals(200, response.statusCode(), response.body());
        verify(storage).loadAllProfiles(5, 5);
        verify(storage).countProfiles(null);
    }

    @Test
    void searchPaginationIsPushedDownToStorage() throws Exception {
        SQLStorage.ProfileSearchResult result = mock(SQLStorage.ProfileSearchResult.class);
        when(result.getProfiles()).thenReturn(List.of());
        when(result.getTotal()).thenReturn(0);
        when(storage.searchProfiles("ali", 5, 5)).thenReturn(result);

        HttpResponse<String> response = request("GET", "/api/players?q=ali&page=2&size=5", null);

        assertEquals(200, response.statusCode(), response.body());
        verify(storage).searchProfiles("ali", 5, 5);
        verify(storage, never()).loadAllProfiles(anyInt(), anyInt());
    }

    @Test
    void hugeSearchPageUsesClampedPositiveOffset() throws Exception {
        SQLStorage.ProfileSearchResult result = mock(SQLStorage.ProfileSearchResult.class);
        when(result.getProfiles()).thenReturn(List.of());
        when(result.getTotal()).thenReturn(3);
        when(storage.searchProfiles("ali", Integer.MAX_VALUE, 20)).thenReturn(result);

        HttpResponse<String> response =
                request("GET", "/api/players?q=ali&page=2147483647&size=20", null);

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"players\":[]"), response.body());
        assertTrue(response.body().contains("\"total\":3"), response.body());
        verify(storage).searchProfiles("ali", Integer.MAX_VALUE, 20);
    }

    // ---- online list honesty ----------------------------------------------

    @Test
    void onlineListStorageFailureReturns503InsteadOfEmpty200() throws Exception {
        when(storage.findProfileByName("Alice"))
                .thenThrow(new StorageUnavailableException("down", null));
        server.setOnlinePlayersSupplier(() -> List.of("Alice"));

        HttpResponse<String> response = request("GET", "/api/online", null);

        assertEquals(503, response.statusCode(), response.body());
        assertTrue(response.body().contains("storage unavailable"), response.body());
    }

    @Test
    void onlineListDoesNotFabricateMissingProfiles() throws Exception {
        StoredProfile alice = new StoredProfile(1L, UUID.randomUUID(), "Alice", false,
                FloodgateState.FALSE, "203.0.113.7", java.time.Instant.now());
        when(storage.findProfileByName("Ghost")).thenReturn(null);
        when(storage.findProfileByName("Alice")).thenReturn(alice);
        server.setOnlinePlayersSupplier(() -> List.of("Ghost", "Alice"));

        HttpResponse<String> response = request("GET", "/api/online", null);

        assertEquals(200, response.statusCode(), response.body());
        assertFalse(response.body().contains("Ghost"), response.body());
        assertTrue(response.body().contains("Alice"), response.body());
    }

    // ---- JSON nesting depth ----------------------------------------------

    @Test
    void deeplyNestedJsonBodyIsRejectedWith400() throws Exception {
        String depth = "{\"a\":".repeat(200) + "1" + "}".repeat(200);

        HttpResponse<String> response = request("POST", "/api/antibot/ban", depth);

        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"reason\":\"invalid\""), response.body());
    }

    // ---- per-IP rate-limit table hard cap --------------------------------

    @Test
    void perIpRateLimitTableIsStrictlyBounded() {
        int total = WebServer.MAX_TRACKED_IPS + 500;
        for (int i = 0; i < total; i++) {
            String ip = "10." + (i / 65536) + "." + ((i / 256) % 256) + "." + (i % 256);
            assertTrue(server.checkRateLimit(ip), "fresh IP must pass the rate limiter");
        }

        assertTrue(server.trackedIpCount() <= WebServer.MAX_TRACKED_IPS,
                "tracked IP table must stay bounded, got " + server.trackedIpCount());
    }

    @Test
    void activeRateLimitEntrySurvivesAFloodOfNewAddresses() {
        assertTrue(server.checkRateLimit("192.0.2.1"));
        for (int i = 0; i < WebServer.MAX_TRACKED_IPS + 200; i++) {
            server.checkRateLimit("10." + (i / 65536) + "." + ((i / 256) % 256) + "." + (i % 256));
            if ((i & 63) == 0) {
                server.checkRateLimit("192.0.2.1");
            }
        }

        assertTrue(server.trackedIpCount() <= WebServer.MAX_TRACKED_IPS);
        assertTrue(server.tracksIp("192.0.2.1"),
                "a recently used address should not be evicted ahead of idle entries");
    }

    // ---- storage outage surfaces as 503 -----------------------------------

    @Test
    void storageOutageReturns503InsteadOfEmptyList() throws Exception {
        when(storage.loadAllProfiles(anyInt(), anyInt()))
                .thenThrow(new StorageUnavailableException("down", null));
        when(storage.countProfiles(any()))
                .thenThrow(new StorageUnavailableException("down", null));

        HttpResponse<String> response = request("GET", "/api/players", null);

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("storage unavailable"),
                "outage must be visible in the body");
    }

    // ---- ban endpoint takes literal IPs only ------------------------------

    @Test
    void banRejectsHostnamesAndUnreasonableDurations() throws Exception {
        Ticker ticker = mock(Ticker.class);
        when(ticker.read()).thenReturn(0L);
        IpBanManager banManager = new IpBanManager(ticker);
        AntiBotService antiBot = mock(AntiBotService.class);
        when(antiBot.getIpBanManager()).thenReturn(banManager);
        when(antiBot.getTrustedIpSet()).thenReturn(new TrustedIpSet(java.util.Collections.emptySet()));
        when(antiBot.isEnabled()).thenReturn(true);

        WebServer banServer = new WebServer(LoggerFactory.getLogger("WebServerHardeningTest"),
                storage, antiBot, "test", null);
        banServer.start("127.0.0.1", 0, TOKEN);
        try {
            HttpClient http = HttpClient.newHttpClient();

            // hostname input must be rejected with 400 before any DNS lookup
            HttpResponse<String> hostname = post(http, banServer.port(),
                    "{\"ip\": \"evil.attacker.example\", \"duration\": 60}");
            assertEquals(400, hostname.statusCode(),
                    "hostname input must not trigger DNS resolution");

            HttpResponse<String> negative = post(http, banServer.port(),
                    "{\"ip\": \"203.0.113.9\", \"duration\": -5}");
            assertEquals(400, negative.statusCode(), "negative duration must be rejected");

            HttpResponse<String> huge = post(http, banServer.port(),
                    "{\"ip\": \"203.0.113.9\", \"duration\": "
                            + (AntiBotApiHandler.MAX_BAN_DURATION_SECONDS + 1) + "}");
            assertEquals(400, huge.statusCode(), "over-cap duration must be rejected");

            HttpResponse<String> valid = post(http, banServer.port(),
                    "{\"ip\": \"203.0.113.9\", \"duration\": 60}");
            assertEquals(200, valid.statusCode(), "literal IP ban must still work");
            assertTrue(banManager.banCount() == 1, "ban must be registered");
        } finally {
            banServer.stop();
        }
    }

    private HttpResponse<String> post(HttpClient http, int port, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/antibot/ban"))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    // ---- type-safe ban body, lang endpoint rate limited -------------------

    @Test
    void banRejectsNonStringIpField() throws Exception {
        Ticker ticker = mock(Ticker.class);
        when(ticker.read()).thenReturn(0L);
        IpBanManager banManager = new IpBanManager(ticker);
        AntiBotService antiBot = mock(AntiBotService.class);
        when(antiBot.getIpBanManager()).thenReturn(banManager);
        when(antiBot.getTrustedIpSet()).thenReturn(new TrustedIpSet(java.util.Collections.emptySet()));
        when(antiBot.isEnabled()).thenReturn(true);

        WebServer banServer = new WebServer(LoggerFactory.getLogger("WebServerHardeningTest"),
                storage, antiBot, "test", null);
        banServer.start("127.0.0.1", 0, TOKEN);
        try {
            HttpClient http = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + banServer.port() + "/api/antibot/ban"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"ip\": 12345}"))
                    .build();

            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode(),
                    "a non-string ip field must be rejected with 400, not 500");
        } finally {
            banServer.stop();
        }
    }

    @Test
    void languageEndpointIsRateLimitedToo() throws Exception {
        HttpResponse<String> overLimit = null;
        for (int i = 0; i < 11; i++) {
            HttpResponse<String> response = get("/api/lang/en", null, null);
            if (i == 10) {
                overLimit = response;
            }
        }

        assertEquals(429, overLimit.statusCode(),
                "the public language endpoint must be rate limited as well");
    }

    @Test
    void panelLangMetadataIsPublicAndReflectsConfig() throws Exception {
        // Default server (no setPanelLang call) reports English
        HttpResponse<String> response = get("/api/lang", null, null);
        assertEquals(200, response.statusCode(),
                "the language metadata endpoint is public and must not 401");
        assertTrue(response.body().contains("\"default\":\"en\""),
                "unexpected metadata body: " + response.body());

        // A server configured with web.lang=zh reports it as the panel default
        WebServer zhServer = new WebServer(LoggerFactory.getLogger("WebServerHardeningTest"),
                storage, null, "test", null);
        zhServer.setPanelLang("zh");
        zhServer.start("127.0.0.1", 0, TOKEN);
        try {
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> zhResponse = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + zhServer.port() + "/api/lang"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, zhResponse.statusCode());
            assertTrue(zhResponse.body().contains("\"default\":\"zh\""),
                    "unexpected metadata body: " + zhResponse.body());
        } finally {
            zhServer.stop();
        }
    }
}
