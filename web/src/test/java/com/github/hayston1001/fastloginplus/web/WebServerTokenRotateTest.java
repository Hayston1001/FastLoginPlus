/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.storage.SQLStorage;

/**
 * Tests for the panel token rotation: the old token dies immediately, the new
 * one is returned exactly once, a failed persistence keeps the old token, and
 * concurrent rotations have exactly one winner.
 */
class WebServerTokenRotateTest {

    private static final String OLD_TOKEN = "unit-test-token-0123456789abcdef";
    private static final String NEW_TOKEN = "rotated-token-fedcba9876543210";
    private static final Logger LOGGER = LoggerFactory.getLogger(WebServerTokenRotateTest.class);

    private final List<String> auditEntries = new CopyOnWriteArrayList<>();

    private WebServer start(TokenRotator rotator) {
        WebServer server = new WebServer(LOGGER, mock(SQLStorage.class), mock(AntiBotService.class), "test", null);
        server.setAuditSink(auditEntries::add);
        if (rotator != null) {
            server.setTokenRotator(rotator);
        }
        server.start("127.0.0.1", 0, OLD_TOKEN);
        return server;
    }

    // ---- rotation swaps the token and persists first ---------------------

    @Test
    void rotateSwapsTheTokenAndTheOldOneStopsWorking() throws Exception {
        String[] persisted = new String[1];
        WebServer server = start(() -> {
            persisted[0] = NEW_TOKEN;
            return NEW_TOKEN;
        });
        try {
            HttpResponse<String> rotate = request("POST", server.port(), "/api/token/rotate", OLD_TOKEN);
            assertEquals(200, rotate.statusCode());
            assertTrue(rotate.body().contains("\"state\":\"success\""), rotate.body());
            assertTrue(rotate.body().contains("\"token\":\"" + NEW_TOKEN + "\""), rotate.body());
            assertEquals(NEW_TOKEN, persisted[0], "the new token must be persisted before the swap");

            HttpResponse<String> old = request("GET", server.port(), "/api/status", OLD_TOKEN);
            assertEquals(401, old.statusCode(), "the old token must be dead immediately");

            HttpResponse<String> fresh = request("GET", server.port(), "/api/status", NEW_TOKEN);
            assertEquals(200, fresh.statusCode(), "the new token must work");
            assertFalse(fresh.body().contains(NEW_TOKEN),
                    "read-only endpoints must never echo the token");
        } finally {
            server.stop();
        }
    }

    @Test
    void rotationAuditsWithoutLeakingTheToken() throws Exception {
        WebServer server = start(() -> NEW_TOKEN);
        try {
            assertEquals(200, request("POST", server.port(), "/api/token/rotate", OLD_TOKEN).statusCode());
            assertEquals(1, auditEntries.size(), "one rotation audits exactly once");
            String entry = auditEntries.get(0);
            assertTrue(entry.contains("rotated"), entry);
            assertFalse(entry.contains(NEW_TOKEN), "the audit line must not carry the token");
            assertFalse(entry.contains(OLD_TOKEN), "the audit line must not carry the old token");
        } finally {
            server.stop();
        }
    }

    // ---- failed persistence keeps the old token --------------------------

    @Test
    void failedPersistenceKeepsTheOldTokenValid() throws Exception {
        WebServer server = start(() -> {
            throw new IOException("disk full");
        });
        try {
            HttpResponse<String> rotate = request("POST", server.port(), "/api/token/rotate", OLD_TOKEN);
            assertEquals(500, rotate.statusCode());
            assertTrue(rotate.body().contains("\"reason\":\"persist-failed\""), rotate.body());

            HttpResponse<String> still = request("GET", server.port(), "/api/status", OLD_TOKEN);
            assertEquals(200, still.statusCode(), "the old token must stay valid on failure");
            assertEquals(1, auditEntries.size());
            assertTrue(auditEntries.get(0).contains("persist-failed"), auditEntries.get(0));
        } finally {
            server.stop();
        }
    }

    // ---- concurrent rotations have exactly one winner --------------------

    @Test
    void concurrentRotationsHaveExactlyOneWinner() throws Exception {
        WebServer server = start(() -> NEW_TOKEN);
        try {
            int threads = 8;
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger winners = new AtomicInteger();
            AtomicInteger losers = new AtomicInteger();
            List<java.lang.Thread> workers = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                java.lang.Thread worker = new java.lang.Thread(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        if (server.rotateToken("Bearer " + OLD_TOKEN) != null) {
                            winners.incrementAndGet();
                        } else {
                            losers.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        losers.incrementAndGet();
                    }
                });
                workers.add(worker);
                worker.start();
            }
            ready.await();
            go.countDown();
            for (java.lang.Thread worker : workers) {
                worker.join(10_000);
            }

            assertEquals(1, winners.get(), "exactly one rotation may win with the same credential");
            assertEquals(threads - 1, losers.get(), "every other attempt must be superseded");
        } finally {
            server.stop();
        }
    }

    @Test
    void supersededCredentialIsRejected() throws Exception {
        WebServer server = start(() -> NEW_TOKEN);
        try {
            assertNotNull(server.rotateToken("Bearer " + OLD_TOKEN));
            assertNull(server.rotateToken("Bearer " + OLD_TOKEN),
                    "a superseded credential must not rotate again");
        } finally {
            server.stop();
        }
    }

    // ---- auth and availability ------------------------------------------

    @Test
    void rotationRequiresTheBearerToken() throws Exception {
        WebServer server = start(() -> NEW_TOKEN);
        try {
            assertEquals(401, request("POST", server.port(), "/api/token/rotate", null).statusCode());
            assertEquals(401, request("POST", server.port(), "/api/token/rotate", "wrong-token").statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void withoutARotatorRotationAnswers503() throws Exception {
        WebServer server = start(null);
        try {
            HttpResponse<String> rotate = request("POST", server.port(), "/api/token/rotate", OLD_TOKEN);
            assertEquals(503, rotate.statusCode());
            assertTrue(rotate.body().contains("\"reason\":\"no-rotator\""), rotate.body());
            HttpResponse<String> still = request("GET", server.port(), "/api/status", OLD_TOKEN);
            assertEquals(200, still.statusCode());
        } finally {
            server.stop();
        }
    }

    private HttpResponse<String> request(String method, int port, String path, String auth)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + path));
        if (auth != null) {
            builder.header("Authorization", "Bearer " + auth);
        }
        builder.header("Content-Type", "application/json");
        if ("POST".equals(method)) {
            builder.POST(HttpRequest.BodyPublishers.ofString("{}"));
        } else {
            builder.GET();
        }
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
