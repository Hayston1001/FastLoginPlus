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
 * Blank web.host fallback regression test.
 *
 * <p>The config comment claimed {@code web.host: ''} binds to all interfaces,
 * but the JDK resolves an empty hostname to the loopback address — it is
 * silently identical to the default {@code 127.0.0.1}. A blank value must
 * therefore start the panel normally (falling back to the default local
 * binding) instead of failing or behaving like a wildcard bind.</p>
 */
class WebServerBlankHostTest {

    private static final String TOKEN = "unit-test-token-0123456789abcdef";

    @Test
    void blankHostStartsPanelOnTheLocalDefault() throws Exception {
        WebServer server = new WebServer(LoggerFactory.getLogger("WebServerBlankHostTest"),
                mock(SQLStorage.class), null, "test", null);

        server.start("", 0, TOKEN);
        int port = server.port();

        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/players"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        server.stop();

        org.junit.jupiter.api.Assertions.assertEquals(401, response.statusCode(),
                "a blank web.host must fall back to the default local binding and serve there");
    }
}
