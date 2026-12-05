/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Regression guard for the production web assets: the removed demo/mock path
 * and the demo login hint must not reappear, and both language packs must
 * carry the version marker.
 */
class WebAssetsTest {

    @Test
    void productionScriptsContainNoDemoOrMockPath() throws IOException {
        String login = read("/web/login.js");
        String dashboard = read("/web/dashboard.js");
        String all = login + dashboard;

        assertFalse(all.contains("DEMO_TOKEN"), "demo token constant must be gone");
        assertFalse(all.contains("mockApi"), "frontend mock API must be gone");
        assertFalse(all.contains("mockData"), "frontend mock data must be gone");
        assertFalse(all.contains("flp-demo"), "demo storage marker must be gone");
        assertFalse(read("/web/index.html").contains("login.hint"),
                "the demo hint element/key must be gone");
    }

    @Test
    void enterSubmitDoesNotClearTheLoginError() throws IOException {
        String login = read("/web/login.js");

        Matcher keydown = Pattern.compile(
                "tokenInput\\.addEventListener\\('keydown',\\s*\\(e\\)\\s*=>\\s*\\{(.*?)\\}\\);",
                Pattern.DOTALL).matcher(login);
        assertTrue(keydown.find(), "login.js must keep a keydown handler");
        assertFalse(keydown.group(1).contains("loginError.textContent"),
                "the Enter/keydown handler must not clear the login error");

        assertTrue(Pattern.compile(
                "tokenInput\\.addEventListener\\('input',\\s*\\(\\)\\s*=>\\s*\\{[^}]*"
                        + "loginError\\.textContent\\s*=\\s*''",
                Pattern.DOTALL).matcher(login).find(),
                "editing the token input must clear the previous error");
    }

    @Test
    void languagePacksAreVersionedAndEqualInKeys() throws IOException {
        JsonObject en = readJson("/webui_en.json");
        JsonObject zh = readJson("/webui_zh.json");

        assertEquals(1, en.get("_webui-version").getAsInt());
        assertEquals(1, zh.get("_webui-version").getAsInt());
        assertEquals(en.keySet(), zh.keySet(), "both packs must expose the same keys");
        assertFalse(en.has("login.hint"), "the demo login hint key must be gone");
        assertFalse(zh.has("login.hint"), "the demo login hint key must be gone");
    }

    private String read(String resource) throws IOException {
        try (InputStream stream = getClass().getResourceAsStream(resource)) {
            assertNotNull(stream, "missing resource " + resource);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private JsonObject readJson(String resource) throws IOException {
        return JsonParser.parseString(read(resource)).getAsJsonObject();
    }
}
