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

import com.github.games647.fastlogin.core.shared.WebUiLanguageUpdater;
import com.github.hayston1001.fastloginplus.shared.message.PlayerLanguages;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Regression guard for the production web assets: the removed demo/mock path
 * and the demo login hint must not reappear, and all language packs must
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
    void antiBotModerationConfirmsBeforeMutatingAndShowsProvenance() throws IOException {
        String dashboard = read("/web/dashboard.js");

        // Both mutating flows must ask for confirmation before calling the API
        assertTrue(Pattern.compile(
                "banBtn\\.addEventListener\\('click',[\\s\\S]*?showConfirm\\([\\s\\S]*?api\\('/antibot/ban'",
                Pattern.DOTALL).matcher(dashboard).find(),
                "the ban flow must confirm before issuing the request");

        assertTrue(Pattern.compile(
                "btn-unban[\\s\\S]*?showConfirm\\([\\s\\S]*?/antibot/ban/",
                Pattern.DOTALL).matcher(dashboard).find(),
                "the unban flow must confirm before issuing the request");

        // The ban list must show where each ban came from and why
        assertTrue(dashboard.contains("antibot.bans.col.reason"), "the reason column must be rendered");
        assertTrue(dashboard.contains("antibot.bans.col.source"), "the source column must be rendered");
    }

    @Test
    void tokenRotationConfirmsAndShowsTheTokenOnce() throws IOException {
        String dashboard = read("/web/dashboard.js");

        assertTrue(Pattern.compile(
                "rotateTokenBtn\\.addEventListener\\('click',[\\s\\S]*?showConfirm\\([\\s\\S]*?/token/rotate'",
                Pattern.DOTALL).matcher(dashboard).find(),
                "the rotation must confirm before issuing the request");

        assertTrue(dashboard.contains("localStorage.setItem('flp-token', token)"),
                "the rotating tab must adopt the new token");
        assertTrue(read("/web/dashboard.html").contains("rotate.warning"),
                "the one-time display warning must be part of the flow");
    }

    @Test
    void languagePacksAreVersionedAndEqualInKeys() throws IOException {
        JsonObject en = readJson("/webui_en.json");
        Pattern placeholder = Pattern.compile("\\{[^{}]+}");
        assertFalse(en.has("login.hint"), "the demo login hint key must be gone");
        for (String code : PlayerLanguages.BUILT_IN) {
            JsonObject pack = readJson("/webui_" + code + ".json");
            assertEquals(en.keySet(), pack.keySet(), code);
            assertEquals(WebUiLanguageUpdater.BUNDLED_VERSION, pack.get("_webui-version").getAsInt(), code);
            for (String key : en.keySet()) {
                if (key.equals("_webui-version")) {
                    continue;
                }
                String value = pack.get(key).getAsString();
                assertFalse(value.isBlank(), code + ":" + key);
                assertEquals(placeholder.matcher(en.get(key).getAsString()).results()
                                .map(match -> match.group()).sorted().toList(),
                        placeholder.matcher(value).results().map(match -> match.group()).sorted().toList(),
                        code + ":" + key);
            }
        }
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
