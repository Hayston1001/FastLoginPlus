/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class DatabaseSecurityTest {

    @ParameterizedTest
    @ValueSource(strings = {"mysql", "mariadb", "org.mariadb.jdbc.Driver", "com.mysql.cj.jdbc.Driver"})
    void tlsRespectsVerificationAndDoesNotSendConflictingLegacyFlags(String driver) {
        HikariConfig pool = new HikariConfig();
        Properties props = pool.getDataSourceProperties();
        pool.addDataSourceProperty("sslMode", "Required");
        MySQLStorage.configureTls(pool, driver, true);
        assertEquals("REQUIRED", props.getProperty("sslMode"));
        pool.addDataSourceProperty("sslMode", "VERIFY_IDENTITY");
        MySQLStorage.configureTls(pool, driver, true);
        assertEquals("VERIFY_IDENTITY", props.getProperty("sslMode"));
        if (driver.contains("mariadb")) {
            assertNull(props.get("useSSL"));
            assertNull(props.get("requireSSL"));
        } else {
            assertEquals("true", props.getProperty("useSSL"));
            assertEquals("true", props.getProperty("requireSSL"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mysql", "mariadb", "org.mariadb.jdbc.Driver", "com.mysql.cj.jdbc.Driver"})
    void publicKeyOptionsSurviveDisabledTls(String driver) {
        HikariConfig pool = new HikariConfig();
        MySQLStorage.configurePublicKey(pool, driver, true, " ");
        MySQLStorage.configureTls(pool, driver, false);
        Properties props = pool.getDataSourceProperties();
        assertEquals("DISABLED", props.getProperty("sslMode"));
        assertEquals("true", props.getProperty("allowPublicKeyRetrieval"));
        assertFalse(props.containsKey("serverRSAPublicKeyFile"));
        assertFalse(props.containsKey("serverRsaPublicKeyFile"));

        MySQLStorage.configurePublicKey(pool, driver, true, "C:/keys/mysql.pem");
        String key = driver.contains("mariadb") ? "serverRsaPublicKeyFile" : "serverRSAPublicKeyFile";
        assertEquals("C:/keys/mysql.pem", props.getProperty(key));
        assertEquals("false", props.getProperty("allowPublicKeyRetrieval"));
    }
}
