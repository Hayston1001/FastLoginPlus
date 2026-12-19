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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;

/**
 * Shutdown regression tests: stop() waits for workers that are stuck in
 * non-interruptible storage calls and finishes deferred toggle responses.
 */
class WebServerShutdownTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";

    @Test
    void stopWaitsForNonInterruptibleWorkerBeforeReturning() throws Exception {
        SQLStorage storage = mock(SQLStorage.class);
        when(storage.loadAllProfiles(anyInt(), anyInt())).thenReturn(List.of());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean sawInterrupt = new AtomicBoolean();
        when(storage.countProfiles(any())).thenAnswer(invocation -> {
            started.countDown();
            boolean interrupted = false;
            while (release.getCount() > 0) {
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                sawInterrupt.set(true);
            }
            return 0;
        });

        WebServer server = new WebServer(LoggerFactory.getLogger("WebServerShutdownTest"),
                storage, null, "test", null);
        server.start("127.0.0.1", 0, TOKEN);
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.port() + "/api/players"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .GET().build();
            CompletableFuture<HttpResponse<String>> pending =
                    client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            assertTrue(started.await(2, TimeUnit.SECONDS), "request must reach storage");

            Thread stopper = new Thread(server::stop, "web-stop-test");
            stopper.start();
            stopper.join(2300);
            assertTrue(stopper.isAlive(),
                    "stop() must keep waiting for a worker stuck in a non-interruptible storage call");

            release.countDown();
            stopper.join(5000);
            assertFalse(stopper.isAlive(), "stop() must return once the worker finishes");
            assertTrue(sawInterrupt.get(), "shutdown must interrupt workers");
            try {
                pending.get(5, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // stop() may abort the connection after the worker returns.
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    void stopFinishesPendingDeferredToggleResponse() throws Exception {
        SQLStorage storage = mock(SQLStorage.class);
        when(storage.findProfileByName("Alice")).thenReturn(new StoredProfile(1L,
                UUID.randomUUID(), "Alice", false, FloodgateState.FALSE,
                "203.0.113.7", Instant.now()));
        CountDownLatch toggleStarted = new CountDownLatch(1);
        WebServer server = new WebServer(LoggerFactory.getLogger("WebServerShutdownTest"),
                storage, null, "test", null);
        server.setToggleConfirmWaitMs(3000);
        server.setPremiumToggleListener((name, premium) -> {
            toggleStarted.countDown();
            return new CompletableFuture<PremiumToggleResult>();
        });
        server.start("127.0.0.1", 0, TOKEN);

        HttpClient client = HttpClient.newHttpClient();
        CompletableFuture<HttpResponse<String>> pending = client.sendAsync(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port()
                                + "/api/players/Alice/premium"))
                        .header("Authorization", "Bearer " + TOKEN)
                        .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(toggleStarted.await(2, TimeUnit.SECONDS), "toggle must reach the listener");

        server.stop();

        HttpResponse<String> response = pending.get(5, TimeUnit.SECONDS);
        assertEquals(503, response.statusCode(), response.body());
        assertTrue(response.body().contains("Web panel stopped"), response.body());
    }
}
