/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.PlatformPlugin;
import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.util.TimeZone;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SQLiteStorageTest {

    /**
     * The oldest server-provided SQLite driver this plugin promises to work with. It is asserted
     * against the value {@code sqliteFloorTest} swaps in (gradle/sqlite-floor.gradle), so the two
     * have to be changed together: raising the floor is a deliberate decision, and anything that
     * raises it (a dependency bot included) fails the build instead of silently dropping the
     * promise.
     */
    private static final String PROMISED_FLOOR = "3.36.0";

    @TempDir
    Path tempDir;

    private PlatformPlugin<?> plugin;
    private Logger logger;
    private SQLiteStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(PlatformPlugin.class);
        logger = mock(Logger.class);
        when(plugin.getName()).thenReturn("test");
        when(plugin.getLog()).thenReturn(logger);
        when(plugin.getPluginFolder()).thenReturn(tempDir);

        storage = openStorage();
        storage.createTables();
    }

    @AfterEach
    void tearDown() {
        if (storage != null) {
            storage.close();
        }
    }

    /**
     * Guards the classpath swap of the Gradle {@code sqliteFloorTest} task (see
     * gradle/sqlite-floor.gradle): that task re-runs the storage tests against the oldest
     * server-provided driver we promise to support. Two things can go wrong silently otherwise:
     * the exclusion of the newest driver could match nothing (the floor run would then re-test the
     * newest driver and prove nothing), and the configured value could be raised - by a dependency
     * bot or by accident - to something that is not the promised floor at all. Both are checked
     * here, and the second one against a constant of its own so it cannot agree with itself.
     *
     * @throws Exception if the SQLite driver is not on the test classpath
     */
    @Test
    void uuidLookupDistinguishesFailureFromUnknownUuid() {
        UUID unknown = UUID.randomUUID();
        assertNull(storage.loadProfile(unknown), "a UUID without a row is not a lookup failure");

        UUID stored = UUID.randomUUID();
        storage.save(new StoredProfile(stored, "Steve", true, FloodgateState.FALSE, "127.0.0.1"));
        assertNotNull(storage.loadProfile(stored));

        storage.close();
        assertThrows(ProfileLookupException.class, () -> storage.loadProfile(unknown),
                "a database error must not look like an unknown UUID");
    }

    @Test
    void findProfileByNameDistinguishesUnknownFromFailure() {
        assertNull(storage.findProfileByName("Nobody"),
                "an unknown name is not a lookup failure");

        storage.close();
        assertThrows(StorageUnavailableException.class,
                () -> storage.findProfileByName("Nobody"),
                "a database error must not look like an unknown name");
    }

    @Test
    void deleteProfileDistinguishesZeroRowsFromFailure() {
        assertFalse(storage.deleteProfile("Nobody"),
                "deleting an unknown name is a zero-row result, not a failure");

        storage.close();
        assertThrows(StorageUnavailableException.class,
                () -> storage.deleteProfile("Nobody"),
                "a database error must not look like 'nothing deleted'");
    }

    @Test
    void readsLastLoginAsUtcRegardlessOfDefaultTimeZone() throws Exception {
        // Regression: SQLite stores CURRENT_TIMESTAMP as UTC text. Parsing it in
        // the JVM default time zone shifted the instant by the local offset
        // (observed: 10:16 UTC became 02:16Z in UTC+8, displayed as 10:16).
        storage.close();
        storage = null;

        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            storage = openStorage();
            storage.createTables();

            String dbPath = tempDir.resolve("FastLogin.db").toString();
            try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                 Statement stmt = con.createStatement()) {
                stmt.execute("INSERT INTO `premium` "
                        + "(`UUID`, `Name`, `Premium`, `LastIp`, `LastLogin`) "
                        + "VALUES (NULL, 'TimeGuy', 0, '127.0.0.1', '2026-12-05 10:16:25')");
            }

            StoredProfile loaded = storage.findProfileByName("TimeGuy");
            assertNotNull(loaded);
            assertEquals(Instant.parse("2026-12-05T10:16:25Z"), loaded.getLastLogin(),
                    "the stored UTC text must be read as UTC");
            assertEquals("18:16:25",
                    loaded.getLastLogin().atZone(ZoneId.of("Asia/Shanghai")).toLocalTime().toString(),
                    "the same instant is 18:16 in UTC+8");
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void uuidIndexIsCreatedAndReassertedIdempotently() throws Exception {
        assertEquals(1, countUuidIndexes());
        storage.createTables();
        assertEquals(1, countUuidIndexes(), "a repeated startup must not duplicate the index");
    }

    @Test
    void acceptsNamesLongerThanSixteenCharacters() {
        // Bedrock/Floodgate prefix names exceed the Java username limit; SQLite
        // does not enforce the declared VARCHAR width
        String longName = ".BedrockPlayer1234";
        storage.save(new StoredProfile(null, longName, false, FloodgateState.FALSE, "127.0.0.1"));

        StoredProfile loaded = storage.loadProfile(longName);
        assertNotNull(loaded);
        assertTrue(loaded.isExistingPlayer(), "the long name must be persisted");
        assertEquals(longName, loaded.getName());
    }

    @Test
    void saveProfileLockedFollowsARename() {
        // a premium account renamed: the row keeps its id, so the login's own
        // record is still there under the previous name — the write must
        // follow it instead of being dropped as "deleted"
        storage.save(new StoredProfile(null, "Steve", true, FloodgateState.FALSE, "1.1.1.1"));
        StoredProfile renamed = storage.loadProfile("Steve");
        assertNotNull(renamed);
        renamed.setPlayerName("SteveRenamed");

        StoredProfile persisted = storage.saveProfileLocked("SteveRenamed", renamed, current -> {
            current.setSameNameCracked(false);
            current.setLastIp("4.4.4.4");
        });

        assertNotNull(persisted);
        assertEquals(renamed.getRowId(), persisted.getRowId(), "the renamed row must keep its id");
        StoredProfile loaded = storage.loadProfile("SteveRenamed");
        assertTrue(loaded.isExistingPlayer());
        assertEquals("4.4.4.4", loaded.getLastIp());
        assertFalse(storage.loadProfile("Steve").isExistingPlayer(),
                "the previous name must not keep a second row");
    }

    @Test
    void saveProfileLockedKeepsAConcurrentPremiumChange() {
        // a login assembled before the lock must not write its stale copy over
        // an operator toggle that landed in the meantime
        storage.save(new StoredProfile(null, "Steve", false, FloodgateState.FALSE, "1.1.1.1"));
        StoredProfile stale = storage.loadProfile("Steve");
        assertNotNull(stale);

        StoredProfile toggled = storage.loadProfile("Steve");
        toggled.setOnlinemodePreferred(true);
        storage.save(toggled);

        StoredProfile persisted = storage.saveProfileLocked("Steve", stale, current -> {
            current.setFloodgate(FloodgateState.LINKED);
            current.setLastIp("2.2.2.2");
        });

        assertNotNull(persisted);
        StoredProfile loaded = storage.loadProfile("Steve");
        assertTrue(loaded.isOnlinemodePreferred(), "the operator toggle must survive");
        assertEquals(FloodgateState.LINKED, loaded.getFloodgate());
        assertEquals("2.2.2.2", loaded.getLastIp());
    }

    @Test
    void saveProfileLockedDoesNotResurrectADeletedRow() {
        storage.save(new StoredProfile(null, "Steve", false, FloodgateState.FALSE, "1.1.1.1"));
        StoredProfile stale = storage.loadProfile("Steve");
        assertNotNull(stale);

        assertTrue(storage.deleteProfile("Steve"));

        assertNull(storage.saveProfileLocked("Steve", stale,
                current -> current.setLastIp("2.2.2.2")));
        assertFalse(storage.loadProfile("Steve").isExistingPlayer(),
                "a login in flight must not recreate a deleted record");
    }

    @Test
    void saveProfileLockedInsertsANewRow() {
        StoredProfile fresh = new StoredProfile(null, "NewBedrock", false, FloodgateState.LINKED, "1.1.1.1");

        StoredProfile persisted = storage.saveProfileLocked("NewBedrock", fresh,
                current -> current.setLastIp("3.3.3.3"));

        assertNotNull(persisted);
        StoredProfile loaded = storage.loadProfile("NewBedrock");
        assertTrue(loaded.isExistingPlayer());
        assertEquals(FloodgateState.LINKED, loaded.getFloodgate());
        assertEquals("3.3.3.3", loaded.getLastIp());
    }

    private int countUuidIndexes() throws Exception {
        String dbPath = tempDir.resolve("FastLogin.db").toString();
        try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement stmt = con.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM `sqlite_master` "
                     + "WHERE `type`='index' AND `name`='idx_premium_uuid'")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void driverUnderTestMatchesExpectedVersion() throws Exception {
        URL location = Class.forName("org.sqlite.JDBC").getProtectionDomain().getCodeSource().getLocation();

        String expected = System.getProperty("expected.sqlite.driver.version");
        if (expected != null) {
            assertEquals(PROMISED_FLOOR, expected, () -> "The SQLite floor moved: the test classpath was swapped to "
                    + expected + ", but the floor we promise to support is " + PROMISED_FLOOR);
            assertTrue(location.toString().contains(expected),
                    "Expected sqlite-jdbc " + expected + " on the test classpath, but the driver was loaded from "
                            + location);
        }
    }

    private SQLiteStorage openStorage() {
        return new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig());
    }

    @Test
    void manualRenameAndRollbackKeepTheListAndRecreateItsIndex() throws SQLException {
        storage.save(new StoredProfile(null, "Alex", false, FloodgateState.FALSE, "127.0.0.1"));
        storage.close();
        for (String prefix : new String[]{"lobby_", ""}) {
            String from = prefix.isEmpty() ? "lobby_premium" : "premium";
            String to = prefix + "premium";
            try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + tempDir.resolve("FastLogin.db"));
                 Statement stmt = con.createStatement()) {
                stmt.execute("BEGIN");
                stmt.execute("ALTER TABLE " + from + " RENAME TO " + to);
                stmt.execute("DROP INDEX idx_" + from + "_uuid");
                stmt.execute("COMMIT");
            }
            storage = new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig(), prefix);
            storage.createTables();
            assertNotNull(storage.findProfileByName("Alex"));
            try (Connection con = storage.dataSource.getConnection(); Statement stmt = con.createStatement()) {
                stmt.executeQuery("SELECT * FROM " + to + " INDEXED BY idx_" + to + "_uuid").close();
            }
            storage.close();
        }
    }

    @Test
    void changingOnlyPrefixCaseReopensTheSameList() throws SQLException {
        storage.close();
        storage = new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig(), "Lobby_");
        storage.createTables();
        UUID id = UUID.randomUUID();
        assertTrue(storage.saveQuietly(new StoredProfile(id, "Alex", true, FloodgateState.FALSE, "127.0.0.1")));
        storage.close();

        storage = new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig(), "lobby_");
        storage.createTables();
        assertEquals(id, storage.findProfileByName("Alex").getId());
    }

    @Test
    void prefixesIsolateWritesAndPanelQueries() throws Exception {
        SQLiteStorage first = new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig(), "a1");
        SQLiteStorage second = new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig(), "a_");
        try {
            first.createTables();
            second.createTables();
            second.createTables();
            assertIsolated(first, second);
            assertEquals(0, storage.countProfiles(""));
        } finally {
            second.close();
            first.close();
        }
    }

    static void assertIsolated(SQLStorage first, SQLStorage second) {
        UUID id = UUID.randomUUID();
        assertTrue(first.saveQuietly(new StoredProfile(id, "Alex", true, FloodgateState.FALSE, "127.0.0.1")));
        assertNull(second.loadProfile(id));
        assertNull(second.findProfileByName("Alex"));
        assertTrue(second.saveQuietly(new StoredProfile(null, "Alex", false, FloodgateState.FALSE, "127.0.0.2")));
        assertTrue(second.saveQuietly(new StoredProfile(null, "Alex", false, FloodgateState.FALSE, "127.0.0.3")));
        assertEquals(1, second.countProfiles(""));
        StoredProfile row = second.findProfileByName("Alex");
        assertEquals("127.0.0.3", row.getLastIp());
        row.setSameNameCracked(true);
        assertTrue(second.saveQuietly(row));
        assertEquals(0, first.clearSameNameCrackedObservations());
        assertEquals(1, second.clearSameNameCrackedObservations());
        assertTrue(second.saveQuietly(new StoredProfile(null, "Alex2", false, FloodgateState.FALSE, "127.0.0.4")));
        assertEquals(2, second.searchProfiles("alex", 1, 1).getTotal());
        assertEquals("Alex", second.loadAllProfiles(1, 1).get(0).getName());
        assertEquals(0, first.countProfiles("Alex2"));
        assertTrue(second.deleteProfile("Alex"));
        assertNull(second.findProfileByName("Alex"));
        assertEquals(id, first.loadProfile("Alex").getId());
    }

    @Test
    void prefixedRebuildRollsBackAndRetriesWithoutTouchingOtherTables() throws Exception {
        SQLiteStorage target = new SQLiteStorage(plugin, "{pluginDir}/FastLogin.db", new HikariConfig(), "game_");
        try (Connection con = storage.dataSource.getConnection(); Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE premium_old (saved INTEGER)");
            stmt.execute("CREATE TABLE game_premium (UserID INTEGER PRIMARY KEY, UUID CHAR(36), "
                    + "Name TEXT UNIQUE, Premium BOOLEAN, LastIp TEXT, LastLogin TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            stmt.execute("INSERT INTO game_premium (Name, Premium, LastIp) VALUES "
                    + "('Steve', 0, 'localhost'), ('steve', 1, 'localhost'), ('Alex', 0, NULL)");
            assertThrows(SQLException.class, target::createTables);
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM game_premium")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }
            stmt.execute("UPDATE game_premium SET LastIp='localhost' WHERE LastIp IS NULL");
            target.createTables();
            target.createTables();
            assertEquals(2, target.countProfiles(""));
            assertTrue(target.loadProfile("STEVE").isPremium());
            assertEquals(1, target.countProfiles(target.loadProfile("Alex").getDisplayUuid()));
            stmt.executeQuery("SELECT saved FROM premium_old").close();
            stmt.executeQuery("SELECT * FROM game_premium INDEXED BY idx_game_premium_uuid").close();
        } finally {
            target.close();
        }
    }

    @Test
    void loadsProfileCaseInsensitive() {
        StoredProfile profile = new StoredProfile(null, "Steve", true, FloodgateState.FALSE, "127.0.0.1");
        storage.save(profile);

        // "Steve" and "steve" are the same Minecraft account: lookup must hit the same row
        StoredProfile loaded = storage.loadProfile("steve");

        assertNotNull(loaded);
        assertEquals(profile.getRowId(), loaded.getRowId());
        assertTrue(loaded.isOnlinemodePreferred());
        assertEquals("Steve", loaded.getName());
    }

    @Test
    void rejectsCaseVariantDuplicate() {
        storage.save(new StoredProfile(null, "Steve", true, FloodgateState.FALSE, "127.0.0.1"));

        // A second row differing only by case would split the player into premium + cracked
        // identities. UNIQUE(Name) with COLLATE NOCASE must reject the insert.
        storage.save(new StoredProfile(null, "steve", false, FloodgateState.FALSE, "127.0.0.1"));

        StoredProfile loaded = storage.loadProfile("steve");
        assertNotNull(loaded);
        assertEquals("Steve", loaded.getName());
        assertTrue(loaded.isOnlinemodePreferred());
    }

    @Test
    void migratesLegacyCaseSensitiveTable() throws Exception {
        storage.close();
        storage = null;

        // Remove the database created in setUp so we can simulate a pre-collation schema
        String dbPath = tempDir.resolve("FastLogin.db").toString();
        Files.deleteIfExists(Paths.get(dbPath));
        Files.deleteIfExists(Paths.get(dbPath + "-wal"));
        Files.deleteIfExists(Paths.get(dbPath + "-shm"));

        try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE `premium` ("
                    + "`UserID` INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "`UUID` CHAR(36), "
                    + "`Name` VARCHAR(16) NOT NULL, "
                    + "`Premium` BOOLEAN NOT NULL, "
                    + "`LastIp` VARCHAR(255) NOT NULL, "
                    + "`LastLogin` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "`Floodgate` INTEGER(3), "
                    + "UNIQUE (`Name`))");
            stmt.execute("INSERT INTO `premium` (`UUID`, `Name`, `Premium`, `LastIp`, `Floodgate`) "
                    + "VALUES (NULL, 'Steve', 1, '127.0.0.1', 0)");
        }

        storage = openStorage();
        storage.createTables();

        // Data must survive the rebuild, and lookups must now be case-insensitive
        StoredProfile loaded = storage.loadProfile("steve");
        assertNotNull(loaded);
        assertEquals("Steve", loaded.getName());
        assertTrue(loaded.isOnlinemodePreferred());

        // Migration must be logged: start (info) and completion (info)
        verify(logger).info("Migrating {} to case-insensitive Name collation (COLLATE NOCASE)", "premium");
        verify(logger).info("Migrated {} to case-insensitive Name collation (COLLATE NOCASE)", "premium");

        // the rebuild drops the old table with its indexes; the UUID index must be re-created
        assertEquals(1, countUuidIndexes(), "the rebuilt table must carry the UUID index");
    }

    @Test
    void migrationIsIdempotent() throws Exception {
        // Subsequent startup calls must not rebuild the table again (or lose data)
        storage.createTables();
        storage.createTables();

        storage.save(new StoredProfile(null, "Steve", true, FloodgateState.FALSE, "127.0.0.1"));
        assertNotNull(storage.loadProfile("steve"));
    }

    @Test
    void roundTripsSameNameCrackedObservation() {
        StoredProfile observed = new StoredProfile(null, "Steve", false, FloodgateState.FALSE, "127.0.0.1");
        observed.setSameNameCracked(true);
        storage.save(observed);

        StoredProfile loaded = storage.loadProfile("steve");
        assertNotNull(loaded);
        assertTrue(loaded.isSameNameCracked(), "the same-name cracked observation must survive the round trip");

        StoredProfile plain = new StoredProfile(null, "Alex", false, FloodgateState.FALSE, "127.0.0.1");
        storage.save(plain);
        assertFalse(storage.loadProfile("alex").isSameNameCracked());
    }

    @Test
    void reconciliationClearsMarksWhenTheFallbackIsDisabled() {
        // the config can change while the server is down: startup (or a reload)
        // with secondAttemptCracked=false must clear the marks
        UUID premiumUuid = UUID.randomUUID();
        StoredProfile marked = new StoredProfile(premiumUuid, "Steve", true, FloodgateState.FALSE, "1.1.1.1");
        marked.setSameNameCracked(true);
        storage.save(marked);
        storage.save(new StoredProfile(null, "Alex", false, FloodgateState.FALSE, "2.2.2.2"));

        com.github.games647.fastlogin.core.shared.FastLoginCore.reconcileSameNameCracked(
                storage, false, logger);

        StoredProfile reloaded = storage.loadProfile("steve");
        assertFalse(reloaded.isSameNameCracked(), "startup with the fallback off clears the marks");
        assertEquals(premiumUuid, reloaded.getId(), "only the observation column is touched");
        assertTrue(reloaded.isOnlinemodePreferred(), "only the observation column is touched");
        assertEquals("1.1.1.1", reloaded.getLastIp(), "only the observation column is touched");
    }

    @Test
    void reconciliationKeepsMarksWhenTheFallbackIsEnabled() {
        StoredProfile marked = new StoredProfile(null, "Steve", false, FloodgateState.FALSE, "1.1.1.1");
        marked.setSameNameCracked(true);
        storage.save(marked);

        com.github.games647.fastlogin.core.shared.FastLoginCore.reconcileSameNameCracked(
                storage, true, logger);

        assertTrue(storage.loadProfile("steve").isSameNameCracked(),
                "startup with the fallback enabled must not touch the marks");
    }

    @Test
    void migratesTableWithoutSameNameCrackedColumn() throws Exception {
        // Databases that predate the observation column get it added; their rows
        // read as "not observed" (old-data compatibility)
        storage.close();
        storage = null;

        String dbPath = tempDir.resolve("FastLogin.db").toString();
        Files.deleteIfExists(Paths.get(dbPath));
        Files.deleteIfExists(Paths.get(dbPath + "-wal"));
        Files.deleteIfExists(Paths.get(dbPath + "-shm"));

        try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE `premium` ("
                    + "`UserID` INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "`UUID` CHAR(36), "
                    + "`Name` VARCHAR(16) COLLATE NOCASE NOT NULL, "
                    + "`Premium` BOOLEAN NOT NULL, "
                    + "`LastIp` VARCHAR(255) NOT NULL, "
                    + "`LastLogin` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "`Floodgate` INTEGER(3), "
                    + "UNIQUE (`Name`))");
            stmt.execute("INSERT INTO `premium` (`UUID`, `Name`, `Premium`, `LastIp`, `Floodgate`) "
                    + "VALUES (NULL, 'Steve', 1, '127.0.0.1', 0)");
        }

        storage = openStorage();
        storage.createTables();

        StoredProfile loaded = storage.loadProfile("steve");
        assertNotNull(loaded);
        assertTrue(loaded.isOnlinemodePreferred());
        assertFalse(loaded.isSameNameCracked(),
                "rows older than the column read as 'not observed'");
    }

    @Test
    void migratesTableWithoutFloodgateColumn() throws Exception {
        // Even older databases predate the Floodgate column; createTables() must add it
        // (ADD_FLOODGATE_COLUMN_STMT) before the migration copies rows.
        storage.close();
        storage = null;

        String dbPath = tempDir.resolve("FastLogin.db").toString();
        Files.deleteIfExists(Paths.get(dbPath));
        Files.deleteIfExists(Paths.get(dbPath + "-wal"));
        Files.deleteIfExists(Paths.get(dbPath + "-shm"));

        try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE `premium` ("
                    + "`UserID` INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "`UUID` CHAR(36), "
                    + "`Name` VARCHAR(16) NOT NULL, "
                    + "`Premium` BOOLEAN NOT NULL, "
                    + "`LastIp` VARCHAR(255) NOT NULL, "
                    + "`LastLogin` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "UNIQUE (`Name`))");
            stmt.execute("INSERT INTO `premium` (`UUID`, `Name`, `Premium`, `LastIp`) "
                    + "VALUES (NULL, 'Steve', 1, '127.0.0.1')");
        }

        storage = openStorage();
        storage.createTables();

        StoredProfile loaded = storage.loadProfile("steve");
        assertNotNull(loaded);
        assertEquals("Steve", loaded.getName());
        assertTrue(loaded.isOnlinemodePreferred());
        // Floodgate column must exist on the migrated table; unset rows are NOT_MIGRATED, not TRUE
        assertEquals(FloodgateState.NOT_MIGRATED, loaded.getFloodgate());
    }

    @Test
    void migrationDeduplicatesCaseVariants() throws Exception {
        // A case-sensitive database can legitimately hold "Steve" (premium) and "steve" (cracked)
        // as two rows. After migration only one row may survive — premium must win.
        storage.close();
        storage = null;

        String dbPath = tempDir.resolve("FastLogin.db").toString();
        Files.deleteIfExists(Paths.get(dbPath));
        Files.deleteIfExists(Paths.get(dbPath + "-wal"));
        Files.deleteIfExists(Paths.get(dbPath + "-shm"));

        try (Connection con = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TABLE `premium` ("
                    + "`UserID` INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "`UUID` CHAR(36), "
                    + "`Name` VARCHAR(16) NOT NULL, "
                    + "`Premium` BOOLEAN NOT NULL, "
                    + "`LastIp` VARCHAR(255) NOT NULL, "
                    + "`LastLogin` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "`Floodgate` INTEGER(3), "
                    + "UNIQUE (`Name`))");
            // Both rows may even carry the same premium UUID (the same player joined twice)
            stmt.execute("INSERT INTO `premium` (`UUID`, `Name`, `Premium`, `LastIp`, `Floodgate`) "
                    + "VALUES (NULL, 'Steve', 1, '1.1.1.1', 0)");
            stmt.execute("INSERT INTO `premium` (`UUID`, `Name`, `Premium`, `LastIp`, `Floodgate`) "
                    + "VALUES (NULL, 'steve', 0, '2.2.2.2', 0)");
        }

        storage = openStorage();
        storage.createTables();

        StoredProfile loaded = storage.loadProfile("steve");
        assertNotNull(loaded);
        assertEquals("Steve", loaded.getName());
        assertTrue(loaded.isOnlinemodePreferred());

        // Dropped rows must be reported: 2 case-variant rows -> 1 kept
        verify(logger).warn(anyString(), eq(1));
    }

    @Test
    void unknownFloodgateRemainsUnmigratedAndCanBeSaved() throws Exception {
        storage.save(new StoredProfile(null, "Steve", false, FloodgateState.FALSE, ""));
        try (Connection con = storage.dataSource.getConnection();
             Statement stmt = con.createStatement()) {
            stmt.executeUpdate("UPDATE premium SET Floodgate=42");
        }
        StoredProfile row = storage.loadProfile("Steve");
        assertEquals(FloodgateState.NOT_MIGRATED, row.getFloodgate());
        assertFalse(row.isFloodgateMigrated());
        assertTrue(storage.saveQuietly(row));
        assertFalse(storage.loadProfile("Steve").isFloodgateMigrated());
    }

    @Test
    void failedSaveLogsOnlyTheNameInsteadOfTheProfileWithLastIp() throws Exception {
        StoredProfile row = new StoredProfile(null, "Steve", false, FloodgateState.FALSE, "192.0.2.1");
        try (Connection con = storage.dataSource.getConnection();
             Statement stmt = con.createStatement()) {
            stmt.executeUpdate("CREATE TRIGGER reject_save BEFORE INSERT ON premium "
                    + "BEGIN SELECT RAISE(ABORT, 'write rejected'); END");
        }
        assertFalse(storage.saveQuietly(row));
        verify(logger).error(eq("Failed to save profile for {}"), eq("Steve"), any(SQLException.class));
    }

    @Test
    void updatingDeletedProfileFails() {
        StoredProfile row = new StoredProfile(null, "Steve", false, FloodgateState.FALSE, "");
        assertTrue(storage.saveQuietly(row));
        assertTrue(storage.deleteProfile("Steve"));
        assertFalse(storage.saveQuietly(row));
        assertNull(storage.findProfileByName("Steve"));
    }

    @Test
    void searchPaginatesWithStableTiesAndCountsOnlyMatchingRows() throws Exception {
        for (String name : new String[]{"Alex1", "Alex2", "Alex3", "Other"}) {
            storage.save(new StoredProfile(null, name, false, FloodgateState.FALSE, ""));
        }
        try (Connection con = storage.dataSource.getConnection();
             Statement stmt = con.createStatement()) {
            stmt.executeUpdate("UPDATE premium SET LastLogin='2020-01-01 10:00:00'");
            // Keep the login connection checked out while the panel reads the same file.
            SQLStorage.ProfileSearchResult page = storage.searchProfiles("ALEX", 1, 1);
            assertEquals(3, page.getTotal());
            assertEquals(1, page.getProfiles().size());
            assertEquals("Alex2", page.getProfiles().get(0).getName());
            assertEquals(3, storage.countProfiles("alex"));
            assertEquals(4, storage.countProfiles(null));
            assertEquals(3, storage.searchProfiles("alex", 0, 0).getTotal());
            assertTrue(storage.searchProfiles("alex", Integer.MAX_VALUE, 2).getProfiles().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> storage.searchProfiles("alex", 0, -1));
        }
    }

    @Test
    void offlineSearchBackfillsInBatchesAndFollowsChangesWithoutChangingIdentity() throws Exception {
        try (Connection con = storage.dataSource.getConnection();
             Statement stmt = con.createStatement()) {
            stmt.executeUpdate("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<257) "
                    + "INSERT INTO premium (Name, Premium, LastIp) SELECT 'User'||i, 0, '' FROM n");
        }
        storage.createTables();
        storage.createTables();
        StoredProfile row = storage.loadProfile("User257");
        String before = row.getDisplayUuid();
        assertEquals(1, storage.countProfiles(before));
        assertNull(storage.loadProfile(UUID.fromString(before)));
        row.setPlayerName("Renamed");
        assertTrue(storage.saveQuietly(row));
        String after = row.getDisplayUuid();
        assertEquals(0, storage.countProfiles(before));
        assertEquals(1, storage.countProfiles(after));
        row.setId(UUID.randomUUID());
        assertTrue(storage.saveQuietly(row));
        assertEquals(0, storage.countProfiles(after));
        assertEquals(1, storage.countProfiles(row.getDisplayUuid()));
    }

    @Test
    void searchFindsDashedFullUuid() {
        // The DB stores UUIDs in trimmed Mojang form (no dashes); a user pastes the
        // dashed form into the panel search. It must still match.
        UUID uuid = UUID.fromString("08c85864-b91b-3ebc-a6ab-f95e7449c594");
        storage.save(new StoredProfile(uuid, "PremiumGuy", true, FloodgateState.FALSE, "127.0.0.1"));

        SQLStorage.ProfileSearchResult result =
                storage.searchProfiles("08c85864-b91b-3ebc-a6ab-f95e7449c594", 0, 20);

        assertEquals(1, result.getTotal());
        assertEquals("PremiumGuy", result.getProfiles().get(0).getName());
    }

    @Test
    void searchFindsUuidFragment() {
        UUID uuid = UUID.fromString("08c85864-b91b-3ebc-a6ab-f95e7449c594");
        storage.save(new StoredProfile(uuid, "PremiumGuy", true, FloodgateState.FALSE, "127.0.0.1"));

        // Dashed + mixed-case fragment of the stored trimmed UUID
        SQLStorage.ProfileSearchResult result = storage.searchProfiles("b91b-3E", 0, 20);

        assertEquals(1, result.getTotal());
        assertEquals("PremiumGuy", result.getProfiles().get(0).getName());
    }

    @Test
    void searchFindsCrackedPlayerByDisplayUuid() {
        // Cracked rows keep UUID = NULL; only panel queries use the cached offline UUID.
        storage.save(new StoredProfile(null, "Alex", false, FloodgateState.FALSE, "10.0.0.5"));
        String displayUuid = storage.loadProfile("Alex").getDisplayUuid();

        SQLStorage.ProfileSearchResult full = storage.searchProfiles(displayUuid, 0, 20);
        assertEquals(1, full.getTotal());
        assertEquals("Alex", full.getProfiles().get(0).getName());

        String fragment = displayUuid.replace("-", "").substring(0, 8);
        SQLStorage.ProfileSearchResult frag = storage.searchProfiles(fragment, 0, 20);
        assertEquals(1, frag.getTotal());
        assertEquals("Alex", frag.getProfiles().get(0).getName());
    }

    @Test
    void searchUuidLikeMissStaysEmpty() {
        // A UUID-shaped query with no match must report an empty page, not blow up
        storage.save(new StoredProfile(null, "Steve", true, FloodgateState.FALSE, "127.0.0.1"));

        SQLStorage.ProfileSearchResult result = storage.searchProfiles("0000ffff", 0, 20);

        assertEquals(0, result.getTotal());
        assertTrue(result.getProfiles().isEmpty());
    }
}
