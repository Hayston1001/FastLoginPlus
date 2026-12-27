/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.fastlogin.core.scheduler.AsyncScheduler;
import com.zaxxer.hikari.HikariConfig;
import net.md_5.bungee.config.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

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
        return loadCore(logger, "config.yml");
    }

    private FastLoginCore<Object, Object, PlatformPlugin<Object>> loadCore(Logger logger, String template) {
        PlatformPlugin<Object> plugin = mock(PlatformPlugin.class);
        when(plugin.getLog()).thenReturn(logger);
        when(plugin.getName()).thenReturn("test");
        when(plugin.getScheduler()).thenReturn(mock(AsyncScheduler.class));
        when(plugin.getPluginFolder()).thenReturn(folder);
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = new FastLoginCore<>(plugin);
        core.setConfigTemplate(template);
        core.load();
        return core;
    }

    @ParameterizedTest
    @ValueSource(strings = {"config.yml", "config-proxy.yml"})
    void credentialsOnlySwitchExplicitlyAndNeverLeakIntoRefresh(String template) throws Exception {
        Path main = folder.resolve("config.yml");
        String original = "driver: mysql\nusername: 'old'\npassword: ' old # pass '\n";
        Files.write(folder.resolve("credentials.yml"),
                "username: 'other'\npassword: ' 新: #''db-test-secret '\n".getBytes(StandardCharsets.UTF_8));
        Files.write(main, original.getBytes(StandardCharsets.UTF_8));
        String previous = "config";
        for (String source : Arrays.asList("config", "file", "file", "env", "env", "config")) {
            if (!previous.equals(source)) {
                String updated = new String(Files.readAllBytes(main), StandardCharsets.UTF_8)
                        .replace("credentials-source: '" + previous + "'", "credentials-source: '" + source + "'");
                Files.write(main, updated.getBytes(StandardCharsets.UTF_8));
                previous = source;
            }
            FastLoginCore<?, ?, ?> core = loadCore(mock(Logger.class), template);
            try {
                HikariConfig pool = new HikariConfig();
                DatabaseCredentials.apply(core.getConfig(), folder, pool, name -> {
                    assertEquals("env", source);
                    return "FLP_DB_USERNAME".equals(name) ? "env-user" : " env: #新'db-test-secret ";
                });
                if ("env".equals(source)) {
                    assertEquals("env-user", pool.getUsername());
                    assertEquals(" env: #新'db-test-secret ", pool.getPassword());
                } else {
                    boolean file = "file".equals(source);
                    assertEquals(file ? "other" : "old", pool.getUsername());
                    assertEquals(file ? " 新: #'db-test-secret " : " old # pass ", pool.getPassword());
                }
                assertEquals(" old # pass ", core.getConfig().getString("password"));
                String refreshed = new String(Files.readAllBytes(main), StandardCharsets.UTF_8);
                assertFalse(refreshed.contains("db-test-secret"));
                assertFalse(refreshed.contains("env-user"));
            } finally {
                core.close();
            }
        }
    }

    @Test
    void signingIsOptInAndNeverRefreshesKeyMaterialIntoConfig() throws Exception {
        Path config = folder.resolve("config.yml");
        Files.write(config, "debug: false\n".getBytes(StandardCharsets.UTF_8));
        java.util.UUID proxy = java.util.UUID.randomUUID();
        FastLoginCore<?, ?, ?> core = loadCore(mock(Logger.class), "config-proxy.yml");
        try {
            assertTrue(core.loadSigningKey(() -> proxy));
            assertTrue(core.getClaimKeys() == null);
            assertTrue(core.loadVerificationKeys(java.util.Collections.singleton(proxy)) == null);
            assertFalse(Files.exists(folder.resolve("secrets")));
        } finally {
            core.close();
        }
        Files.write(config, "identity-claim-secret: true\n".getBytes(StandardCharsets.UTF_8));
        core = loadCore(mock(Logger.class), "config-proxy.yml");
        try {
            assertTrue(core.loadSigningKey(() -> proxy));
            Path file = folder.resolve("secrets").resolve(proxy + ".secret");
            String encoded = new String(Files.readAllBytes(file), StandardCharsets.US_ASCII);
            assertFalse(new String(Files.readAllBytes(config), StandardCharsets.UTF_8).contains(encoded));
            String signed = core.getClaimKeys().signJava("test", proxy);
            Files.write(file, new byte[0]);
            assertFalse(core.loadSigningKey(() -> proxy));
            assertEquals(signed, core.getClaimKeys().signJava("test", proxy));
        } finally {
            core.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FLP_DB_USERNAME", "FLP_DB_PASSWORD"})
    void unavailableEnvironmentVariableNeverFallsBackOrExposesValues(String variable) throws Exception {
        Configuration config = new Configuration();
        config.set("credentials-source", "env");
        config.set("username", "main");
        config.set("password", "main");
        Files.write(folder.resolve("credentials.yml"), "username: u\npassword: p\n".getBytes(StandardCharsets.UTF_8));
        for (boolean denied : new boolean[] {false, true}) {
            HikariConfig pool = new HikariConfig();
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                    DatabaseCredentials.apply(config, folder, pool, name -> {
                        if (!variable.equals(name)) {
                            return "secret";
                        }
                        if (denied) {
                            throw new SecurityException("secret");
                        }
                        return null;
                    }));
            assertTrue(error.getMessage().contains(variable));
            assertFalse(error.getMessage().contains("secret"));
            assertNull(error.getCause());
            assertNull(pool.getUsername());
            assertNull(pool.getPassword());
        }
    }

    @Test
    void envAllowsAnExplicitEmptyPasswordButRequiresAUsername() {
        Configuration config = new Configuration();
        config.set("credentials-source", "env");
        HikariConfig pool = new HikariConfig();
        assertThrows(IllegalArgumentException.class, () -> DatabaseCredentials.apply(config, folder, pool, key -> ""));
        DatabaseCredentials.apply(config, folder, pool, key -> "FLP_DB_USERNAME".equals(key) ? "user" : "");
        assertEquals("user", pool.getUsername());
        assertEquals("", pool.getPassword());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "username: external", "password: 'secret'", "username: u\npassword: 123",
            "username: u\npassword: 'secret", "username: u\npassword: secret\npassword: duplicate",
            "username: null\npassword: secret", "username: u\npassword: null", "[]"})
    void badCredentialFileNeverFallsBackOrLogsYaml(String yaml) throws Exception {
        Files.write(folder.resolve("config.yml"), ("driver: mysql\ncredentials-source: file\n"
                + "username: main\npassword: main\n").getBytes(StandardCharsets.UTF_8));
        if (!yaml.isEmpty()) {
            Files.write(folder.resolve("credentials.yml"), yaml.getBytes(StandardCharsets.UTF_8));
        }
        Logger logger = mock(Logger.class);
        FastLoginCore<?, ?, ?> core = loadCore(logger);
        try {
            assertFalse(core.setupDatabase());
            assertNull(core.getStorage());
            verify(logger).error(org.mockito.ArgumentMatchers.argThat((String message) ->
                    message.contains("credentials.yml") && !message.contains("secret")));
        } finally {
            core.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"credentials-source: null", "credentials-source: {x: y}", "credentials-source: typo",
            "credentials-source: true", "username: user", "password: pass", "username: user\npassword: null"})
    void invalidCredentialsCannotBecomeDefaultsAfterRestart(String settings) throws Exception {
        Files.write(folder.resolve("config.yml"), ("driver: mysql\n" + settings + "\n")
                .getBytes(StandardCharsets.UTF_8));
        for (int attempt = 0; attempt < 2; attempt++) {
            Logger logger = mock(Logger.class);
            FastLoginCore<?, ?, ?> core = loadCore(logger);
            try {
                assertFalse(core.setupDatabase());
                verify(logger).error(contains("config.yml"));
            } finally {
                core.close();
            }
        }
    }

    @Test
    void sqliteIgnoresMissingFileAndFileModeAllowsExplicitEmptyPassword() throws Exception {
        Files.write(folder.resolve("config.yml"), "credentials-source: file\n".getBytes(StandardCharsets.UTF_8));
        FastLoginCore<?, ?, ?> core = loadCore(mock(Logger.class));
        try {
            assertTrue(core.setupDatabase());
            Path file = folder.resolve("credentials.yml");
            assertFalse(Files.exists(file));
            Files.write(file, "username: 'user'\npassword: ''\n".getBytes(StandardCharsets.UTF_8));
            HikariConfig pool = new HikariConfig();
            DatabaseCredentials.apply(core.getConfig(), folder, pool);
            assertEquals("", pool.getPassword());
        } finally {
            core.close();
        }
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
