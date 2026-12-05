/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.storage;

import java.util.UUID;

public interface AuthStorage {

    /**
     * Loads a profile with strict "not found" semantics.
     *
     * <p>Unlike {@link #loadProfile(String)}, which keeps returning a
     * placeholder profile for unknown names (a legacy login-flow contract),
     * this method returns {@code null} for unknown names - WebUI 404
     * branches must never be fed a fake profile.</p>
     *
     * @param name the player name to look up
     * @return the stored profile, or {@code null} when the name is unknown
     * @throws StorageUnavailableException when the database could not be queried
     */
    StoredProfile findProfileByName(String name);

    StoredProfile loadProfile(String name);

    /**
     * Loads the profile owning the given UUID.
     *
     * @param uuid the UUID to look up
     * @return the matching profile, or null when no row holds this UUID
     * @throws ProfileLookupException when the lookup itself failed; callers must
     *         not treat this like an unknown UUID
     */
    StoredProfile loadProfile(UUID uuid);

    void save(StoredProfile playerProfile);

    /**
     * Deletes the profile with the given name.
     *
     * @param name the player name to delete
     * @return true when a row was deleted; false when no row matched
     * @throws StorageUnavailableException when the database could not be reached
     */
    boolean deleteProfile(String name);

    void close();
}
