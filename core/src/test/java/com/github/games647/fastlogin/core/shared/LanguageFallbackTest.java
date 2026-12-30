/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LanguageFallbackTest {

    @TempDir
    Path directory;

    @Test
    void migratesBeforeCreatingDefaultsAndKeepsOverridesAcrossReloads() throws Exception {
        Files.write(directory.resolve("messages_pt_BR.yml"),
                "# note\ncustom: Original\n".getBytes(StandardCharsets.UTF_8));
        Files.write(directory.resolve("webui_en.json"), "{\"custom\":\"Original\"}".getBytes(StandardCharsets.UTF_8));
        Files.createFile(directory.resolve("webui_fr.json"));
        Files.createFile(directory.resolve("messages_en.yml.bak"));
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));
        core.initializeLanguages("pt_BR");
        core.initializeLanguages("pt_BR");
        assertEquals("Original", core.getMessage("custom"));
        assertFalse(Files.exists(directory.resolve("messages_pt_BR.yml")));
        assertFalse(Files.exists(directory.resolve("webui_en.json")));
        assertTrue(Files.exists(directory.resolve("lang/messages/messages_en.yml")));
        assertTrue(Files.exists(directory.resolve("lang/webui/webui_zh.json")));
        assertTrue(Files.exists(directory.resolve("lang/webui/webui_fr.json")));
        assertTrue(Files.exists(directory.resolve("messages_en.yml.bak")));
        assertTrue(Files.readAllLines(directory.resolve("lang/webui/webui_en.json")).stream()
                .anyMatch(line -> line.contains("Original")));
    }

    @Test
    void blockedDirectoryLeavesLegacyFileIntactAndRetriesLater() throws Exception {
        Path blocker = Files.createFile(directory.resolve("lang"));
        Path legacy = directory.resolve("messages_en.yml");
        byte[] original = "custom: Original\n".getBytes(StandardCharsets.UTF_8);
        Files.write(legacy, original);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));
        core.initializeLanguages("en");
        assertEquals("Original", core.getMessage("custom"));
        assertArrayEquals(original, Files.readAllBytes(legacy));
        Files.delete(blocker);
        core.initializeLanguages("en");
        assertFalse(Files.exists(legacy));
        assertEquals("Original", core.getMessage("custom"));
    }

    @Test
    void conflictKeepsBothFilesAndUsesNewLocation() throws Exception {
        Path folder = Files.createDirectories(directory.resolve("lang/messages"));
        Files.write(folder.resolve("messages_en.yml"), "custom: New\n".getBytes(StandardCharsets.UTF_8));
        Path legacy = directory.resolve("messages_en.yml");
        Files.write(legacy, "custom: Old\n".getBytes(StandardCharsets.UTF_8));
        Logger log = mock(Logger.class);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(log);
        core.initializeLanguages("en");
        assertEquals("New", core.getMessage("custom"));
        assertEquals("custom: Old", Files.readAllLines(legacy).get(0));
        verify(log).warn(contains("kept conflicting language file"));
    }

    @Test
    void clientLanguageUpdatesOldDefaultsWithoutFillingPartialOverrides() throws Exception {
        Path folder = Files.createDirectories(directory.resolve("lang/messages"));
        Files.write(folder.resolve("messages_en.yml"), "database-error: Server\n".getBytes(StandardCharsets.UTF_8));
        Path chinese = folder.resolve("messages_zh.yml");
        String partial = "_messages-version: 2\nauto-login: Custom\n"
                + "offline-whitelist-kick-message: '&4本服务器仅允许已注册的玩家加入，请联系管理员'\n";
        Files.write(chinese, partial.getBytes(StandardCharsets.UTF_8));
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml", true);
        assertTrue(core.getMessage("offline-whitelist-kick-message", "zh_CN").contains("离线白名单"));
        assertEquals("Custom", core.getMessage("auto-login", "zh_CN"));
        assertEquals("Server", core.getMessage("database-error", "zh_CN"));
        assertEquals(3, Files.readAllLines(chinese).size());
        assertEquals("_messages-version: 3", Files.readAllLines(chinese).get(0));
        byte[] upgraded = Files.readAllBytes(chinese);
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml", true);
        assertArrayEquals(upgraded, Files.readAllBytes(chinese));
    }

    @Test
    void clientLanguagesAreOptionalAndOnlyUseLoadedOverrides() throws Exception {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));
        Path folder = Files.createDirectories(directory.resolve("lang/messages"));
        Files.write(folder.resolve("messages_en.yml"), "notice: Server\n".getBytes(StandardCharsets.UTF_8));
        Path chinese = folder.resolve("messages_zh.yml");
        Files.write(chinese, "notice: '&aChinese'\nquiet: ''\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("messages_zh_TW.yml"), "notice: Taiwan\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("messages_pt_BR.yml"), "notice: Brazil\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("messages_pt-br.yml"), "notice: Custom\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("messages_ja.yml"),
                "quiet: Server\nnotice: Japanese\n".getBytes(StandardCharsets.UTF_8));
        core.loadLanguageMessages("messages_ja.yml", "messages_en.yml", false);
        assertEquals("Japanese", core.getMessage("notice", "zh_CN"));
        core.loadLanguageMessages("messages_ja.yml", "messages_en.yml", true);
        Object player = new Object();
        when(core.getPlugin().clientLanguage(player)).thenReturn("zh-HK", "en_GB");
        assertEquals("Taiwan", core.getMessageFor("notice", player));
        assertEquals("Server", core.getMessageFor("notice", player));
        assertEquals("Japanese", core.getMessageFor("notice", new Object()));
        assertEquals("Taiwan", core.getMessage("notice", "ZH-tw"));
        assertEquals("Custom", core.getMessage("notice", "pt_BR"));
        assertEquals("Japanese", core.getMessage("notice"));
        assertNull(core.getMessage("quiet", "zh_CN"));
        assertEquals("Server", core.getMessage("quiet", "en_US"));
        assertNotNull(core.getMessage("premium-warning", "zh_CN"));
        for (String invalid : new String[]{null, "", "fr_FR", "../zh", "zh_../", "zh__CN", "zh_"}) {
            assertEquals("Japanese", core.getMessage("notice", invalid));
        }
        Files.write(chinese, "notice: [broken\n".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("messages_ja.yml"), "notice: Changed\n".getBytes(StandardCharsets.UTF_8));
        core.loadLanguageMessages("messages_ja.yml", "messages_en.yml", true);
        assertEquals("Japanese", core.getMessage("notice"));
        assertEquals("§aChinese", core.getMessage("notice", "zh_CN"));
    }

    @Test
    void concurrentReadersOnlySeeCompleteLanguages() throws Exception {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));
        Path folder = Files.createDirectories(directory.resolve("lang/messages"));
        Path chinese = folder.resolve("messages_zh.yml");
        Files.write(chinese, "notice: One\n".getBytes(StandardCharsets.UTF_8));
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml", true);
        java.util.concurrent.CompletableFuture<Void> reader = java.util.concurrent.CompletableFuture.runAsync(() -> {
            for (int i = 0; i < 10000; i++) {
                String message = core.getMessage("notice", "zh_TW");
                assertTrue("One".equals(message) || "Two".equals(message));
                assertNull(core.getMessage("notice", "en_US"));
            }
        });
        Files.write(chinese, "notice: Two\n".getBytes(StandardCharsets.UTF_8));
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml", true);
        reader.join();
        assertEquals("Two", core.getMessage("notice", "zh_CN"));
    }

    @Test
    void invalidUserLanguageFallsBackToBundledLanguageAndLogs() throws Exception {
        Path file = directory.resolve("messages_zh.yml");
        byte[] invalid = "premium-warning: 'unterminated\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);
        Logger log = mock(Logger.class);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(log);
        Method append = FastLoginCore.class.getDeclaredMethod("appendMissingKeys", String.class, String.class);
        append.setAccessible(true);

        assertDoesNotThrow(() -> append.invoke(core, "messages_zh.yml", "messages_en.yml"));
        assertDoesNotThrow(() -> core.loadLanguageMessages("messages_zh.yml", "messages_en.yml"));

        assertNotNull(core.getMessage("ownership-conflict"));
        assertTrue(core.getMessage("ownership-conflict").contains("此连接不符合"));
        assertTrue(core.getMessage("corrupt-premium-uuid").contains("正版 UUID"));
        assertArrayEquals(invalid, Files.readAllBytes(file));
        verify(log).error(contains("Invalid language file"), eq(file), any(Throwable.class));
        verify(log).warn("Loaded bundled language fallback for {}", file);
    }

    @Test
    void redundantUserLanguageKeysAreReportedWithoutDroppingCommentsOrOrder() throws Exception {
        Path file = directory.resolve("messages_zh.yml");
        String original = "# Keep this comment\n_messages-version: 2\ncustom: Keep this value\n";
        Files.write(file, original.getBytes(StandardCharsets.UTF_8));
        Logger log = mock(Logger.class);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(log);
        Method append = FastLoginCore.class.getDeclaredMethod("appendMissingKeys", String.class, String.class);
        append.setAccessible(true);

        append.invoke(core, "messages_zh.yml", "messages_en.yml");

        String after = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        assertTrue(after.startsWith(original.replace("_messages-version: 2", "_messages-version: 3")));
        assertTrue(after.contains("custom: Keep this value"));
        verify(log).warn(contains("message keys not in the bundled defaults"),
                eq("messages_zh.yml"), eq(1), contains("custom"));
    }

    @Test
    void unavailableBundledSelectionFallsBackToEnglishWithoutChangingTheOverride() throws Exception {
        Path file = directory.resolve("messages_unknown.yml");
        byte[] invalid = "notice: [unterminated\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));

        assertDoesNotThrow(() -> core.loadLanguageMessages("messages_unknown.yml", "messages_en.yml"));

        assertTrue(core.getMessage("ownership-conflict").contains("Account ownership does not match"));
        assertTrue(core.getMessage("corrupt-premium-uuid").contains("corrupt premium UUID"));
        assertArrayEquals(invalid, Files.readAllBytes(file));
    }

    @Test
    void bundledSelectedFallbackEnumeratesEnglishOnlyKeys() throws Exception {
        Files.write(directory.resolve("messages_fallback_partial.yml"),
                "selected: [unterminated\n".getBytes(StandardCharsets.UTF_8));
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));

        core.loadLanguageMessages("messages_fallback_partial.yml", "messages_fallback_en.yml");

        assertEquals("Selected bundled", core.getMessage("selected"));
        assertEquals("English only", core.getMessage("english-only"));
    }

    @Test
    void repeatedLoadsReplaceOldEntriesAndInvalidMessageTypesUseFallback() throws Exception {
        Path file = directory.resolve("messages_en.yml");
        Logger log = mock(Logger.class);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(log);
        Files.write(file, "custom: User entry\n".getBytes(StandardCharsets.UTF_8));
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml");
        assertEquals("User entry", core.getMessage("custom"));

        Files.write(file, "custom: ''\n".getBytes(StandardCharsets.UTF_8));
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml");
        assertNull(core.getMessage("custom"));

        byte[] invalid = "partial: Must not leak\npremium-warning: 42\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);
        assertDoesNotThrow(() -> core.loadLanguageMessages("messages_en.yml", "messages_en.yml"));

        assertNull(core.getMessage("partial"));
        assertNull(core.getMessage("custom"));
        assertNotNull(core.getMessage("premium-warning"));
        assertArrayEquals(invalid, Files.readAllBytes(file));
        verify(log).error(contains("Invalid language file"), eq(file), any(Throwable.class));
        verify(log).warn("Loaded bundled language fallback for {}", file);
    }

    @Test
    void missingFileUsesEnglishDefaultsWithoutCreatingAFile() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(mock(Logger.class));

        core.loadLanguageMessages("messages_zh.yml", "messages_en.yml");

        assertTrue(core.getMessage("ownership-conflict").contains("Account ownership does not match"));
        assertFalse(Files.exists(directory.resolve("messages_zh.yml")));
    }

    @Test
    void failedBundledLoadDoesNotLeaveStaleMessages() throws Exception {
        Logger log = mock(Logger.class);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = core(log);
        core.loadLanguageMessages("messages_en.yml", "messages_en.yml");
        assertNotNull(core.getMessage("ownership-conflict"));

        assertDoesNotThrow(() -> core.loadLanguageMessages("messages_en.yml", "missing-bundle.yml"));

        assertNull(core.getMessage("ownership-conflict"));
        verify(log).error(contains("Failed to load bundled language messages"),
                eq(directory.resolve("lang/messages/messages_en.yml")), any(Throwable.class));
    }

    @SuppressWarnings("unchecked")
    private FastLoginCore<Object, Object, PlatformPlugin<Object>> core(Logger log) {
        PlatformPlugin<Object> plugin = mock(PlatformPlugin.class);
        when(plugin.getPluginFolder()).thenReturn(directory);
        when(plugin.getLog()).thenReturn(log);
        return new FastLoginCore<>(plugin);
    }
}
