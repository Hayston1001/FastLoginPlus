/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import org.slf4j.Logger;

import java.util.function.Consumer;

/**
 * Shared profile persistence for proxy admission and post-login confirmation.
 */
public final class LoginProfilePersistence {

    private LoginProfilePersistence() {
    }

    /**
     * Saves the proxy-side login profile before the player may enter a backend.
     * A failed write is retried once; if both attempts fail, the supplied
     * denial action is invoked and the player must not be admitted.
     *
     * @param storage the database storage
     * @param logger the plugin logger
     * @param session the login session whose profile is saved
     * @param playerName the player name for the locked save
     * @param onlineMode whether this connection is a verified online-mode session
     * @param deny invoked when the profile could not be saved
     * @return true when no save was required or the profile was persisted
     */
    public static boolean saveBeforeAdmission(SQLStorage storage, Logger logger, LoginSession session,
                                              String playerName, boolean onlineMode, Runnable deny) {
        StoredProfile playerProfile = session.getProfile();
        if (playerProfile == null) {
            return true;
        }

        Consumer<StoredProfile> changes;
        if (onlineMode) {
            changes = current -> {
                if (!session.isBedrockVerified()) {
                    current.setId(session.getUuid());
                    current.setSameNameCracked(false);
                }
                current.setFloodgate(playerProfile.getFloodgate());
                current.setLastIp(playerProfile.getLastIp());
            };
        } else {
            changes = current -> {
                current.setFloodgate(playerProfile.getFloodgate());
                current.setLastIp(playerProfile.getLastIp());
            };
        }

        StoredProfile persisted = saveWithRetry(storage, logger, playerName, playerProfile, changes);
        if (persisted == null) {
            deny.run();
            return false;
        }
        session.markProfileSavedBeforeAdmission(persisted);
        return true;
    }

    /**
     * Persists the session profile with one retry for transient storage failures.
     * Returns null when both attempts fail; the caller decides how to refuse the login.
     *
     * @param storage the storage to persist the record with
     * @param logger the plugin logger
     * @param playerName the player name for the locked save
     * @param sessionProfile the profile snapshot assembled by the login
     * @param changes the changes applied to the current stored row
     * @return the persisted profile, or null when both attempts fail
     */
    public static StoredProfile saveWithRetry(SQLStorage storage, Logger logger, String playerName,
                                              StoredProfile sessionProfile, Consumer<StoredProfile> changes) {
        StoredProfile persisted = storage.saveProfileLocked(playerName, sessionProfile, changes);
        if (persisted != null) {
            return persisted;
        }
        logger.warn("Retrying profile save for {} after failure", playerName);
        persisted = storage.saveProfileLocked(playerName, sessionProfile, changes);
        if (persisted != null) {
            return persisted;
        }
        logger.error("Failed to save profile for {} after retry; disconnecting player", playerName);
        return null;
    }
}
