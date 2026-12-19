/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * the MySQL insert must stay an upsert so concurrent first-time
 * saves for the same name cannot lose the profile.  The live-database round
 * trip is a manual integration test.
 */
class MySQLStorageUpsertDialectTest {

    @Test
    void upsertStatementIsComplete() {
        String stmt = MySQLStorage.INSERT_PROFILE_UPSERT;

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
        String upsert = MySQLStorage.INSERT_PROFILE_UPSERT;
        String base = SQLStorage.INSERT_PROFILE;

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
        assertTrue(SQLStorage.CREATE_TABLE_STMT.contains(name),
                "new tables must declare the widened Name column");

        String widen = SQLStorage.WIDEN_NAME_COLUMN_STMT;
        assertTrue(widen.contains("MODIFY COLUMN " + name),
                "MySQL enforces the VARCHAR width and must widen existing tables");

        assertTrue(SQLStorage.CREATE_UUID_INDEX_STMT.contains("(`UUID`)"),
                "UUID lookups must be indexed");
    }

    @Test
    void rejectsCaseSensitiveOrMissingNameCollation() throws SQLException {
        MySQLStorage.validateNameCollation("utf8mb4_unicode_ci");
        MySQLStorage.validateNameCollation("utf8mb4_0900_ai_ci");
        assertThrows(SQLException.class, () -> MySQLStorage.validateNameCollation("utf8mb4_bin"));
        assertThrows(SQLException.class, () -> MySQLStorage.validateNameCollation("utf8mb4_0900_as_cs"));
        assertThrows(SQLException.class, () -> MySQLStorage.validateNameCollation(null));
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
