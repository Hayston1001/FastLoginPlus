/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.hayston1001.fastloginplus.shared.message.PlayerLanguages;
import com.google.gson.JsonParser;

/**
 * Regression tests for the JDK HttpServer layer: static assets, exact route
 * matching, CORS preflight, the request body limit and the bounded worker
 * pool.
 */
class WebServerHttpLayerTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";

    private WebServer server;
    private HttpClient client;
    private String baseUri;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void servesCustomPackFromLanguageDirectory(@TempDir Path root) throws Exception {
        Path folder = Files.createDirectories(root.resolve("lang/webui"));
        Files.writeString(root.resolve("webui_fr.json"), "{}");
        String custom = "{\"title\":\"Bonjour\"}";
        Files.writeString(folder.resolve("webui_fr.json"), custom);
        start(new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                mock(SQLStorage.class), null, "test", root), List.of());
        assertEquals(custom, get("/api/lang/fr", null).body());
        assertEquals(200, get("/api/lang/en", null).statusCode());
    }

    private void start(List<String> corsOrigins) {
        start(new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                mock(SQLStorage.class), null, "test", null), corsOrigins);
    }

    private void start(WebServer webServer, List<String> corsOrigins) {
        server = webServer;
        server.start("127.0.0.1", 0, TOKEN, corsOrigins);
        baseUri = "http://127.0.0.1:" + server.port();
        client = HttpClient.newHttpClient();
    }

    private HttpResponse<String> get(String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUri + path)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    // ---- static panel assets ---------------------------------------------

    @Test
    void panelDiscoversCustomLanguagesWithoutChangingTheDefault(@TempDir Path dir) throws Exception {
        WebServer panel = new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                mock(SQLStorage.class), null, "test", dir);
        panel.setPanelLang("pt_BR");
        start(panel, List.of());
        Path folder = Files.createDirectories(dir.resolve("lang/webui"));
        Files.writeString(folder.resolve("webui_zh.json"), "{\"login.title\":\"Local\"}");
        Files.writeString(folder.resolve("webui_ignore.json.corrupt"), "{}");
        Files.writeString(folder.resolve("webui_invalid.code.json"), "{}");
        Files.createDirectory(folder.resolve("webui_folder.json"));
        assertEquals(PlayerLanguages.BUILT_IN, panelLanguages());
        assertTrue(get("/api/lang/zh", null).body().contains("Local"));
        assertEquals(200, get("/api/lang/en", null).statusCode());
        assertEquals(400, get("/api/lang/invalid.code", null).statusCode());
        Path custom = Files.writeString(folder.resolve("webui_it_IT.json"), "{\"login.login\":\"Accedi\"}");
        assertTrue(panelLanguages().contains("it_IT"));
        assertEquals(Files.readString(custom), get("/api/lang/it_IT", null).body());
        Files.delete(custom);
        assertEquals(PlayerLanguages.BUILT_IN, panelLanguages());
        assertEquals(404, get("/api/lang/it_IT", null).statusCode());
    }

    private List<String> panelLanguages() throws Exception {
        HttpResponse<String> response = get("/api/lang", null);
        assertEquals(200, response.statusCode());
        var metadata = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("pt_BR", metadata.get("default").getAsString());
        return metadata.getAsJsonArray("available").asList().stream().map(item -> item.getAsString()).toList();
    }

    @Test
    void rootServesThePanelIndexWithSecurityHeaders() throws Exception {
        start(List.of());

        HttpResponse<String> response = get("/", null);

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/html"),
                "index must be served as HTML");
        assertTrue(response.body().contains("FastLoginPlus"), "unexpected index body");
        assertEquals("nosniff",
                response.headers().firstValue("X-Content-Type-Options").orElse(null));
        assertEquals("DENY", response.headers().firstValue("X-Frame-Options").orElse(null));
        assertTrue(response.headers().firstValue("Content-Security-Policy").isPresent());
    }

    @Test
    void staticAssetsKeepTheirContentTypes() throws Exception {
        start(List.of());

        assertTrue(get("/dashboard.js", null).headers().firstValue("Content-Type")
                .orElse("").startsWith("text/javascript"));
        assertTrue(get("/style.css", null).headers().firstValue("Content-Type")
                .orElse("").startsWith("text/css"));
        assertEquals("image/svg+xml", get("/fastloginplus-logo.svg", null).headers()
                .firstValue("Content-Type").orElse(null));
        assertEquals("image/png", get("/fastloginplus-logo-32.png", null).headers()
                .firstValue("Content-Type").orElse(null));
    }

    @Test
    void headRequestsReturnHeadersWithoutABody() throws Exception {
        start(List.of());

        HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                        URI.create(baseUri + "/")).method("HEAD",
                        HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().isEmpty(), "a HEAD response must not carry a body");
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
    }

    @Test
    void missingAssetsAndTraversalAttemptsAre404() throws Exception {
        start(List.of());

        assertEquals(404, get("/missing.js", null).statusCode());
        // the language files live at the JAR root, not under /web
        assertEquals(404, get("/webui_en.json", null).statusCode());
        // an encoded slash must not escape the /web resource root
        assertEquals(404, get("/..%2Fbuild.gradle", null).statusCode());
    }

    // ---- exact routing ---------------------------------------------------

    @Test
    void wrongMethodIs405AndUnknownPathIs404() throws Exception {
        start(List.of());

        HttpResponse<String> wrongMethod = client.send(HttpRequest.newBuilder(
                        URI.create(baseUri + "/api/players"))
                .method("PATCH", HttpRequest.BodyPublishers.noBody())
                .header("Authorization", "Bearer " + TOKEN)
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, wrongMethod.statusCode());
        assertTrue(wrongMethod.headers().firstValue("Allow").orElse("").contains("GET"));

        assertEquals(404, get("/api/unknown", "Bearer " + TOKEN).statusCode());
    }

    // ---- CORS preflight --------------------------------------------------

    @Test
    void corsPreflightOnlyAnswersWhitelistedOrigins() throws Exception {
        start(List.of("http://allowed.example"));

        HttpResponse<String> allowed = client.send(HttpRequest.newBuilder(
                        URI.create(baseUri + "/api/players"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://allowed.example")
                .header("Access-Control-Request-Method", "GET")
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(204, allowed.statusCode());
        assertEquals("http://allowed.example",
                allowed.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        HttpResponse<String> evil = client.send(HttpRequest.newBuilder(
                        URI.create(baseUri + "/api/players"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://evil.example")
                .header("Access-Control-Request-Method", "GET")
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, evil.statusCode());
        assertFalse(evil.headers().firstValue("Access-Control-Allow-Origin").isPresent());

        server.stop();
        start(List.of());
        HttpResponse<String> noCors = client.send(HttpRequest.newBuilder(
                        URI.create(baseUri + "/api/players"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://allowed.example")
                .header("Access-Control-Request-Method", "GET")
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, noCors.statusCode(),
                "without a whitelist there is no preflight handling");
    }

    // ---- JSON response shape ---------------------------------------------

    @Test
    void playerListJsonKeepsFieldNamesExplicitNullsAndIsoInstants() throws Exception {
        SQLStorage storage = mock(SQLStorage.class);
        when(storage.loadAllProfiles(anyInt(), anyInt())).thenReturn(List.of(
                new StoredProfile(1L, null, "Alice", false, FloodgateState.FALSE,
                        "203.0.113.7", Instant.parse("2026-01-02T03:04:05Z"))));
        when(storage.countProfiles(any())).thenReturn(1);

        start(new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                storage, null, "test", null), List.of());
        HttpResponse<String> response = get("/api/players", "Bearer " + TOKEN);

        assertEquals(200, response.statusCode());
        String body = response.body();
        assertTrue(body.contains("\"name\":\"Alice\""), body);
        assertTrue(body.contains("\"id\":null"), "null fields must stay explicit: " + body);
        assertTrue(body.contains("\"displayUuid\":\""), body);
        assertTrue(body.contains("\"premium\":false"), body);
        assertTrue(body.contains("\"floodgate\":\"FALSE\""), body);
        assertTrue(body.contains("\"lastIp\":\"203.0.113.7\""), body);
        assertTrue(body.contains("\"lastLogin\":\"2026-01-02T03:04:05Z\""),
                "Instant must be an ISO-8601 string: " + body);
    }

    @Test
    void onlineListJsonKeepsThePropertyNames() throws Exception {
        SQLStorage storage = mock(SQLStorage.class);
        when(storage.findProfileByName("Alice")).thenReturn(new StoredProfile(1L,
                UUID.randomUUID(), "Alice", true, FloodgateState.FALSE,
                "203.0.113.7", Instant.parse("2026-01-02T03:04:05Z")));

        WebServer webServer = new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                storage, null, "test", null);
        webServer.setOnlinePlayersSupplier(() -> List.of("Alice"));
        start(webServer, List.of());

        HttpResponse<String> response = get("/api/online", "Bearer " + TOKEN);

        assertEquals(200, response.statusCode());
        String body = response.body();
        assertTrue(body.contains("\"name\":\"Alice\""), body);
        assertTrue(body.contains("\"uuid\":\""), body);
        assertTrue(body.contains("\"type\":\"premium\""), body);
        assertTrue(body.contains("\"lastIp\":\"203.0.113.7\""), body);
        assertTrue(body.contains("\"lastLogin\":\"2026-01-02T03:04:05Z\""), body);
    }

    // ---- request limits --------------------------------------------------

    @Test
    void oversizedRequestBodyIsRejectedWith413() throws Exception {
        start(List.of());

        String body = "x".repeat(WebServer.MAX_REQUEST_BODY_BYTES + 1);
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                        URI.create(baseUri + "/api/antibot/ban"))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());

        assertEquals(413, response.statusCode());
    }

    @Test
    void waitingToggleDoesNotStarveOtherRequests() throws Exception {
        SQLStorage storage = mock(SQLStorage.class);
        when(storage.findProfileByName("Alice")).thenReturn(new StoredProfile(1L,
                UUID.randomUUID(), "Alice", false, FloodgateState.FALSE,
                "203.0.113.7", Instant.now()));
        when(storage.getDatabaseType()).thenReturn("sqlite");

        CompletableFuture<PremiumToggleResult> pending = new CompletableFuture<>();
        CountDownLatch toggleStarted = new CountDownLatch(1);

        server = new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                storage, null, "test", null);
        server.setToggleConfirmWaitMs(3000);
        server.setPremiumToggleListener((name, premium) -> {
            toggleStarted.countDown();
            return pending;
        });
        server.start("127.0.0.1", 0, TOKEN);
        baseUri = "http://127.0.0.1:" + server.port();
        client = HttpClient.newHttpClient();

        CompletableFuture<HttpResponse<String>> toggle = client.sendAsync(HttpRequest.newBuilder(
                        URI.create(baseUri + "/api/players/Alice/premium"))
                .header("Authorization", "Bearer " + TOKEN)
                .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(toggleStarted.await(2, TimeUnit.SECONDS), "the toggle request must reach the listener");

        long begin = System.nanoTime();
        HttpResponse<String> status = get("/api/status", "Bearer " + TOKEN);
        long elapsedMs = Duration.ofNanos(System.nanoTime() - begin).toMillis();

        assertEquals(200, status.statusCode());
        assertTrue(elapsedMs < 2000,
                "a waiting toggle must not block other requests (took " + elapsedMs + " ms)");

        pending.complete(PremiumToggleResult.noop());
        assertEquals(200, toggle.get(5, TimeUnit.SECONDS).statusCode());
    }

    @Test
    void fourPendingTogglesDoNotStarveOtherRequests() throws Exception {
        SQLStorage storage = mock(SQLStorage.class);
        when(storage.findProfileByName(anyString())).thenAnswer(invocation -> new StoredProfile(1L,
                UUID.randomUUID(), invocation.getArgument(0), false, FloodgateState.FALSE,
                "203.0.113.7", Instant.now()));
        when(storage.getDatabaseType()).thenReturn("sqlite");

        List<CompletableFuture<PremiumToggleResult>> pending = new java.util.ArrayList<>();
        CountDownLatch allStarted = new CountDownLatch(4);
        server = new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                storage, null, "test", null);
        server.setToggleConfirmWaitMs(3000);
        server.setPremiumToggleListener((name, premium) -> {
            CompletableFuture<PremiumToggleResult> future = new CompletableFuture<>();
            synchronized (pending) {
                pending.add(future);
            }
            allStarted.countDown();
            return future;
        });
        server.start("127.0.0.1", 0, TOKEN);
        baseUri = "http://127.0.0.1:" + server.port();
        client = HttpClient.newHttpClient();

        List<CompletableFuture<HttpResponse<String>>> toggles = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            toggles.add(client.sendAsync(HttpRequest.newBuilder(
                            URI.create(baseUri + "/api/players/Player" + i + "/premium"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(), HttpResponse.BodyHandlers.ofString()));
        }
        assertTrue(allStarted.await(2, TimeUnit.SECONDS), "all four toggles must reach the listener");

        long begin = System.nanoTime();
        HttpResponse<String> status = get("/api/status", "Bearer " + TOKEN);
        long elapsedMs = Duration.ofNanos(System.nanoTime() - begin).toMillis();
        assertEquals(200, status.statusCode());
        assertTrue(elapsedMs < 2000,
                "pending toggles must not occupy the request workers (took " + elapsedMs + " ms)");

        synchronized (pending) {
            for (CompletableFuture<PremiumToggleResult> future : pending) {
                future.complete(PremiumToggleResult.noop());
            }
        }
        for (CompletableFuture<HttpResponse<String>> toggle : toggles) {
            assertEquals(200, toggle.get(5, TimeUnit.SECONDS).statusCode());
        }
    }

    // ---- failed bind -----------------------------------------------------

    @Test
    void failedBindIsReportedAndThePortStaysUsable() throws Exception {
        WebServer first = new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                mock(SQLStorage.class), null, "test", null);
        first.start("127.0.0.1", 0, TOKEN);
        int port = first.port();
        try {
            WebServer second = new WebServer(LoggerFactory.getLogger("WebServerHttpLayerTest"),
                    mock(SQLStorage.class), null, "test", null);
            assertThrows(IllegalStateException.class,
                    () -> second.start("127.0.0.1", port, TOKEN),
                    "a taken port must fail loudly");

            first.stop();
            second.start("127.0.0.1", port, TOKEN);
            assertEquals(port, second.port());
            second.stop();
        } finally {
            first.stop();
        }
    }

    // ---- authentication happens before the request body is read ----------

    @Test
    void incompleteUnauthenticatedBodyStillGetsTheRejection() throws Exception {
        start(List.of());
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(("POST /api/antibot/ban HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "Content-Length: 1000\r\n"
                    + "Content-Type: application/json\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();

            // The body is never sent. The 401 must arrive anyway: the token
            // check runs before any body read, so a slow sender cannot make
            // the handler wait for it.
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            assertTrue(statusLine != null && statusLine.startsWith("HTTP/1.1 401"),
                    "expected an immediate 401, got: " + statusLine);
        }
    }

    // ---- the worker queue is bounded -------------------------------------

    @Test
    void workerPoolShedsLoadWhenTheQueueIsFull() throws Exception {
        ThreadPoolExecutor executor = WebServer.newExecutor();
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < WebServer.MAX_QUEUED_REQUESTS + 4; i++) {
                executor.execute(() -> {
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }

            assertEquals(WebServer.MAX_QUEUED_REQUESTS, executor.getQueue().size());
            assertTrue(executor.getQueue() instanceof ArrayBlockingQueue);
            assertThrows(RejectedExecutionException.class,
                    () -> executor.execute(() -> { }),
                    "a full queue must reject instead of growing");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
