/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.concurrent.CompletableFuture;

import com.github.games647.fastlogin.core.shared.PremiumToggleResult;

/**
 * Callback invoked when a player's premium status is toggled via the WebUI.
 *
 * <p>Platform implementations perform the <b>complete</b> toggle operation —
 * the same flow used by the {@code /premium} and {@code /cracked} commands:</p>
 * <ul>
 * <li>Behind a proxy: relay a {@code ChangePremiumMessage} to the proxy
 *     (queueing the toggle when no player is online to relay it), so the
 *     proxy updates its database, resolves the Mojang UUID for premium
 *     activations, fires the premium toggle event and kicks the player.</li>
 * <li>Without a proxy: update the local database, fire the toggle event and
 *     kick the player (per {@code kick-toggle}).</li>
 * </ul>
 *
 * <p>When a listener is registered, {@code PlayerApiHandler} delegates the
 * whole operation to it and never writes the database itself. The returned
 * future must complete exactly once with a definite result; never return
 * {@code null}.</p>
 */
@FunctionalInterface
public interface PremiumToggleListener {

    /**
     * Performs the premium toggle for the given player.
     *
     * @param playerName the player's name
     * @param premium    {@code true} if the player should be set to premium
     *                   (online mode), {@code false} if set to cracked
     *                   (offline mode)
     * @return a future completed with the confirmed toggle outcome
     */
    CompletableFuture<PremiumToggleResult> onPremiumToggle(String playerName, boolean premium);
}
