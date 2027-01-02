/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Kick;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Reason;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;

/**
 * HTTP-level tests for the toggle result contract and strict player lookups.
 */
class WebServerPlayerApiTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";

    private SQLStorage storage;
    private WebServer server;
    private HttpClient client;
    private String baseUri;
    private final List<String> entries = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        storage = mock(SQLStorage.class);
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private StoredProfile alice() {
        return new StoredProfile(1L, UUID.randomUUID(), "Alice", false,
                FloodgateState.FALSE, "203.0.113.7", Instant.now());
    }

    private void startServer(PremiumToggleListener listener) {
        server = new WebServer(LoggerFactory.getLogger("WebServerPlayerApiTest"),
                storage, null, "test", null);
        server.setToggleConfirmWaitMs(50);
        server.setAuditSink(entries::add);
        if (listener != null) {
            server.setPremiumToggleListener(listener);
        }
        server.start("127.0.0.1", 0, TOKEN);
        baseUri = "http://127.0.0.1:" + server.port();
    }

    private HttpResponse<String> request(String method, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUri + path))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void runLockInMock() {
        when(storage.withNameLock(anyString(),
                org.mockito.ArgumentMatchers.<java.util.function.Supplier<Object>>any()))
                .thenAnswer(invocation -> {
                    java.util.function.Supplier<?> supplier = invocation.getArgument(1);
                    return supplier.get();
                });
    }

    @Test
    void successIsConfirmedWithKickState() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.success(Kick.SCHEDULED)));

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"state\":\"success\""), response.body());
        assertTrue(response.body().contains("\"success\":true"), response.body());
        assertTrue(response.body().contains("\"kick\":\"scheduled\""), response.body());
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).contains("Alice to premium: SUCCESS (kick=scheduled)"));
        assertTrue(entries.get(0).contains("source=127.0.0.1"));
        assertTrue(!response.body().contains("\"async\""), "async field must be gone");
    }

    @Test
    void noopIsReportedAsNoChange() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.noop()));

        HttpResponse<String> response = request("PUT", "/api/players/Alice/cracked");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"state\":\"noop\""), response.body());
        assertTrue(entries.get(0).contains("Alice to cracked: NOOP"));
        assertTrue(response.body().contains("\"kick\":\"not-applicable\""), response.body());
    }

    @Test
    void saveFailureIsReportedAs500() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.failed(Reason.SAVE_FAILED)));

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(500, response.statusCode());
        assertTrue(response.body().contains("\"state\":\"failed\""), response.body());
        assertTrue(response.body().contains("\"reason\":\"save-failed\""), response.body());
        assertTrue(response.body().contains("error"), response.body());
    }

    @Test
    void storageFailureIsReportedAs503() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE)));

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("\"reason\":\"storage-unavailable\""), response.body());
    }

    @Test
    void unfinishedFutureIsPendingNotSuccess() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        CompletableFuture<PremiumToggleResult> future = new CompletableFuture<>();
        startServer((name, premium) -> future);

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(202, response.statusCode());
        assertTrue(response.body().contains("\"state\":\"pending\""), response.body());
        assertTrue(response.body().contains("\"success\":false"), response.body());
        assertTrue(response.body().contains("\"reason\":\"confirmation-timeout\""), response.body());
        assertTrue(response.body().contains("\"retryable\":true"), response.body());
        assertEquals("2", response.headers().firstValue("Retry-After").orElse(null));
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).contains("PENDING (reason=confirmation-timeout)"));
        future.complete(PremiumToggleResult.success(Kick.SCHEDULED));
        assertEquals(2, entries.size());
        assertTrue(entries.get(1).contains("SUCCESS (kick=scheduled)"));
    }

    @Test
    void lateFailureAfterShutdownIsStillRecorded() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        CompletableFuture<PremiumToggleResult> future = new CompletableFuture<>();
        startServer((name, premium) -> future);
        assertEquals(202, request("PUT", "/api/players/Alice/cracked").statusCode());
        server.stop();
        future.completeExceptionally(new IllegalStateException("private detail"));
        assertEquals(2, entries.size());
        assertTrue(entries.get(1).contains("Alice to cracked: FAILED"));
        assertTrue(!entries.get(1).contains("private detail"));
    }

    @Test
    void repeatedToggleFailuresShareSummaryAcrossRequests() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.failed(Reason.SAVE_FAILED)));
        for (int i = 0; i < 4; i++) {
            assertEquals(500, request("PUT", "/api/players/Alice/premium").statusCode());
        }
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).contains("FAILED (reason=save-failed)"));
        server.stop();
        assertEquals(2, entries.size());
        assertTrue(entries.get(1).contains("3 more times"));
    }

    @Test
    void listenerThrowingSynchronouslyIsInternalError() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> {
            throw new IllegalStateException("boom");
        });

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(500, response.statusCode());
        assertTrue(response.body().contains("\"reason\":\"internal\""), response.body());
    }

    @Test
    void futureFailingWithStorageExceptionIs503() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> {
            CompletableFuture<PremiumToggleResult> failed = new CompletableFuture<>();
            failed.completeExceptionally(new StorageUnavailableException("down", null));
            return failed;
        });

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("\"reason\":\"storage-unavailable\""), response.body());
    }

    @Test
    void repeatedRequestGetsNoopAfterSuccess() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        AtomicInteger calls = new AtomicInteger();
        startServer((name, premium) -> CompletableFuture.completedFuture(
                calls.getAndIncrement() == 0
                        ? PremiumToggleResult.success(Kick.NOT_ONLINE)
                        : PremiumToggleResult.noop()));

        HttpResponse<String> first = request("PUT", "/api/players/Alice/premium");
        HttpResponse<String> second = request("PUT", "/api/players/Alice/premium");

        assertEquals(200, first.statusCode());
        assertTrue(first.body().contains("\"state\":\"success\""), first.body());
        assertEquals(200, second.statusCode());
        assertTrue(second.body().contains("\"state\":\"noop\""), second.body());
    }

    @Test
    void pathNameIsTrimmedBeforeLookup() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.noop()));

        HttpResponse<String> response = request("PUT", "/api/players/%20Alice%20/premium");

        assertEquals(200, response.statusCode());
        verify(storage).findProfileByName("Alice");
    }

    @Test
    void blankNameIsRejectedWith400() throws Exception {
        startServer(null);

        HttpResponse<String> response = request("GET", "/api/players/%20%20");

        assertEquals(400, response.statusCode());
        verify(storage, never()).findProfileByName(anyString());
    }

    @Test
    void overlongNameIsRejectedWith400() throws Exception {
        startServer(null);
        String longName = "a".repeat(SQLStorage.NAME_COLUMN_LENGTH + 1);

        HttpResponse<String> response = request("GET", "/api/players/" + longName);

        assertEquals(400, response.statusCode());
        verify(storage, never()).findProfileByName(anyString());
    }

    @Test
    void getLookupFailureIs503() throws Exception {
        when(storage.findProfileByName(anyString()))
                .thenThrow(new StorageUnavailableException("down", null));
        startServer(null);

        HttpResponse<String> response = request("GET", "/api/players/Alice");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("storage unavailable"), response.body());
    }

    @Test
    void putLookupFailureIs503() throws Exception {
        when(storage.findProfileByName(anyString()))
                .thenThrow(new StorageUnavailableException("down", null));
        startServer((name, premium) -> CompletableFuture.completedFuture(
                PremiumToggleResult.success(Kick.SCHEDULED)));

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("\"reason\":\"storage-unavailable\""), response.body());
    }

    @Test
    void deleteLookupFailureIs503() throws Exception {
        when(storage.findProfileByName(anyString()))
                .thenThrow(new StorageUnavailableException("down", null));
        runLockInMock();
        startServer(null);

        HttpResponse<String> response = request("DELETE", "/api/players/Alice");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("storage unavailable"), response.body());
    }

    @Test
    void deleteDatabaseFailureIs503() throws Exception {
        when(storage.findProfileByName("Alice")).thenReturn(alice());
        when(storage.deleteProfile("Alice"))
                .thenThrow(new StorageUnavailableException("down", null));
        runLockInMock();
        startServer(null);

        HttpResponse<String> response = request("DELETE", "/api/players/Alice");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("storage unavailable"), response.body());
    }

    @Test
    void statusReportsTheConfiguredOnlineScope() throws Exception {
        startServer(null);

        HttpResponse<String> serverScope = request("GET", "/api/status");
        assertEquals(200, serverScope.statusCode());
        assertTrue(serverScope.body().contains("\"scope\":\"server\""), serverScope.body());

        server.setOnlineScope("proxy");
        HttpResponse<String> proxyScope = request("GET", "/api/status");
        assertEquals(200, proxyScope.statusCode());
        assertTrue(proxyScope.body().contains("\"scope\":\"proxy\""), proxyScope.body());
    }

    @Test
    void listWithoutStorageIs503() throws Exception {
        storage = null;
        startServer(null);

        HttpResponse<String> response = request("GET", "/api/players");

        assertEquals(503, response.statusCode());
    }

    @Test
    void putWithoutStorageOrListenerIs503() throws Exception {
        storage = null;
        startServer(null);

        HttpResponse<String> response = request("PUT", "/api/players/Alice/premium");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("\"reason\":\"no-storage\""), response.body());
    }

    @Test
    void toggleUnknownPlayerWithListenerReturns404AndNeverCallsListener() throws Exception {
        when(storage.findProfileByName("Ghost")).thenReturn(null);
        AtomicInteger calls = new AtomicInteger();
        startServer((name, premium) -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(PremiumToggleResult.noop());
        });

        HttpResponse<String> response = request("PUT", "/api/players/Ghost/premium");

        assertEquals(404, response.statusCode(), response.body());
        assertEquals(0, calls.get(), "unknown players must never reach the platform toggle");
    }

    @Test
    void deleteFiresToggleEventListenerAndAudit() throws Exception {
        StoredProfile alice = alice();
        when(storage.findProfileByName("Alice")).thenReturn(alice);
        when(storage.deleteProfile("Alice")).thenReturn(true);
        runLockInMock();
        List<String> audits = new CopyOnWriteArrayList<>();
        AtomicReference<StoredProfile> notified = new AtomicReference<>();
        server = new WebServer(LoggerFactory.getLogger("WebServerPlayerApiTest"),
                storage, null, "test", null);
        server.setAuditSink(audits::add);
        server.setPremiumDeleteListener(notified::set);
        server.start("127.0.0.1", 0, TOKEN);
        baseUri = "http://127.0.0.1:" + server.port();

        HttpResponse<String> response = request("DELETE", "/api/players/Alice");

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"success\":true"), response.body());
        assertSame(alice, notified.get(), "delete listener must receive the deleted profile");
        assertEquals(1, audits.size(), "delete must write one audit entry");
        assertTrue(audits.get(0).contains("Alice"), audits.get(0));
    }

    @Test
    void deleteIsRefusedWhilePremiumToggleIsPending() throws Exception {
        StoredProfile alice = alice();
        when(storage.findProfileByName("Alice")).thenReturn(alice);
        when(storage.deleteProfile("Alice")).thenReturn(true);
        runLockInMock();
        CompletableFuture<PremiumToggleResult> pending = new CompletableFuture<>();
        CountDownLatch toggleStarted = new CountDownLatch(1);
        server = new WebServer(LoggerFactory.getLogger("WebServerPlayerApiTest"),
                storage, null, "test", null);
        server.setToggleConfirmWaitMs(3000);
        server.setPremiumToggleListener((name, premium) -> {
            toggleStarted.countDown();
            return pending;
        });
        server.start("127.0.0.1", 0, TOKEN);
        baseUri = "http://127.0.0.1:" + server.port();

        CompletableFuture<HttpResponse<String>> toggle = client.sendAsync(
                HttpRequest.newBuilder(URI.create(baseUri + "/api/players/Alice/premium"))
                        .header("Authorization", "Bearer " + TOKEN)
                        .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(toggleStarted.await(2, TimeUnit.SECONDS), "toggle must reach the listener");

        HttpResponse<String> refused = request("DELETE", "/api/players/Alice");
        assertEquals(409, refused.statusCode(), refused.body());
        verify(storage, never()).deleteProfile("Alice");

        pending.complete(PremiumToggleResult.noop());
        assertEquals(200, toggle.get(5, TimeUnit.SECONDS).statusCode());

        HttpResponse<String> deleted = request("DELETE", "/api/players/Alice");
        assertEquals(200, deleted.statusCode(), deleted.body());
        verify(storage).deleteProfile("Alice");
    }
}
