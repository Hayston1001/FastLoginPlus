/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link FastLoginCore#rotateWebToken()}: the token line is
 * rewritten in place and swapped atomically, and a failed write leaves the
 * old token untouched.
 */
class WebTokenRotationTest {

    @TempDir
    Path folder;

    private FastLoginCore<Object, Object, PlatformPlugin<Object>> newCore() {
        PlatformPlugin<Object> plugin = mock(PlatformPlugin.class);
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        when(plugin.getPluginFolder()).thenReturn(folder);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = new FastLoginCore<>(plugin);
        core.setConfigTemplate("config.yml");
        core.load();
        return core;
    }

    @Test
    void rotationReplacesOnlyTheTokenLineAndPersistsIt() throws Exception {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        Path configFile = folder.resolve("config.yml");
        String before = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);

        String newToken = core.rotateWebToken();

        assertTrue(newToken.length() >= 16, "the generated token must pass the panel minimum");
        String after = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);
        assertTrue(after.contains("token: '" + newToken + "'"), "the new token must be persisted");
        assertEquals(newToken, core.getConfig().getString("web.token"),
                "the in-memory config must follow the persisted value");

        // comments and structure survive the rewrite
        assertTrue(after.contains("# Admin panel token"), "template comments must survive");
        assertEquals(before.indexOf("# Admin panel token") >= 0, after.indexOf("# Admin panel token") >= 0);
        assertEquals(countLines(before), countLines(after), "the line count must not change");
    }

    @Test
    void consecutiveRotationsProduceDistinctTokens() throws Exception {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        String first = core.rotateWebToken();
        String second = core.rotateWebToken();
        assertNotEquals(first, second);
        String content = new String(Files.readAllBytes(folder.resolve("config.yml")), StandardCharsets.UTF_8);
        assertTrue(content.contains("token: '" + second + "'"));
        assertTrue(!content.contains(first), "the previous token must be gone from the file");
    }

    @Test
    void failedWriteLeavesTheOldTokenValid() throws Exception {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        Path configFile = folder.resolve("config.yml");
        String oldToken = core.getConfig().getString("web.token");
        if (oldToken == null || oldToken.isEmpty()) {
            oldToken = core.rotateWebToken();
        }
        String before = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);

        // block the temp-file step of the atomic swap (cross-platform: a
        // directory cannot be written over)
        Files.createDirectory(configFile.resolveSibling("config.yml.tmp"));

        assertThrows(IOException.class, core::rotateWebToken,
                "a failed persistence must surface as a failure");

        String after = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);
        assertEquals(before, after, "the config must be untouched when persistence fails");
        assertTrue(after.contains("token: '" + oldToken + "'"), "the old token must stay valid on disk");
    }

    private static int countLines(String text) {
        return text.split("\n", -1).length;
    }
}
