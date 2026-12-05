/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.mockito.Mockito.mock;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.storage.SQLStorage;

/**
 * Lifecycle regression test for the web panel restart semantics.
 *
 * <p>The platform integrations (Bukkit /reload, BungeeCord and Velocity
 * restarts) now stop the panel on disable and start it again on enable.
 * Cross-process behaviour cannot be tested in-JVM, but the underlying
 * contract is: after {@link WebServer#stop()} released the port, a fresh
 * {@link WebServer#start(String, int, String)} must be able to bind the
 * same port again.</p>
 */
class WebServerRestartTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";

    @Test
    void startAfterStopCanBindTheSamePortAgain() throws Exception {
        WebServer server = new WebServer(LoggerFactory.getLogger("WebServerRestartTest"),
                mock(SQLStorage.class), null, "test", null);

        // random port first, then rebind exactly the port the first run held
        server.start("127.0.0.1", 0, TOKEN);
        int firstPort = server.port();
        server.stop();

        server.start("127.0.0.1", firstPort, TOKEN);
        int reboundPort = server.port();
        server.stop();

        org.junit.jupiter.api.Assertions.assertEquals(firstPort, reboundPort,
                "second start must bind the same port the first run held");
    }

    @Test
    void stoppedServerRejectsFurtherRequests() throws Exception {
        WebServer server = new WebServer(LoggerFactory.getLogger("WebServerRestartTest"),
                mock(SQLStorage.class), null, "test", null);
        server.start("127.0.0.1", 0, TOKEN);
        int port = server.port();
        server.stop();

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/players")).GET().build();

        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> client.send(request, HttpResponse.BodyHandlers.ofString()),
                "requests to a stopped panel must fail (connection refused)");
    }
}
