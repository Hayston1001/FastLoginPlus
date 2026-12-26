/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import com.github.games647.fastlogin.core.shared.PlatformPlugin;
import com.zaxxer.hikari.HikariConfig;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

public class MySQLStorage extends SQLStorage {

    private static final String JDBC_PROTOCOL = "jdbc:";
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String MARIADB_DRIVER = "fastlogin.mariadb.jdbc.Driver";

    // concurrent first-time saves for the same name race the
    // UNIQUE(Name) constraint — upsert instead of letting the second insert
    // fail (the failure was swallowed by save(), silently losing the profile).
    // The HEX() comparison is byte-exact, so a case-variant duplicate (e.g.
    // "Steve" vs "steve") still conflicts on the case-insensitive unique key
    // but is NOT written — preserving the anti name-stealing semantics.
    // package-private for the dialect assertion test
    static final String UPSERT_CLAUSE = "ON DUPLICATE KEY UPDATE "
            + "`OfflineUUID`=IF(HEX(`Name`)=HEX(VALUES(`Name`)), VALUES(`OfflineUUID`), `OfflineUUID`), "
            + "`UUID`=IF(HEX(`Name`)=HEX(VALUES(`Name`)), VALUES(`UUID`), `UUID`), "
            + "`Premium`=IF(HEX(`Name`)=HEX(VALUES(`Name`)), VALUES(`Premium`), `Premium`), "
            + "`Floodgate`=IF(HEX(`Name`)=HEX(VALUES(`Name`)), VALUES(`Floodgate`), `Floodgate`), "
            + "`SameNameCracked`=IF(HEX(`Name`)=HEX(VALUES(`Name`)), "
            + "VALUES(`SameNameCracked`), `SameNameCracked`), "
            + "`LastIp`=IF(HEX(`Name`)=HEX(VALUES(`Name`)), VALUES(`LastIp`), `LastIp`)";

    private final String upsert = statements.insertProfile + UPSERT_CLAUSE;

    public MySQLStorage(PlatformPlugin<?> plugin, String driver, String host, int port, String database,
                        HikariConfig config, boolean useSSL) {
        this(plugin, configure(config, driver, host, port, database, useSSL), "");
    }

    public MySQLStorage(PlatformPlugin<?> plugin, HikariConfig config, String prefix) {
        super(plugin.getLog(), plugin.getName(), plugin.getThreadFactory(), config, prefix);
    }

    @Override
    protected String getInsertProfileStmt() {
        return upsert;
    }

    @Override
    protected void migrateSchema() throws SQLException {
        // Check before widening. Never merge or discard existing case variants automatically.
        try (Connection con = dataSource.getConnection();
             Statement stmt = con.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COLLATION_NAME FROM information_schema.COLUMNS "
                     + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='" + statements.table
                     + "' AND COLUMN_NAME='Name'")) {
            validateNameCollation(statements.table, rs.next() ? rs.getString(1) : null);
        }
        super.migrateSchema();
    }

    static void validateNameCollation(String table, String collation) throws SQLException {
        if (collation == null || !collation.toLowerCase(Locale.ROOT).endsWith("_ci")) {
            throw new SQLException(table + ".Name requires a case-insensitive collation; found " + collation
                    + ". Back up the table, resolve duplicate names and change the column to utf8mb4_unicode_ci.");
        }
    }

    public static HikariConfig configure(HikariConfig config, String driver, String host, int port,
                                         String database, boolean useSSL) {
        if ("mysql".equalsIgnoreCase(driver.trim())) {
            config.setDriverClassName(MYSQL_DRIVER);
        } else if ("mariadb".equalsIgnoreCase(driver.trim())) {
            config.setDriverClassName(MARIADB_DRIVER);
        } else {
            config.setDriverClassName(driver);
        }

        configureTls(config, driver, useSSL);

        // adding paranoid, hides hostname, username, version and so
        // could be useful for hiding server details
        config.addDataSourceProperty("paranoid", true);

        config.setJdbcUrl(JDBC_PROTOCOL + buildJDBCUrl(driver, host, port, database));

        // enable MySQL specific optimizations
        addPerformanceProperties(config);
        return config;
    }

    static void configureTls(HikariConfig config, String driver, boolean useSSL) {
        String mode = config.getDataSourceProperties().getProperty("sslMode", "REQUIRED").trim();
        if (mode.isEmpty() || "required".equalsIgnoreCase(mode)) {
            mode = "REQUIRED";
        }
        config.addDataSourceProperty("sslMode", useSSL ? mode : "DISABLED");
        // Older Connector/J versions need both flags. MariaDB's legacy useSSL overrides sslMode.
        if (MySQLVariant.fromDriver(driver) == MySQLVariant.MYSQL) {
            config.addDataSourceProperty("useSSL", Boolean.toString(useSSL));
            config.addDataSourceProperty("requireSSL", Boolean.toString(useSSL));
        }
    }

    public static void configurePublicKey(HikariConfig config, String driver, boolean allowRetrieval,
                                          String publicKeyFile) {
        // Full authentication without TLS can require RSA. Prefer a pinned key over server retrieval.
        boolean pinned = !publicKeyFile.trim().isEmpty();
        if (pinned) {
            boolean maria = MySQLVariant.fromDriver(driver) == MySQLVariant.MARIADB;
            config.addDataSourceProperty(maria ? "serverRsaPublicKeyFile" : "serverRSAPublicKeyFile", publicKeyFile);
        }
        config.addDataSourceProperty("allowPublicKeyRetrieval", Boolean.toString(allowRetrieval && !pinned));
    }

    private static String buildJDBCUrl(String driver, String host, int port, String database) {
        MySQLVariant variant = MySQLVariant.fromDriver(driver);
        if (variant == null) {
            throw new IllegalArgumentException("Unknown storage driver");
        }

        return variant.getJdbcPrefix() + "://" + host + ':' + port + '/' + database;
    }

    private static void addPerformanceProperties(HikariConfig config) {
        // disabled by default - will return the same prepared statement instance
        config.addDataSourceProperty("cachePrepStmts", true);
        // default prepStmtCacheSize 25 - amount of cached statements
        config.addDataSourceProperty("prepStmtCacheSize", 250);
        // default prepStmtCacheSqlLimit 256 - length of SQL
        config.addDataSourceProperty("prepStmtCacheSqlLimit", 2048);
        // default false - available in newer versions caches the statements server-side
        config.addDataSourceProperty("useServerPrepStmts", true);
        // default false - prefer use of local values for autocommit and
        // transaction isolation (alwaysSendSetIsolation) should only be enabled if we always use the set* methods
        // instead of raw SQL
        // https://forums.mysql.com/read.php?39,626495,626512
        config.addDataSourceProperty("useLocalSessionState", true);
        // rewrite batched statements to a single statement, adding them behind each other
        // only useful for addBatch statements and inserts
        config.addDataSourceProperty("rewriteBatchedStatements", true);
        // cache result metadata
        config.addDataSourceProperty("cacheResultSetMetadata", true);
        // cache results of show variables and collation per URL
        config.addDataSourceProperty("cacheServerConfiguration", true);
        // default false - set auto commit only if not matching
        config.addDataSourceProperty("elideSetAutoCommits", true);

        // default true - internal timers for idle calculation -> removes System.getCurrentTimeMillis call per query
        // Some platforms are slow on this, it could affect the throughput about 3% according to MySQL
        // performance gems presentation
        // In our case it can be useful to see the time in error messages
        // config.addDataSourceProperty("maintainTimeStats", false);
    }

    enum MySQLVariant {

        MYSQL("mysql"),

        MARIADB("mariadb");

        private final String jdbcPrefix;

        public static MySQLVariant fromDriver(String driver) {
            String normalizedDriver = driver.toLowerCase(Locale.ENGLISH);
            if (normalizedDriver.contains("mysql")) {
                return MYSQL;
            } else if (normalizedDriver.contains("mariadb")) {
                return MARIADB;
            }

            return null;
        }

        MySQLVariant(String jdbcPrefix) {
            this.jdbcPrefix = jdbcPrefix;
        }

        public String getJdbcPrefix() {
            return jdbcPrefix;
        }
    }
}
