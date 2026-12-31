/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.fastlogin.core.scheduler.AsyncScheduler;
import net.md_5.bungee.config.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FastLoginCoreConfigReadTest {

    @TempDir
    Path folder;

    @Test
    void sessionAndUpdateChecksShareTheConfiguredProxyRotation() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (ServerSocket first = new ServerSocket(0, 1, local);
             ServerSocket second = new ServerSocket(0, 1, local)) {
            String yaml = "check-update: true\nproxies:\n  - '127.0.0.1:" + first.getLocalPort()
                    + "'\n  - '127.0.0.1:" + second.getLocalPort() + "'\n";
            Files.write(folder.resolve("config.yml"), yaml.getBytes(StandardCharsets.UTF_8));
            FastLoginCore<?, ?, ?> core = loadCore(mock(Logger.class));
            try {
                FutureTask<String> session = rejectTunnel(first);
                assertThrows(IOException.class, () -> core.getResolver().hasJoined("Notch", "hash", null));
                assertTrue(session.get(5, TimeUnit.SECONDS).startsWith("CONNECT sessionserver.mojang.com:443 "));
                FutureTask<String> update = rejectTunnel(second);
                assertFalse(core.getUpdateChecker().checkForUpdates());
                assertTrue(update.get(5, TimeUnit.SECONDS).startsWith("CONNECT api.github.com:443 "));
            } finally {
                core.close();
            }
        }
    }

    private static FutureTask<String> rejectTunnel(ServerSocket listener) throws IOException {
        listener.setSoTimeout(5000);
        FutureTask<String> task = new FutureTask<>(() -> {
            try (Socket socket = listener.accept()) {
                socket.setSoTimeout(5000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));
                String request = reader.readLine();
                String header;
                while ((header = reader.readLine()) != null && !header.isEmpty()) {
                    // Consume the CONNECT headers.
                }
                socket.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                return request;
            }
        });
        new Thread(task, "test-http-proxy").start();
        return task;
    }

    @Test
    void invalidProxyListBlocksRequestsAcrossRefresh() throws Exception {
        String yaml = "check-update: true\nproxies: ['localhost:0', 'localhost:65536', 'bad']\n";
        Files.write(folder.resolve("config.yml"), yaml.getBytes(StandardCharsets.UTF_8));
        FastLoginCore<?, ?, ?> core = loadCore(mock(Logger.class));
        try {
            assertThrows(IOException.class, () -> core.getResolver().findProfile("Notch"));
            assertFalse(core.getUpdateChecker().checkForUpdates());
        } finally {
            core.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"'bad-prefix'", "' bad'", "'a`b'", "'名单'", "true", "123", "[abc]", "{x: y}",
            "'012345678901234567890123456789012'", "'SQLITE_test'", "null"})
    void invalidPrefixNeverOpensTheDefaultTable(String value) throws Exception {
        Files.write(folder.resolve("config.yml"), ("table-prefix: " + value + "\n").getBytes(StandardCharsets.UTF_8));
        Logger logger = mock(Logger.class);
        FastLoginCore<?, ?, ?> core = loadCore(logger);
        try {
            assertFalse(core.setupDatabase());
            assertNull(core.getStorage());
            assertFalse(Files.exists(folder.resolve("FastLogin.db")));
            verify(logger).error(contains("table-prefix"));
        } finally {
            core.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "A_012345678901234567890123456789", "123", "lobby_"})
    void configuredPrefixSurvivesRefresh(String prefix) throws Exception {
        Files.write(folder.resolve("config.yml"),
                ("table-prefix: '" + prefix + "'\n").getBytes(StandardCharsets.UTF_8));
        FastLoginCore<?, ?, ?> core = loadCore(mock(Logger.class));
        try {
            assertTrue(core.setupDatabase());
            try (java.sql.Connection con = java.sql.DriverManager.getConnection(
                    "jdbc:sqlite:" + folder.resolve("FastLogin.db"));
                 java.sql.Statement stmt = con.createStatement()) {
                stmt.executeQuery("SELECT * FROM `" + prefix + "premium`").close();
            }
        } finally {
            core.close();
        }
    }

    private FastLoginCore<Object, Object, PlatformPlugin<Object>> loadCore(Logger logger) {
        PlatformPlugin<Object> plugin = mock(PlatformPlugin.class);
        when(plugin.getLog()).thenReturn(logger);
        when(plugin.getName()).thenReturn("test");
        when(plugin.getScheduler()).thenReturn(mock(AsyncScheduler.class));
        when(plugin.getPluginFolder()).thenReturn(folder);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = new FastLoginCore<>(plugin);
        core.load();
        return core;
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedConfigurationStopsBeforeServiceAndDatabaseSetup(boolean malformed) throws Exception {
        Path file = folder.resolve("config.yml");
        if (malformed) {
            Files.write(file, "anti-bot: [\n".getBytes(StandardCharsets.UTF_8));
        } else {
            Files.createDirectory(file);
        }
        Logger logger = mock(Logger.class);
        FastLoginCore<?, ?, ?> core = loadCore(logger);
        assertNull(core.getConfig());
        assertNull(core.getAntiBotService());
        assertFalse(core.setupDatabase());
        verify(logger).error(contains("Failed to load config.yml"), any(Throwable.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "4294967297", "1.5", "invalid"})
    void invalidUpdateIntervalUsesTheDailyDefault(String value) throws Exception {
        Files.write(folder.resolve("config.yml"),
                ("update-check-interval: " + value + "\n").getBytes(StandardCharsets.UTF_8));
        Logger logger = mock(Logger.class);
        FastLoginCore<?, ?, ?> core = loadCore(logger);
        assertEquals(24, core.getUpdateCheckInterval());
        verify(logger).warn(contains("update-check-interval"), eq(24));
        core.getConfig().set("update-check-interval", 6);
        assertEquals(6, core.getUpdateCheckInterval());
    }

    @Test
    void quotedBooleanFallsBackToTheTemplateDefaultWithAWarning() {
        Configuration config = new Configuration();
        config.set("useSSL", "yes");
        Configuration defaults = new Configuration();
        defaults.set("useSSL", true);
        Logger logger = mock(Logger.class);

        assertTrue(FastLoginCore.readBoolean(config, defaults, "useSSL", logger));
        verify(logger).warn(contains("must be a boolean"), eq("useSSL"), eq("String"), eq(true));
    }

    @Test
    void numericStringForAnIntegerFallsBackToTheTemplateDefaultWithAWarning() {
        Configuration config = new Configuration();
        config.set("port", "3306");
        Configuration defaults = new Configuration();
        defaults.set("port", 3306);
        Logger logger = mock(Logger.class);

        assertEquals(3306, FastLoginCore.readInt(config, defaults, "port", logger));
        verify(logger).warn(contains("must be a number"), eq("port"), eq("String"), eq(3306));
    }

    @Test
    void numericStringForALongFallsBackToTheTemplateDefaultWithAWarning() {
        Configuration config = new Configuration();
        config.set("mojang-retry-delay", "100");
        Configuration defaults = new Configuration();
        defaults.set("mojang-retry-delay", 100L);
        Logger logger = mock(Logger.class);

        assertEquals(100L, FastLoginCore.readLong(config, defaults, "mojang-retry-delay", logger));
        verify(logger).warn(contains("must be a number"), eq("mojang-retry-delay"),
                eq("String"), eq(100L));
    }

    @Test
    void wrongTypesFallBackToTheTemplateDefaultWithAWarning() {
        Configuration config = new Configuration();
        config.set("debug", 1);
        config.set("host", Arrays.asList("not", "a", "string"));
        Configuration defaults = new Configuration();
        defaults.set("debug", true);
        defaults.set("host", "127.0.0.1");
        Logger logger = mock(Logger.class);

        assertTrue(FastLoginCore.readBoolean(config, defaults, "debug", logger));
        assertEquals("127.0.0.1", FastLoginCore.readString(config, defaults, "host", logger));
        verify(logger).warn(contains("must be a boolean"), eq("debug"), eq("Integer"), eq(true));
        verify(logger).warn(contains("must be a string"), eq("host"), any(), eq("127.0.0.1"));
    }

    @Test
    void validAndMissingValuesKeepTheConfiguredBehaviour() {
        Configuration config = new Configuration();
        config.set("useSSL", false);
        config.set("port", 3307);
        Configuration defaults = new Configuration();
        defaults.set("useSSL", true);
        defaults.set("port", 3306);
        defaults.set("host", "127.0.0.1");
        Logger logger = mock(Logger.class);

        assertFalse(FastLoginCore.readBoolean(config, defaults, "useSSL", logger));
        assertEquals(3307, FastLoginCore.readInt(config, defaults, "port", logger));
        assertEquals("127.0.0.1", FastLoginCore.readString(config, defaults, "host", logger));
        verifyNoInteractions(logger);
    }

    @Test
    void absentTemplateDefaultsUseTheNeutralValue() {
        Configuration config = new Configuration();
        config.set("useSSL", "yes");
        Logger logger = mock(Logger.class);

        assertFalse(FastLoginCore.readBoolean(config, null, "useSSL", logger));
        assertEquals(0, FastLoginCore.readInt(config, null, "port", logger));
        assertEquals("", FastLoginCore.readString(config, null, "host", logger));
        verify(logger).warn(contains("must be a boolean"), eq("useSSL"), eq("String"), eq(false));
    }
}
