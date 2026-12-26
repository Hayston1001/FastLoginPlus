/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import static com.github.games647.fastlogin.core.storage.SQLStorage.NAME_COLUMN_LENGTH;

final class ProfileStatements {

    private static final String NAME_COLUMN = "`Name` VARCHAR(" + NAME_COLUMN_LENGTH
            + ") CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL";
    private static final String PAGE_ORDER = " ORDER BY `LastLogin` DESC, `UserID` DESC LIMIT ? OFFSET ?";
    private static final String SEARCH_FILTER = " WHERE LOWER(`Name`) LIKE LOWER(?) OR LOWER(`UUID`) LIKE ?"
            + " OR (`UUID` IS NULL AND `OfflineUUID` LIKE ?)";

    final String table;
    final String uuidIndex;
    final String createUuidIndex;
    final String widenNameColumn;
    final String createTable;
    final String addFloodgateColumn;
    final String addSameNameCrackedColumn;
    final String loadByName;
    final String loadByUuid;
    final String loadByRowId;
    final String insertProfile;
    final String selectIdByName;
    final String updateProfile;
    final String deleteByName;
    final String clearSameNameCracked;
    final String loadAllPaged;
    final String countAll;
    final String search;
    final String countMatches;

    ProfileStatements(String prefix) {
        if (!SQLStorage.isValidTablePrefix(prefix)) {
            throw new IllegalArgumentException("Invalid table-prefix");
        }
        table = prefix + "premium";
        uuidIndex = "idx_" + table + "_uuid";
        createUuidIndex = "CREATE INDEX `" + uuidIndex + "` ON `"
                + table + "` (`UUID`)";
        widenNameColumn = "ALTER TABLE `" + table
                + "` MODIFY COLUMN " + NAME_COLUMN;
        createTable = "CREATE TABLE IF NOT EXISTS `" + table + "` ("
                + "`UserID` INTEGER PRIMARY KEY AUTO_INCREMENT, "
                + "`UUID` CHAR(36), "
                + NAME_COLUMN + ", "
                + "`Premium` BOOLEAN NOT NULL, "
                + "`LastIp` VARCHAR(255) NOT NULL, "
                + "`LastLogin` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                //the premium shouldn't steal the cracked account by changing the name
                + "UNIQUE (`Name`) "
                + ')';
        addFloodgateColumn = "ALTER TABLE `" + table
                + "` ADD COLUMN `Floodgate` INTEGER(3)";
        addSameNameCrackedColumn = "ALTER TABLE `" + table
                + "` ADD COLUMN `SameNameCracked` INTEGER(3)";
        loadByName = "SELECT * FROM `" + table
                + "` WHERE `Name`=? LIMIT 1";
        loadByUuid = "SELECT * FROM `" + table
                + "` WHERE `UUID`=? LIMIT 1";
        loadByRowId = "SELECT * FROM `" + table
                + "` WHERE `UserID`=? LIMIT 1";
        insertProfile = "INSERT INTO `" + table
                + "` (`UUID`, `Name`, `Premium`, `Floodgate`, `SameNameCracked`, `LastIp`, `OfflineUUID`) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?) ";
        selectIdByName = "SELECT `UserID` FROM `" + table
                + "` WHERE `Name`=?";
        updateProfile = "UPDATE `" + table
                + "` SET `UUID`=?, `Name`=?, `Premium`=?, `Floodgate`=?, `SameNameCracked`=?, `LastIp`=?, "
                + "`OfflineUUID`=?, `LastLogin`=CURRENT_TIMESTAMP WHERE `UserID`=?";
        deleteByName = "DELETE FROM `" + table
                + "` WHERE `Name`=?";
        clearSameNameCracked = "UPDATE `" + table
                + "` SET `SameNameCracked`=0 WHERE `SameNameCracked` != 0";
        loadAllPaged = "SELECT * FROM `" + table + "`" + PAGE_ORDER;
        countAll = "SELECT COUNT(*) FROM `" + table + "`";
        search = "SELECT * FROM `" + table + "`" + SEARCH_FILTER + PAGE_ORDER;
        countMatches = countAll + SEARCH_FILTER;
    }
}
