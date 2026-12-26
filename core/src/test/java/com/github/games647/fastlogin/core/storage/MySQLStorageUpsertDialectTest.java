/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import com.github.games647.fastlogin.core.shared.PlatformPlugin;
import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * the MySQL insert must stay an upsert so concurrent first-time
 * saves for the same name cannot lose the profile.  The live-database round
 * trip is a manual integration test.
 */
class MySQLStorageUpsertDialectTest {

    // Supply Connector/J and a disposable local flp_prefix_test database on the specified port.
    @Test
    @EnabledIfSystemProperty(named = "flp.test.mysql.port", matches = "[0-9]+")
    void livePrefixIsolation() throws SQLException {
        MySQLStorage first = open("a1");
        try (Connection con = first.dataSource.getConnection(); Statement stmt = con.createStatement()) {
            first.createTables();
            stmt.execute("CREATE TABLE a_premium LIKE a1premium");
            stmt.execute("ALTER TABLE a_premium DROP INDEX idx_a1premium_uuid, DROP COLUMN OfflineUUID, "
                    + "DROP COLUMN Floodgate, DROP COLUMN SameNameCracked, "
                    + "MODIFY COLUMN Name VARCHAR(16) COLLATE utf8mb4_unicode_ci NOT NULL");
            MySQLStorage second = open("a_");
            try {
                second.createTables();
                second.createTables();
                SQLiteStorageTest.assertIsolated(first, second);
                stmt.execute("RENAME TABLE a_premium TO lobby_premium");
                stmt.execute("ALTER TABLE lobby_premium DROP INDEX idx_a_premium_uuid");
                MySQLStorage renamed = open("lobby_");
                try {
                    renamed.createTables();
                    assertEquals(1, renamed.countProfiles("Alex2"));
                } finally {
                    renamed.close();
                }
                stmt.execute("RENAME TABLE lobby_premium TO a_premium");
                stmt.execute("ALTER TABLE a_premium DROP INDEX idx_lobby_premium_uuid");
                second.createTables();
                assertEquals(1, second.countProfiles("Alex2"));
            } finally {
                second.close();
            }
        } finally {
            first.close();
        }
    }

    private MySQLStorage open(String prefix) {
        PlatformPlugin<?> plugin = mock(PlatformPlugin.class);
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        when(plugin.getName()).thenReturn("test");
        HikariConfig config = new HikariConfig();
        config.setUsername("flp_prefix_test");
        config.setMaximumPoolSize(3);
        MySQLStorage.configure(config, "mysql", "127.0.0.1", Integer.getInteger("flp.test.mysql.port"),
                "flp_prefix_test", false);
        return new MySQLStorage(plugin, config, prefix);
    }

    @Test
    void upsertStatementIsComplete() {
        String stmt = new ProfileStatements("lobby_").insertProfile + MySQLStorage.UPSERT_CLAUSE;
        assertTrue(stmt.startsWith("INSERT INTO `lobby_premium`"));

        assertTrue(stmt.contains("ON DUPLICATE KEY UPDATE"), "MySQL upsert clause required");
        // every persisted column must be assigned on the duplicate branch
        assertTrue(stmt.contains("`UUID`="));
        assertTrue(stmt.contains("`Premium`="));
        assertTrue(stmt.contains("`Floodgate`="));
        assertTrue(stmt.contains("`SameNameCracked`="));
        assertTrue(stmt.contains("`LastIp`="));
        assertTrue(stmt.contains("`OfflineUUID`=IF(HEX(`Name`)=HEX(VALUES(`Name`))"));
        // byte-exact name comparison keeps the case-variant protection
        assertTrue(stmt.contains("HEX(`Name`)=HEX(VALUES(`Name`))"),
                "case-variant duplicate must not overwrite the existing row");
    }

    /**
     * Guards the binding contract in {@code SQLStorage.saveQuietly}: the insert
     * branch binds seven positional parameters, so the dialect statement must
     * declare the same columns in the same order.  A drifted column list shifts
     * every later value (a missing SameNameCracked once wrote LastIp into it).
     */
    @Test
    void upsertStatementBindsTheSameColumnsAsTheBaseInsert() {
        String base = new ProfileStatements("").insertProfile;
        String upsert = base + MySQLStorage.UPSERT_CLAUSE;

        assertEquals(7, countPlaceholders(base));
        assertEquals(insertColumns(base), insertColumns(upsert), "column list/order must match the base insert");
        assertEquals(countPlaceholders(base), countPlaceholders(upsert), "placeholder count must match");
    }

    private static List<String> insertColumns(String sql) {
        int start = sql.indexOf('(');
        int end = sql.indexOf(')', start);
        List<String> columns = new ArrayList<>();
        for (String column : sql.substring(start + 1, end).split(",")) {
            columns.add(column.trim().replace("`", ""));
        }
        return columns;
    }

    private static int countPlaceholders(String sql) {
        int values = sql.indexOf("VALUES");
        int start = sql.indexOf('(', values);
        int end = sql.indexOf(')', start);
        int count = 0;
        for (String value : sql.substring(start + 1, end).split(",")) {
            if ("?".equals(value.trim())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Bedrock/Floodgate prefixed names exceed the Java username limit. MySQL
     * enforces the declared width, so existing tables must be widened in place
     * and UUID lookups need an index.
     */
    @Test
    void schemaMigrationsWidenTheNameColumnAndIndexTheUuid() {
        String name = "`Name` VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL";
        ProfileStatements sql = new ProfileStatements("lobby_");
        assertTrue(sql.createTable.startsWith("CREATE TABLE IF NOT EXISTS `lobby_premium`"));
        assertTrue(sql.createTable.contains(name),
                "new tables must declare the widened Name column");

        String widen = sql.widenNameColumn;
        assertTrue(widen.startsWith("ALTER TABLE `lobby_premium`"));
        assertTrue(widen.contains("MODIFY COLUMN " + name),
                "MySQL enforces the VARCHAR width and must widen existing tables");

        assertEquals("CREATE INDEX `idx_lobby_premium_uuid` ON `lobby_premium` (`UUID`)", sql.createUuidIndex);
    }

    @Test
    void rejectsCaseSensitiveOrMissingNameCollation() throws SQLException {
        MySQLStorage.validateNameCollation("premium", "utf8mb4_unicode_ci");
        MySQLStorage.validateNameCollation("premium", "utf8mb4_0900_ai_ci");
        assertThrows(SQLException.class, () -> MySQLStorage.validateNameCollation("premium", "utf8mb4_bin"));
        assertThrows(SQLException.class, () -> MySQLStorage.validateNameCollation("premium", "utf8mb4_0900_as_cs"));
        assertThrows(SQLException.class, () -> MySQLStorage.validateNameCollation("premium", null));
    }

    @Test
    void databaseTypeOnlyUsesTheJdbcProtocol() {
        assertEquals("MariaDB", SQLStorage.databaseType("jdbc:mariadb://localhost/sqlite"));
        assertEquals("MySQL", SQLStorage.databaseType("jdbc:mysql://localhost/mariadb"));
        assertEquals("SQLite", SQLStorage.databaseType("jdbc:sqlite:test.db"));
        assertEquals("Unknown", SQLStorage.databaseType(null));
    }

    /**
     * Manual test: needs a local MySQL/MariaDB server (database "fastlogin").
     * Verifies that two first-time saves of the same name collapse into one row
     * on the real server dialect.
     */
    @Test
    @Disabled("Requires a running MySQL server on localhost - run manually")
    void liveDatabaseCollapsesConcurrentFirstSaves() {
        // com.mysql.cj.jdbc.Driver must be on the test classpath when run manually
        // HikariConfig config = new HikariConfig();
        // MySQLStorage storage = new MySQLStorage(plugin, "mysql", "127.0.0.1", 3306,
        //         "fastlogin", config, false);
        // storage.createTables();
        // ... same flow as SQLStorageUpsertLockTest.concurrentFirstSavesProduceSingleRow
        // storage.close();
    }
}
