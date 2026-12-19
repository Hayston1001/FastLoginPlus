/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;

import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

public abstract class SQLStorage implements AuthStorage {

    protected static final String PREMIUM_TABLE = "premium";
    // Bedrock/Floodgate prefixed names can exceed the 16 characters of a Java
    // username; the declared width only documents the column, it is not enforced
    public static final int NAME_COLUMN_LENGTH = 64;

    protected static final String UUID_INDEX_NAME = "idx_premium_uuid";
    protected static final String CREATE_UUID_INDEX_STMT = "CREATE INDEX `" + UUID_INDEX_NAME + "` ON `"
            + PREMIUM_TABLE + "` (`UUID`)";
    // only MySQL/MariaDB enforce the declared width
    private static final String NAME_COLUMN = "`Name` VARCHAR(" + NAME_COLUMN_LENGTH
            + ") CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL";
    protected static final String WIDEN_NAME_COLUMN_STMT = "ALTER TABLE `" + PREMIUM_TABLE
            + "` MODIFY COLUMN " + NAME_COLUMN;

    // MySQL/MariaDB ER_DUP_KEYNAME: a concurrent start created the index first
    private static final int DUPLICATE_KEY_NAME_ERROR = 1061;

    protected static final String CREATE_TABLE_STMT = "CREATE TABLE IF NOT EXISTS `" + PREMIUM_TABLE + "` ("
            + "`UserID` INTEGER PRIMARY KEY AUTO_INCREMENT, "
            + "`UUID` CHAR(36), "
            + NAME_COLUMN + ", "
            + "`Premium` BOOLEAN NOT NULL, "
            + "`LastIp` VARCHAR(255) NOT NULL, "
            + "`LastLogin` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
            //the premium shouldn't steal the cracked account by changing the name
            + "UNIQUE (`Name`) "
            + ')';

    protected static final String ADD_FLOODGATE_COLUMN_STMT = "ALTER TABLE `" + PREMIUM_TABLE
            + "` ADD COLUMN `Floodgate` INTEGER(3)";

    // the persistent same-name cracked observation; rows that predate the column
    // read as "not observed" (NULL -> false)
    protected static final String ADD_SAME_NAME_CRACKED_COLUMN_STMT = "ALTER TABLE `" + PREMIUM_TABLE
            + "` ADD COLUMN `SameNameCracked` INTEGER(3)";

    protected static final String LOAD_BY_NAME = "SELECT * FROM `" + PREMIUM_TABLE
            + "` WHERE `Name`=? LIMIT 1";
    protected static final String LOAD_BY_UUID = "SELECT * FROM `" + PREMIUM_TABLE
            + "` WHERE `UUID`=? LIMIT 1";
    protected static final String LOAD_BY_ROW_ID = "SELECT * FROM `" + PREMIUM_TABLE
            + "` WHERE `UserID`=? LIMIT 1";
    protected static final String INSERT_PROFILE = "INSERT INTO `" + PREMIUM_TABLE
            + "` (`UUID`, `Name`, `Premium`, `Floodgate`, `SameNameCracked`, `LastIp`) "
            + "VALUES (?, ?, ?, ?, ?, ?) ";
    protected static final String SELECT_ID_BY_NAME = "SELECT `UserID` FROM `" + PREMIUM_TABLE
            + "` WHERE `Name`=?";
    // limit not necessary here, because it's unique
    protected static final String UPDATE_PROFILE = "UPDATE `" + PREMIUM_TABLE
            + "` SET `UUID`=?, `Name`=?, `Premium`=?, `Floodgate`=?, `SameNameCracked`=?, `LastIp`=?, "
            + "`LastLogin`=CURRENT_TIMESTAMP WHERE `UserID`=?";
    protected static final String DELETE_BY_NAME = "DELETE FROM `" + PREMIUM_TABLE
            + "` WHERE `Name`=?";
    // observation bookkeeping: clears only the SameNameCracked
    // column, never any other field or table
    protected static final String CLEAR_SAME_NAME_CRACKED_STMT = "UPDATE `" + PREMIUM_TABLE
            + "` SET `SameNameCracked`=0 WHERE `SameNameCracked` != 0";

    // name-level striped locks close the cross-thread
    // load-modify-save window that the per-profile saveLock cannot cover (it is
    // per StoredProfile instance, so two threads holding different instances of
    // the same row silently overwrite each other).  Callers that perform a
    // load() followed by a save() of the same row must wrap the whole window in
    // withNameLock().  The global SQLite lock stays as-is (it is the degenerate
    // case of a single stripe); MySQL has no other guard at all.
    private static final int NAME_LOCK_STRIPES = 64;
    private final ReentrantLock[] nameLocks = new ReentrantLock[NAME_LOCK_STRIPES];

    // WebUI queries - pagination and search
    protected static final String LOAD_ALL_PAGED = "SELECT * FROM `" + PREMIUM_TABLE
            + "` ORDER BY `LastLogin` DESC LIMIT ? OFFSET ?";
    // No LIMIT/OFFSET: searchProfiles() merges an offline-UUID scan on top of this
    // result, so pagination is applied in memory after the merge
    protected static final String SEARCH_BY_NAME_OR_UUID = "SELECT * FROM `" + PREMIUM_TABLE
            + "` WHERE LOWER(`Name`) LIKE LOWER(?) OR LOWER(`UUID`) LIKE LOWER(?)"
            + " ORDER BY `LastLogin` DESC";
    protected static final String COUNT_ALL = "SELECT COUNT(*) FROM `" + PREMIUM_TABLE
            + "`";
    // Cracked players have no stored UUID; their panel UUID is computed from the name.
    // This scan feeds the offline-UUID search pass in searchProfiles().
    protected static final String SELECT_UUID_LESS = "SELECT * FROM `" + PREMIUM_TABLE
            + "` WHERE `UUID` IS NULL";

    protected final Logger log;
    protected final HikariDataSource dataSource;

    public SQLStorage(Logger log, String poolName, ThreadFactory threadFactory, HikariConfig config) {
        this.log = log;
        config.setPoolName(poolName);
        if (threadFactory != null) {
            config.setThreadFactory(threadFactory);
        }

        this.dataSource = new HikariDataSource(config);

        for (int i = 0; i < nameLocks.length; i++) {
            nameLocks[i] = new ReentrantLock();
        }
    }

    /**
     * Run the action while holding the striped lock bucket of the given player
     * name.  All load-modify-save windows for the same name
     * serialize on this lock, so no lost update can occur between concurrent
     * flows (login vs. admin command vs. plugin message task).
     *
     * @param name the player name the window operates on
     * @param action the load-modify-save window to run exclusively
     * @param <T> the action result type
     * @return the action result
     */
    public <T> T withNameLock(String name, Supplier<T> action) {
        ReentrantLock lock = nameLocks[lockIndexFor(name)];
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Runnable variant of {@link #withNameLock(String, Supplier)}.
     *
     * @param name the player name the window operates on
     * @param action the load-modify-save window to run exclusively
     */
    public void withNameLock(String name, Runnable action) {
        withNameLock(name, () -> {
            action.run();
            return null;
        });
    }

    private static int lockIndexFor(String name) {
        // & strip mask keeps the index in range for negative hash codes too
        return name == null ? 0 : name.toLowerCase(Locale.ROOT).hashCode() & (NAME_LOCK_STRIPES - 1);
    }

    /**
     * Persists the fields a login owns onto the current row while holding the
     * name-level lock. The row is re-read inside the window, so a snapshot
     * loaded before the login was assembled cannot overwrite a concurrent
     * toggle, and a record deleted in the meantime is not resurrected.
     *
     * @param name           the player name the window operates on
     * @param sessionProfile the profile this login assembled before the lock
     * @param changes        the fields this login owns, applied to the persisted row
     * @return the persisted row, or null when nothing was written
     */
    public StoredProfile saveProfileLocked(String name, StoredProfile sessionProfile,
                                           Consumer<StoredProfile> changes) {
        ReentrantLock target = nameLocks[lockIndexFor(name)];
        target.lock();
        try {
            StoredProfile current = loadProfile(name);
            if (current == null) {
                // the database could not be queried: fail closed instead of
                // writing the stale snapshot
                return null;
            }
            if (current.isExistingPlayer() || !sessionProfile.isExistingPlayer()) {
                if (sessionProfile.isExistingPlayer() && current.getRowId() != sessionProfile.getRowId()) {
                    return null;
                }
                StoredProfile row = current.isExistingPlayer() ? current : sessionProfile;
                changes.accept(row);
                return saveQuietly(row) ? row : null;
            }
        } finally {
            target.unlock();
        }
        return followRename(name, sessionProfile.getRowId(), changes);
    }

    private StoredProfile followRename(String name, long id, Consumer<StoredProfile> changes) {
        StoredProfile probe = loadProfileByRowIdQuietly(id);
        if (probe == null) {
            return null;
        }
        int source = lockIndexFor(probe.getName());
        int target = lockIndexFor(name);
        ReentrantLock first = nameLocks[Math.min(source, target)];
        ReentrantLock second = nameLocks[Math.max(source, target)];
        // A caller may already hold the target stripe. Never wait in reverse order.
        if (second.isHeldByCurrentThread()) {
            if (!first.tryLock()) {
                return null;
            }
        } else {
            first.lock();
        }
        try {
            second.lock();
            try {
                StoredProfile row = loadProfileByRowIdQuietly(id);
                StoredProfile destination = loadProfile(name);
                if (row == null || !probe.getName().equals(row.getName()) || destination == null
                        || (destination.isExistingPlayer() && destination.getRowId() != id)) {
                    return null;
                }
                row.setPlayerName(name);
                changes.accept(row);
                return saveQuietly(row) ? row : null;
            } finally {
                second.unlock();
            }
        } finally {
            first.unlock();
        }
    }

    public void createTables() throws SQLException {
        // choose surrogate PK(ID), because UUID can be null for offline players
        // if UUID is always Premium UUID we would have to update offline player entries on insert
        // name cannot be PK, because it can be changed for premium players
        try (Connection con = dataSource.getConnection();
             Statement stmt = con.createStatement()) {
            stmt.executeUpdate(getCreateTableStmt());

            // add Floodgate column
            DatabaseMetaData md = con.getMetaData();
            if (isColumnMissing(con, md, "Floodgate")) {
                stmt.executeUpdate(ADD_FLOODGATE_COLUMN_STMT);
            }

            // add the same-name cracked observation column
            if (isColumnMissing(con, md, "SameNameCracked")) {
                stmt.executeUpdate(ADD_SAME_NAME_CRACKED_COLUMN_STMT);
            }

        }

        migrateSchema();
    }

    /**
     * Applies the idempotent migrations that older tables need: the UUID
     * lookup index and the widened Name column. Runs after table creation and
     * on every startup, so existing databases are upgraded in place.
     *
     * @throws SQLException when a migration could not be applied
     */
    protected void migrateSchema() throws SQLException {
        try (Connection con = dataSource.getConnection();
             Statement stmt = con.createStatement()) {
            DatabaseMetaData md = con.getMetaData();
            widenNameColumn(con, stmt, md);
            createUuidIndex(con, stmt, md);
        }
    }

    private void widenNameColumn(Connection con, Statement stmt, DatabaseMetaData md) throws SQLException {
        String widenStmt = getWidenNameColumnStmt();
        if (widenStmt == null) {
            return;
        }

        int columnSize = getColumnSize(con, md, "Name");
        if (columnSize > 0 && columnSize < NAME_COLUMN_LENGTH) {
            stmt.executeUpdate(widenStmt);
            log.info("Widened the premium Name column to VARCHAR({})", NAME_COLUMN_LENGTH);
        }
    }

    private void createUuidIndex(Connection con, Statement stmt, DatabaseMetaData md) throws SQLException {
        if (!isIndexMissing(con, md, UUID_INDEX_NAME)) {
            return;
        }

        try {
            stmt.executeUpdate(getCreateUuidIndexStmt());
            log.info("Created the premium UUID index {}", UUID_INDEX_NAME);
        } catch (SQLException ex) {
            if (ex.getErrorCode() != DUPLICATE_KEY_NAME_ERROR) {
                throw ex;
            }
            // another instance created the index between the check and the CREATE
            log.debug("The premium UUID index {} already exists", UUID_INDEX_NAME);
        }
    }

    private boolean isColumnMissing(Connection con, DatabaseMetaData metaData, String columnName)
            throws SQLException {
        try (ResultSet rs = metaData.getColumns(con.getCatalog(), null, PREMIUM_TABLE, columnName)) {
            return !rs.next();
        }
    }

    private int getColumnSize(Connection con, DatabaseMetaData metaData, String columnName) throws SQLException {
        try (ResultSet rs = metaData.getColumns(con.getCatalog(), null, PREMIUM_TABLE, columnName)) {
            return rs.next() ? rs.getInt("COLUMN_SIZE") : -1;
        }
    }

    private boolean isIndexMissing(Connection con, DatabaseMetaData metaData, String indexName)
            throws SQLException {
        try (ResultSet rs = metaData.getIndexInfo(con.getCatalog(), null, PREMIUM_TABLE, false, false)) {
            while (rs.next()) {
                String name = rs.getString("INDEX_NAME");
                if (indexName.equalsIgnoreCase(name)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Look up a profile by name with strict "not found" semantics.
     *
     * <p>{@link #loadProfile(String)} must keep returning a placeholder for
     * unknown names - the login flow relies on it. The WebUI (and any code
     * that must distinguish "unknown" from "known") uses this method
     * instead, so its 404 branches stay live and no rows are inserted for
     * unknown toggles.</p>
     *
     * @param name the player name to look up
     * @return the stored profile, or {@code null} when the name is unknown
     * @throws StorageUnavailableException when the database could not be queried
     */
    @Override
    public StoredProfile findProfileByName(String name) {
        try (Connection con = dataSource.getConnection();
             PreparedStatement loadStmt = con.prepareStatement(LOAD_BY_NAME)
        ) {
            loadStmt.setString(1, name);

            try (ResultSet resultSet = loadStmt.executeQuery()) {
                return parseResult(resultSet).orElse(null);
            }
        } catch (SQLException sqlEx) {
            log.error("Failed to query profile: {}", name, sqlEx);
            throw new StorageUnavailableException("Failed to query profile: " + name, sqlEx);
        }
    }

    @Override
    public StoredProfile loadProfile(String name) {
        try (Connection con = dataSource.getConnection();
             PreparedStatement loadStmt = con.prepareStatement(LOAD_BY_NAME)
        ) {
            loadStmt.setString(1, name);

            try (ResultSet resultSet = loadStmt.executeQuery()) {
                return parseResult(resultSet).orElseGet(() -> new StoredProfile(null, name, false,
                        FloodgateState.FALSE, ""));
            }
        } catch (SQLException sqlEx) {
            log.error("Failed to query profile: {}", name, sqlEx);
        }

        return null;
    }

    /**
     * Loads the profile owning the given UUID.
     *
     * @param uuid the UUID to look up
     * @return the matching profile, or null when no row holds this UUID
     * @throws ProfileLookupException when the database could not be queried
     */
    @Override
    public StoredProfile loadProfile(UUID uuid) {
        try (Connection con = dataSource.getConnection();
             PreparedStatement loadStmt = con.prepareStatement(LOAD_BY_UUID)) {
            loadStmt.setString(1, UUIDAdapter.toMojangId(uuid));

            try (ResultSet resultSet = loadStmt.executeQuery()) {
                return parseResult(resultSet).orElse(null);
            }
        } catch (SQLException sqlEx) {
            log.error("Failed to query profile: {}", uuid, sqlEx);
            throw new ProfileLookupException("Failed to query the profile for " + uuid, sqlEx);
        }
    }

    /**
     * Loads the row with the given id, treating an unreadable database as
     * "cannot tell": the caller writes nothing rather than guessing.
     *
     * @param rowId the surrogate primary key of the row
     * @return the row, or null when it no longer exists or could not be read
     */
    private StoredProfile loadProfileByRowIdQuietly(long rowId) {
        try (Connection con = dataSource.getConnection();
             PreparedStatement loadStmt = con.prepareStatement(LOAD_BY_ROW_ID)) {
            loadStmt.setLong(1, rowId);

            try (ResultSet resultSet = loadStmt.executeQuery()) {
                return parseResult(resultSet).orElse(null);
            }
        } catch (SQLException sqlEx) {
            log.error("Failed to query the profile row {}", rowId, sqlEx);
            return null;
        }
    }

    private Optional<StoredProfile> parseResult(ResultSet resultSet) throws SQLException {
        if (resultSet.next()) {
            return Optional.of(readCurrentRow(resultSet));
        }

        return Optional.empty();
    }

    /**
     * Read a StoredProfile from the current row without advancing the cursor.
     * Used by loadAllProfiles/searchProfiles where the caller already called rs.next().
     *
     * @param resultSet the ResultSet positioned at the current row
     * @return the StoredProfile read from the current row
     * @throws SQLException if a database access error occurs
     */
    private StoredProfile readCurrentRow(ResultSet resultSet) throws SQLException {
        long userId = resultSet.getInt("UserID");

        String name = resultSet.getString("Name");
        String storedUuid = resultSet.getString("UUID");
        UUID uuid = null;
        boolean invalid = false;
        if (storedUuid != null) {
            try {
                uuid = UUIDAdapter.parseId(storedUuid);
            } catch (IllegalArgumentException invalidUuid) {
                invalid = true;
            }
        }

        boolean premium = resultSet.getBoolean("Premium");
        // NULL (rows older than the column) reads as "not observed"
        boolean sameNameCracked = resultSet.getBoolean("SameNameCracked");
        int floodgateNum = resultSet.getInt("Floodgate");
        FloodgateState floodgate;

        // if the player wasn't migrated to the new database format
        if (resultSet.wasNull()) {
            floodgate = FloodgateState.NOT_MIGRATED;
        } else {
            floodgate = FloodgateState.fromInt(floodgateNum);
            if (floodgate == null) {
                log.warn("Unknown Floodgate value {} for UserID {}; treating as unmigrated", floodgateNum, userId);
                floodgate = FloodgateState.NOT_MIGRATED;
            }
        }

        String lastIp = resultSet.getString("LastIp");
        Instant lastLogin = readLastLogin(resultSet);
        StoredProfile profile = new StoredProfile(userId, uuid, name, premium, floodgate, lastIp, lastLogin);
        if (invalid) {
            profile.retainInvalidUuid(storedUuid);
            log.warn("Invalid UUID column for player {} (UserID {}): using no UUID; {}", name, userId,
                    premium ? "premium login and profile saves blocked until operator repair"
                            : "raw UUID preserved on password-login saves");
        }
        profile.setSameNameCracked(sameNameCracked);
        return profile;
    }

    /**
     * Read the {@code LastLogin} column as an instant.
     *
     * <p>The default keeps the driver's own TIMESTAMP conversion. SQLite
     * overrides this because its column stores UTC text without timezone
     * information.</p>
     *
     * @param resultSet the result set positioned at the current row
     * @return the last-login instant, or {@link Instant#EPOCH} when the column is null
     * @throws SQLException on a database access error
     */
    protected Instant readLastLogin(ResultSet resultSet) throws SQLException {
        java.sql.Timestamp timestamp = resultSet.getTimestamp("LastLogin");
        return timestamp == null ? Instant.EPOCH : timestamp.toInstant();
    }

    @Override
    public void save(StoredProfile playerProfile) {
        saveQuietly(playerProfile);
    }

    /**
     * Save the profile, reporting SQL failures through the return value instead
     * of silently swallowing them.  New profiles are saved with an
     * upsert so a concurrent first-time save of the same name can neither throw
     * on the UNIQUE(Name) constraint nor lose the profile.
     *
     * @param playerProfile profile to persist
     * @return true on success; false on a SQL error or a corrupt premium UUID (already logged)
     */
    public boolean saveQuietly(StoredProfile playerProfile) {
        if (playerProfile.isUuidRepairRequired()) {
            log.warn("Refusing to save corrupt premium UUID row for {} (UserID {}): operator repair required",
                    playerProfile.getName(), playerProfile.getRowId());
            return false;
        }
        try (Connection con = dataSource.getConnection()) {
            String uuid = playerProfile.getOptId().map(UUIDAdapter::toMojangId)
                    .orElse(playerProfile.getInvalidUuid());

            playerProfile.getSaveLock().lock();
            try {
                if (playerProfile.isExistingPlayer()) {
                    try (PreparedStatement saveStmt = con.prepareStatement(UPDATE_PROFILE)) {
                        saveStmt.setString(1, uuid);
                        saveStmt.setString(2, playerProfile.getName());
                        saveStmt.setBoolean(3, playerProfile.isOnlinemodePreferred());
                        saveStmt.setInt(4, playerProfile.getFloodgate().getValue());
                        saveStmt.setBoolean(5, playerProfile.isSameNameCracked());
                        saveStmt.setString(6, playerProfile.getLastIp());

                        saveStmt.setLong(7, playerProfile.getRowId());
                        saveStmt.execute();
                    }
                } else {
                    try (PreparedStatement saveStmt = con.prepareStatement(getInsertProfileStmt())) {
                        saveStmt.setString(1, uuid);

                        saveStmt.setString(2, playerProfile.getName());
                        saveStmt.setBoolean(3, playerProfile.isOnlinemodePreferred());
                        saveStmt.setInt(4, playerProfile.getFloodgate().getValue());
                        saveStmt.setBoolean(5, playerProfile.isSameNameCracked());
                        saveStmt.setString(6, playerProfile.getLastIp());

                        saveStmt.execute();
                    }
                    backfillRowId(playerProfile, con);
                }
            } finally {
                playerProfile.getSaveLock().unlock();
            }
            return true;
        } catch (SQLException ex) {
            log.error("Failed to save playerProfile {}", playerProfile, ex);
            return false;
        }
    }

    private void backfillRowId(StoredProfile playerProfile, Connection con) throws SQLException {
        // SQLite generated keys can refer to another player's last insert after ON CONFLICT DO UPDATE.
        try (PreparedStatement selectStmt = con.prepareStatement(SELECT_ID_BY_NAME)) {
            selectStmt.setString(1, playerProfile.getName());
            try (ResultSet resultSet = selectStmt.executeQuery()) {
                if (resultSet.next()) {
                    playerProfile.setRowId(resultSet.getInt(1));
                }
            }
        }
    }

    /**
     * Deletes the profile with the given name.
     *
     * @param name the player name to delete
     * @return true when a row was deleted; false when no row matched
     * @throws StorageUnavailableException when the database could not be reached
     */
    @Override
    public boolean deleteProfile(String name) {
        try (Connection con = dataSource.getConnection();
             PreparedStatement deleteStmt = con.prepareStatement(DELETE_BY_NAME)) {
            deleteStmt.setString(1, name);
            return deleteStmt.executeUpdate() > 0;
        } catch (SQLException ex) {
            log.error("Failed to delete profile: {}", name, ex);
            throw new StorageUnavailableException("Failed to delete profile: " + name, ex);
        }
    }

    /**
     * Clears every same-name cracked observation in the database.
     *
     * <p>Only the {@code SameNameCracked} column is touched — no other field,
     * row property or table. Rows without a mark (including ones older than the
     * column, which read as "not observed") are left alone.</p>
     *
     * @return the number of cleared rows; -1 when the database could not be reached
     */
    public int clearSameNameCrackedObservations() {
        try (Connection con = dataSource.getConnection();
             PreparedStatement clearStmt = con.prepareStatement(CLEAR_SAME_NAME_CRACKED_STMT)) {
            return clearStmt.executeUpdate();
        } catch (SQLException ex) {
            log.error("Failed to clear the same-name cracked observations", ex);
            return -1;
        }
    }

    /**
     * Load profiles with pagination.
     *
     * @param offset the offset (0-based)
     * @param limit  the maximum number of results
     * @return a list of stored profiles
     */
    public List<StoredProfile> loadAllProfiles(int offset, int limit) {
        List<StoredProfile> profiles = new ArrayList<>();
        try (Connection con = dataSource.getConnection();
             PreparedStatement stmt = con.prepareStatement(LOAD_ALL_PAGED)) {
            stmt.setInt(1, limit);
            stmt.setInt(2, offset);

            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    profiles.add(readCurrentRow(rs));
                }
            }
        } catch (Exception ex) {
            log.error("Failed to load profiles", ex);
            // an empty list reads as "no players" downstream - surface the outage instead
            throw new StorageUnavailableException("Failed to load profiles", ex);
        }
        return profiles;
    }

    /**
     * Combined search result: one page of matches plus the total match count.
     *
     * <p>Search and count come from a single pass because the result set is not
     * purely the SQL LIKE match - offline display UUIDs are computed (never stored),
     * so a supplementary in-memory scan can contribute rows. Counting them in a
     * separate query would desynchronize pagination.</p>
     */
    public static final class ProfileSearchResult {

        private final List<StoredProfile> profiles;
        private final int total;

        private ProfileSearchResult(List<StoredProfile> profiles, int total) {
            this.profiles = profiles;
            this.total = total;
        }

        /**
         * @return the profiles on the requested page
         */
        public List<StoredProfile> getProfiles() {
            return profiles;
        }

        /**
         * @return the total number of matching profiles across all pages
         */
        public int getTotal() {
            return total;
        }
    }

    /**
     * Search profiles by name or UUID (full or fragment) with pagination.
     *
     * <p>UUID matching is dash-insensitive: the database stores UUIDs in Mojang
     * trimmed form (no dashes - {@code UUIDAdapter.toMojangId}), while users paste
     * the dashed form. Cracked players additionally have no stored UUID at all -
     * the panel shows a computed offline UUID ({@code OfflinePlayer:<name>}, see
     * {@link StoredProfile#getDisplayUuid()}) - so when the query looks like a UUID
     * fragment, those computed UUIDs are matched in a supplementary in-memory scan
     * of the UUID-less rows.</p>
     *
     * @param query  the search query (substring match on Name, stored UUID or offline display UUID)
     * @param offset the offset (0-based)
     * @param limit  the maximum number of results per page
     * @return the matching page and the total match count
     */
    public ProfileSearchResult searchProfiles(String query, int offset, int limit) {
        String namePattern = "%" + query.toLowerCase(Locale.ROOT) + "%";
        // Normalize to the stored (trimmed, lowercase) UUID form so dashed full UUIDs
        // and dashed fragments both match the `UUID` column
        String uuidQuery = query.replace("-", "").replace(" ", "").toLowerCase(Locale.ROOT);
        String uuidPattern = "%" + uuidQuery + "%";

        // Name-keyed merge map: Name is UNIQUE, and the SQL pass and the offline-UUID
        // pass can both match the same row
        Map<String, StoredProfile> matches = new LinkedHashMap<>();

        // SQL pass over Name and the stored UUID column - no LIMIT/OFFSET here because
        // the offline-UUID pass below may contribute more rows; pagination is applied
        // after merging
        try (Connection con = dataSource.getConnection();
             PreparedStatement stmt = con.prepareStatement(SEARCH_BY_NAME_OR_UUID)) {
            stmt.setString(1, namePattern);
            stmt.setString(2, uuidPattern);

            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    StoredProfile profile = readCurrentRow(rs);
                    matches.put(profile.getName().toLowerCase(Locale.ROOT), profile);
                }
            }
        } catch (Exception ex) {
            log.error("Failed to search profiles", ex);
            // surface the outage instead of swallowing it
            throw new StorageUnavailableException("Failed to search profiles", ex);
        }

        if (isUuidFragment(uuidQuery)) {
            matches.putAll(findByOfflineUuid(uuidQuery));
        }

        List<StoredProfile> all = new ArrayList<>(matches.values());
        // Mirror the SQL ORDER BY LastLogin DESC for the merged result
        all.sort(Comparator.comparing(StoredProfile::getLastLogin,
                Comparator.nullsFirst(Comparator.naturalOrder())).reversed());

        int total = all.size();
        int from = Math.min(offset, total);
        int to = Math.min(from + limit, total);
        return new ProfileSearchResult(all.subList(from, to), total);
    }

    /**
     * Check whether a normalized query looks like a UUID fragment (hex digits only).
     *
     * @param normalizedQuery dash/space-stripped, lowercased query
     * @return true if it is long enough to be meaningful and contains only hex digits
     */
    private static boolean isUuidFragment(String normalizedQuery) {
        return normalizedQuery.length() >= 4 && normalizedQuery.matches("[0-9a-f]+");
    }

    /**
     * Match the query against computed offline UUIDs of players without a stored UUID.
     *
     * <p>Cracked (and not-yet-migrated Floodgate) players have {@code UUID = NULL};
     * the panel displays a deterministic offline UUID computed from the name, which
     * exists nowhere in the database - a plain LIKE search can therefore never find
     * them by UUID.</p>
     *
     * @param uuidQuery dash-stripped, lowercased UUID query
     * @return matching profiles keyed by lowercase name
     */
    private Map<String, StoredProfile> findByOfflineUuid(String uuidQuery) {
        Map<String, StoredProfile> found = new LinkedHashMap<>();
        try (Connection con = dataSource.getConnection();
             PreparedStatement stmt = con.prepareStatement(SELECT_UUID_LESS);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                StoredProfile profile = readCurrentRow(rs);
                String displayUuid = profile.getDisplayUuid().replace("-", "");
                if (displayUuid.contains(uuidQuery)) {
                    found.put(profile.getName().toLowerCase(Locale.ROOT), profile);
                }
            }
        } catch (Exception ex) {
            // Best-effort supplement to the SQL pass - a failure here must not lose
            // the rows the SQL pass already found
            log.error("Failed to scan offline UUIDs", ex);
        }
        return found;
    }

    /**
     * Count total profiles or profiles matching a search query.
     *
     * <p>With a query this delegates to {@link #searchProfiles(String, int, int)} so
     * the count includes exactly the same matches (including offline display UUIDs)
     * as the list endpoint.</p>
     *
     * @param query the search query, or null to count all
     * @return the count
     */
    public int countProfiles(String query) {
        if (query != null && !query.isEmpty()) {
            return searchProfiles(query, 0, 0).getTotal();
        }

        try (Connection con = dataSource.getConnection();
             PreparedStatement stmt = con.prepareStatement(COUNT_ALL);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException ex) {
            log.error("Failed to count profiles", ex);
            // surface the outage instead of reporting 0 players
            throw new StorageUnavailableException("Failed to count profiles", ex);
        }
        return 0;
    }

    /**
     * Get the database type (e.g., "sqlite", "mysql").
     *
     * @return the database type string
     */
    public String getDatabaseType() {
        return databaseType(dataSource.getJdbcUrl());
    }

    static String databaseType(String jdbcUrl) {
        if (jdbcUrl == null) {
            return "Unknown";
        }
        String url = jdbcUrl.toLowerCase(Locale.ROOT);
        if (url.startsWith("jdbc:mariadb:")) {
            return "MariaDB";
        }
        if (url.startsWith("jdbc:mysql:")) {
            return "MySQL";
        }
        return url.startsWith("jdbc:sqlite:") ? "SQLite" : "Unknown";
    }

    /**
     * SQLite has a slightly different syntax, so this will be overridden by SQLiteStorage
     * @return An SQL Statement to create the `premium` table
     */
    protected String getCreateTableStmt() {
        return CREATE_TABLE_STMT;
    }

    /**
     * Insert statement for a new profile.  Storage implementations override
     * this with an upsert so that two concurrent first-time saves for the same
     * name cannot race the UNIQUE(Name) constraint and silently lose the
     * second profile.
     *
     * @return an insert statement with six parameters
     *         (UUID, Name, Premium, Floodgate, SameNameCracked, LastIp)
     */
    protected String getInsertProfileStmt() {
        return INSERT_PROFILE;
    }

    /**
     * Index statement for UUID lookups. Implementations whose SQL dialect
     * supports {@code IF NOT EXISTS} override this.
     *
     * @return the CREATE INDEX statement for the UUID column
     */
    protected String getCreateUuidIndexStmt() {
        return CREATE_UUID_INDEX_STMT;
    }

    /**
     * Statement widening the Name column for dialects that enforce the
     * declared width. SQLite does not, so it overrides this with null.
     *
     * @return the ALTER statement, or null when the dialect needs no widening
     */
    protected String getWidenNameColumnStmt() {
        return WIDEN_NAME_COLUMN_STMT;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
