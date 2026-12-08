/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for the additive, versioned web panel language pack updater.
 */
class WebUiLanguageUpdaterTest {

    private static final String EN = "webui_en.json";
    private static final String ZH = "webui_zh.json";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    @TempDir
    Path tempDir;

    @Test
    void createsMissingFileFromBundledPack() throws Exception {
        WebUiLanguageUpdater.Result result =
                WebUiLanguageUpdater.update(tempDir, EN, null);

        Path target = tempDir.resolve(EN);
        assertTrue(Files.exists(target));
        assertTrue(result.isRecreated());
        assertEquals(bundled(EN).size() - 1, result.getAdded());
        assertArrayEquals(bundledBytes(EN), Files.readAllBytes(target));
    }

    @Test
    void addsMissingKeysWithoutOverwritingCustomValues() throws Exception {
        JsonObject user = bundled(EN);
        user.addProperty("login.title", "My Custom Title");
        user.remove("msg.loadFailed");
        user.remove("scope.server");
        writeFile(EN, user);

        WebUiLanguageUpdater.Result result =
                WebUiLanguageUpdater.update(tempDir, EN, null);

        assertEquals(2, result.getAdded());
        assertFalse(result.isVersionChanged());
        JsonObject updated = readFile(EN);
        assertEquals("My Custom Title", updated.get("login.title").getAsString());
        assertEquals(bundled(EN).get("msg.loadFailed").getAsString(),
                updated.get("msg.loadFailed").getAsString());
        assertEquals(bundled(EN).get("scope.server").getAsString(),
                updated.get("scope.server").getAsString());
    }

    @Test
    void raisesVersionWithoutDowngradingMissingVersion() throws Exception {
        JsonObject user = bundled(EN);
        user.addProperty("_webui-version", 0);
        writeFile(EN, user);

        WebUiLanguageUpdater.Result result =
                WebUiLanguageUpdater.update(tempDir, EN, null);

        assertEquals(0, result.getAdded());
        assertTrue(result.isVersionChanged());
        assertEquals(WebUiLanguageUpdater.BUNDLED_VERSION,
                readFile(EN).get("_webui-version").getAsInt());
    }

    @Test
    void userVersionAboveBundledIsKept() throws Exception {
        JsonObject user = bundled(EN);
        user.addProperty("_webui-version", 5);
        user.remove("msg.loadFailed");
        writeFile(EN, user);

        WebUiLanguageUpdater.Result result =
                WebUiLanguageUpdater.update(tempDir, EN, null);

        assertEquals(1, result.getAdded());
        assertFalse(result.isVersionChanged());
        JsonObject updated = readFile(EN);
        assertEquals(5, updated.get("_webui-version").getAsInt(),
                "a newer user version must not be downgraded");
        assertNotNull(updated.get("msg.loadFailed"));
    }

    @Test
    void movesCorruptFileAsideAndRecreatesIt() throws Exception {
        Files.write(tempDir.resolve(EN), "{ not valid json".getBytes(StandardCharsets.UTF_8));

        WebUiLanguageUpdater.Result result =
                WebUiLanguageUpdater.update(tempDir, EN, null);

        assertTrue(result.isCorrupt());
        assertTrue(result.isRecreated());
        assertTrue(Files.exists(tempDir.resolve(EN + ".corrupt")));
        assertArrayEquals(bundledBytes(EN), Files.readAllBytes(tempDir.resolve(EN)));
    }

    @Test
    void fillsFromEnglishWhenLocalizedPackLacksTheKey() throws Exception {
        JsonObject localized = new JsonObject();
        localized.addProperty("a", "localized-a");
        JsonObject english = new JsonObject();
        english.addProperty("a", "english-a");
        english.addProperty("b", "english-b");

        Path target = tempDir.resolve("webui_test.json");
        Files.write(target, "{}".getBytes(StandardCharsets.UTF_8));

        WebUiLanguageUpdater.Result result =
                WebUiLanguageUpdater.update(tempDir, "webui_test.json", localized, english, null);

        assertEquals(2, result.getAdded());
        JsonObject updated = readFile("webui_test.json");
        assertEquals("localized-a", updated.get("a").getAsString());
        assertEquals("english-b", updated.get("b").getAsString());
    }

    @Test
    void secondRunIsIdempotentAndKeepsBytes() throws Exception {
        WebUiLanguageUpdater.update(tempDir, ZH, EN);
        byte[] first = Files.readAllBytes(tempDir.resolve(ZH));

        WebUiLanguageUpdater.Result second =
                WebUiLanguageUpdater.update(tempDir, ZH, EN);

        assertEquals(0, second.getAdded());
        assertFalse(second.isVersionChanged());
        assertFalse(second.isRecreated());
        assertArrayEquals(first, Files.readAllBytes(tempDir.resolve(ZH)));
    }

    private JsonObject bundled(String name) throws IOException {
        return JsonParser.parseString(new String(bundledBytes(name), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private byte[] bundledBytes(String name) throws IOException {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(name)) {
            assertNotNull(stream);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private void writeFile(String name, JsonObject object) throws IOException {
        Files.write(tempDir.resolve(name), GSON.toJson(object).getBytes(StandardCharsets.UTF_8));
    }

    private JsonObject readFile(String name) throws IOException {
        return JsonParser.parseString(new String(Files.readAllBytes(tempDir.resolve(name)),
                StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual);
    }
}
