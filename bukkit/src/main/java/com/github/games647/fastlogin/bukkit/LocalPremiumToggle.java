/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import java.util.concurrent.CompletableFuture;

import com.github.games647.fastlogin.bukkit.event.BukkitFastLoginPremiumToggleEvent;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Kick;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Reason;
import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.slf4j.Logger;

/**
 * Local (no proxy) premium toggle used by the web panel.
 *
 * <p>Mirrors the standalone {@code /premium} and {@code /cracked} command
 * paths: profile update under the name-level lock, premium toggle event and
 * kick when {@code kick-toggle} is enabled.</p>
 */
final class LocalPremiumToggle {

    private LocalPremiumToggle() {
        // utility class
    }

    /**
     * Toggle the player's premium state in the local database.
     *
     * <p>The returned future completes exactly once with a definite result.
     * A failed save is never reported as success, and a kick that was only
     * scheduled is reported as {@link Kick#SCHEDULED} instead of pretending
     * it already happened.</p>
     *
     * @param plugin     the Bukkit plugin instance
     * @param playerName the player name to toggle
     * @param premium    {@code true} to set premium, {@code false} for cracked
     * @return a future completed with the toggle outcome
     */
    static CompletableFuture<PremiumToggleResult> perform(FastLoginBukkit plugin, String playerName,
                                                          boolean premium) {
        CompletableFuture<PremiumToggleResult> result = new CompletableFuture<>();
        FastLoginCore<Player, CommandSender, FastLoginBukkit> core = plugin.getCore();
        SQLStorage storage = core.getStorage();
        Logger logger = plugin.getLog();
        if (storage == null) {
            logger.warn("Cannot toggle premium state for {}: no local storage backend", playerName);
            result.complete(PremiumToggleResult.failed(Reason.NO_STORAGE));
            return result;
        }

        try {
            if (!premium) {
                // /flp cracked also clears the auth plugin's premium marker
                plugin.clearPremiumAccount(playerName);
            }
        } catch (RuntimeException ex) {
            logger.error("Failed to clear the premium account for {}", playerName, ex);
            result.complete(PremiumToggleResult.failed(Reason.INTERNAL));
            return result;
        }

        // Run the whole load-modify-save window under the name-level striped
        // lock, exactly like the /premium and /cracked command paths, so a
        // concurrent login flow cannot interleave.
        try {
            plugin.getScheduler().runAsync(() -> runLocked(plugin, core, storage, playerName, premium,
                    logger, result));
        } catch (RuntimeException ex) {
            logger.error("Failed to schedule the premium toggle for {}", playerName, ex);
            result.complete(PremiumToggleResult.failed(Reason.INTERNAL));
        }
        return result;
    }

    private static void runLocked(FastLoginBukkit plugin,
                                  FastLoginCore<Player, CommandSender, FastLoginBukkit> core,
                                  SQLStorage storage, String playerName, boolean premium,
                                  Logger logger, CompletableFuture<PremiumToggleResult> result) {
        try {
            storage.withNameLock(playerName, () -> {
                StoredProfile profile;
                try {
                    // strict lookup - unknown players stay unknown, never insert a row
                    profile = storage.findProfileByName(playerName);
                } catch (StorageUnavailableException ex) {
                    logger.error("Cannot toggle premium state for {}: database query failed", playerName, ex);
                    result.complete(PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE));
                    return;
                }
                if (profile == null) {
                    logger.warn("Cannot toggle premium state for {}: player not found", playerName);
                    result.complete(PremiumToggleResult.failed(Reason.NOT_FOUND));
                    return;
                }

                if (premium) {
                    if (profile.isOnlinemodePreferred()) {
                        result.complete(PremiumToggleResult.noop());
                        return;
                    }
                    // an explicit consent supersedes any same-name cracked observation
                    profile.setOnlinemodePreferred(true);
                    profile.setSameNameCracked(false);
                } else {
                    // already fully cracked: no consent, no premium UUID and no
                    // same-name cracked observation left to clear
                    if (!profile.isOnlinemodePreferred() && profile.getId() == null
                            && !profile.isSameNameCracked()) {
                        result.complete(PremiumToggleResult.noop());
                        return;
                    }
                    profile.setOnlinemodePreferred(false);
                    profile.setId(null);
                    profile.setSameNameCracked(false);
                }

                if (!storage.saveQuietly(profile)) {
                    logger.error("Failed to save the premium toggle for {}; the database rejected"
                            + " the update", playerName);
                    result.complete(PremiumToggleResult.failed(Reason.SAVE_FAILED));
                    return;
                }

                plugin.getServer().getPluginManager().callEvent(new BukkitFastLoginPremiumToggleEvent(
                        plugin.getServer().getConsoleSender(), profile, PremiumToggleReason.COMMAND_OTHER));

                scheduleKick(plugin, core, playerName, premium, logger, result);
            });
        } catch (StorageUnavailableException ex) {
            logger.error("Cannot toggle premium state for {}: database unavailable", playerName, ex);
            result.complete(PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE));
        } catch (RuntimeException ex) {
            logger.error("Unexpected failure while toggling premium state for {}", playerName, ex);
            result.complete(PremiumToggleResult.failed(Reason.INTERNAL));
        }
    }

    private static void scheduleKick(FastLoginBukkit plugin,
                                     FastLoginCore<Player, CommandSender, FastLoginBukkit> core,
                                     String playerName, boolean premium, Logger logger,
                                     CompletableFuture<PremiumToggleResult> result) {
        if (!core.getConfig().getBoolean("kick-toggle")) {
            result.complete(PremiumToggleResult.success(Kick.DISABLED));
            return;
        }

        Player target = plugin.getServer().getPlayerExact(playerName);
        if (target == null) {
            result.complete(PremiumToggleResult.success(Kick.NOT_ONLINE));
            return;
        }

        try {
            plugin.getScheduler().getSyncExecutor().execute(() -> {
                try {
                    Player online = plugin.getServer().getPlayerExact(playerName);
                    if (online == target) {
                        online.kickPlayer(core.getMessageFor(premium ? "add-premium" : "remove-premium", online));
                    }
                } catch (RuntimeException ex) {
                    logger.error("Failed to kick {} after the premium toggle", playerName, ex);
                }
            });
            result.complete(PremiumToggleResult.success(Kick.SCHEDULED));
        } catch (RuntimeException ex) {
            logger.error("Failed to schedule the kick for {} after the premium toggle", playerName, ex);
            result.complete(PremiumToggleResult.success(Kick.FAILED));
        }
    }
}
