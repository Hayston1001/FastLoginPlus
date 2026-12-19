/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import com.github.games647.fastlogin.core.storage.StoredProfile;

/**
 * Callback invoked after the web panel deleted a cracked player record.
 *
 * <p>Platform implementations should fire the same platform premium-toggle
 * event the {@code /flp delete} command fires, with the deleted profile and
 * {@code FastLoginPremiumToggleEvent.PremiumToggleReason.COMMAND_OTHER}. The
 * delete itself has already been committed when this callback runs; it must
 * not attempt to restore or change the row.</p>
 */
@FunctionalInterface
public interface PremiumDeleteListener {

    /**
     * Handle a committed record deletion.
     *
     * @param profile the profile that was just deleted
     */
    void onPremiumDelete(StoredProfile profile);
}
