/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.task;

import com.github.games647.craftapi.model.Profile;
import com.github.games647.fastlogin.bungee.FastLoginBungee;
import com.github.games647.fastlogin.bungee.event.BungeeFastLoginPremiumToggleEvent;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Kick;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Reason;
import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;
import com.github.games647.fastlogin.core.message.ToggleFeedbackMessage;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class AsyncToggleMessage implements Runnable {

    private final FastLoginCore<ProxiedPlayer, CommandSender, FastLoginBungee> core;
    private final ProxiedPlayer sender;
    private final String senderName;
    private final String targetPlayer;
    private final boolean toPremium;
    private final boolean isPlayerSender;
    // Completed exactly once with the toggle outcome; the WebUI waits on it.
    private final CompletableFuture<PremiumToggleResult> result = new CompletableFuture<>();

    public AsyncToggleMessage(FastLoginCore<ProxiedPlayer, CommandSender, FastLoginBungee> core,
             ProxiedPlayer sender, String playerName, boolean toPremium, boolean playerSender) {
        this.core = core;
        this.sender = sender;
        this.senderName = sender.getName();
        this.targetPlayer = playerName;
        this.toPremium = toPremium;
        this.isPlayerSender = playerSender;
    }

    /**
     * Creates a toggle task without an in-game sender (e.g. triggered by the
     * WebUI). Feedback messages are sent to the proxy console.
     *
     * @param core         the FastLogin core
     * @param senderName   the name to attribute the toggle to
     * @param playerName   the player whose premium status is toggled
     * @param toPremium    {@code true} to enable premium, {@code false} to disable
     * @param playerSender {@code true} if the toggle was invoked by the target player
     */
    public AsyncToggleMessage(FastLoginCore<ProxiedPlayer, CommandSender, FastLoginBungee> core,
            String senderName, String playerName, boolean toPremium, boolean playerSender) {
        this.core = core;
        this.sender = null;
        this.senderName = senderName;
        this.targetPlayer = playerName;
        this.toPremium = toPremium;
        this.isPlayerSender = playerSender;
    }

    /**
     * @return the future completed with the toggle outcome
     */
    public CompletableFuture<PremiumToggleResult> getResult() {
        return result;
    }

    @Override
    public void run() {
        if (core.isDebug()) {
            core.getPlugin().getLog().info("Proxy toggle task: target={} toPremium={} isPlayerSender={} invoker={}",
                    targetPlayer, toPremium, isPlayerSender, senderName);
        }
        try {
            if (toPremium) {
                activatePremium();
            } else {
                turnOffPremium();
            }
        } catch (RuntimeException ex) {
            // Never leave the waiting WebUI request without a definite result.
            core.getPlugin().getLog().error("Proxy toggle task failed for {}", targetPlayer, ex);
            result.complete(PremiumToggleResult.failed(Reason.INTERNAL));
        }
    }

    private void turnOffPremium() {
        // the whole load-modify-save window runs under the name-level
        // striped lock so a concurrent login flow or admin command for the same
        // player cannot interleave and drop this toggle.  Admin toggles are rare,
        // so the Mojang-resolution latency inside activatePremium() is acceptable
        // to hold the lock for.
        core.getStorage().withNameLock(targetPlayer, this::turnOffPremiumLocked);
    }

    private StoredProfile findLockedProfile() {
        try {
            // Strict lookup under the name lock: a row deleted in the meantime
            // must stay deleted instead of being re-created from a placeholder.
            StoredProfile profile = core.getStorage().findProfileByName(targetPlayer);
            if (profile == null) {
                core.getPlugin().getLog().warn("Cannot toggle premium state for {}: player not found",
                        targetPlayer);
                boolean isSelf = senderName.equalsIgnoreCase(targetPlayer);
                safeSendMessage(isSelf ? "not-premium" : "not-premium-other");
                result.complete(PremiumToggleResult.failed(Reason.NOT_FOUND));
                return null;
            }
            return profile;
        } catch (StorageUnavailableException ex) {
            core.getPlugin().getLog().warn("Cannot toggle premium state for {}: database query failed",
                    targetPlayer, ex);
            safeSendMessage("database-error");
            result.complete(PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE));
            return null;
        }
    }

    private void turnOffPremiumLocked() {
        StoredProfile playerProfile = findLockedProfile();
        if (playerProfile == null) {
            return;
        }
        //existing player is already fully cracked: no consent, no premium UUID
        // observation and no same-name cracked observation left to clear
        if (playerProfile.isExistingPlayer() && !playerProfile.isOnlinemodePreferred()
                && playerProfile.getId() == null && !playerProfile.isSameNameCracked()) {
            if (core.isDebug()) {
                core.getPlugin().getLog().info("{} is already cracked; skipping toggle", targetPlayer);
            }
            boolean isSelf = senderName.equalsIgnoreCase(targetPlayer);
            safeSendMessage(isSelf ? "not-premium" : "not-premium-other");
            // No state change → no kick.  The player's current session already
            // matches the database; kicking here would ignore a kick-toggle:false
            // setting and used the misleading "premium removed" text.  Aligned
            // with activatePremium()'s already-premium skip (no kick there).
            result.complete(PremiumToggleResult.noop());
            return;
        }

        playerProfile.setOnlinemodePreferred(false);
        playerProfile.setId(null);
        playerProfile.setSameNameCracked(false);
        if (!core.getStorage().saveQuietly(playerProfile)) {
            safeSendMessage("database-error");
            result.complete(PremiumToggleResult.failed(Reason.SAVE_FAILED));
            return;
        }
        if (core.isDebug()) {
            core.getPlugin().getLog().info("Marked {} as cracked in proxy database", targetPlayer);
        }
        PremiumToggleReason reason = (!isPlayerSender || !senderName.equalsIgnoreCase(playerProfile.getName()))
            ? PremiumToggleReason.COMMAND_OTHER : PremiumToggleReason.COMMAND_SELF;
        core.getPlugin().getProxy().getPluginManager().callEvent(
                new BungeeFastLoginPremiumToggleEvent(playerProfile, reason));

        boolean isSelf = senderName.equalsIgnoreCase(targetPlayer);
        safeSendMessage(isSelf ? "remove-premium" : "remove-premium-other");

        // Kick the target player so they reconnect with the updated profile
        completeKick("remove-premium", "cracked profile");
    }

    private void activatePremium() {
        // see turnOffPremium() for the locking rationale
        core.getStorage().withNameLock(targetPlayer, this::activatePremiumLocked);
    }

    private void activatePremiumLocked() {
        StoredProfile playerProfile = findLockedProfile();
        if (playerProfile == null) {
            return;
        }
        if (playerProfile.isOnlinemodePreferred()) {
            if (core.isDebug()) {
                core.getPlugin().getLog().info("{} is already premium; skipping toggle", targetPlayer);
            }
            boolean isSelf = senderName.equalsIgnoreCase(targetPlayer);
            safeSendMessage(isSelf ? "already-exists" : "already-exists-other");
            result.complete(PremiumToggleResult.noop());
            return;
        }

        playerProfile.setOnlinemodePreferred(true);
        // an explicit consent supersedes any same-name cracked observation: the
        // name goes back to premium verification on every connection
        playerProfile.setSameNameCracked(false);

        // Resolve and store the Mojang UUID so the profile carries the
        // correct premium UUID — without this, on reconnect the proxy may
        // assign an offline UUID even though online mode is enabled.
        try {
            Optional<Profile> mojangProfile = core.getResolver().findProfile(targetPlayer);
            if (mojangProfile.isPresent()) {
                playerProfile.setId(mojangProfile.get().getId());
            } else {
                core.getPlugin().getLog().warn(
                        "Mojang UUID unresolved for {} during premium toggle (uuid-unresolved)",
                        targetPlayer);
            }
        } catch (Exception e) {
            core.getPlugin().getLog().warn(
                "Failed to resolve Mojang UUID for {} during premium toggle (uuid-unresolved)",
                    targetPlayer, e);
        }

        if (!core.getStorage().saveQuietly(playerProfile)) {
            safeSendMessage("database-error");
            result.complete(PremiumToggleResult.failed(Reason.SAVE_FAILED));
            return;
        }
        if (core.isDebug()) {
            core.getPlugin().getLog().info("Marked {} as premium in proxy database", targetPlayer);
        }
        PremiumToggleReason reason = (!isPlayerSender || !senderName.equalsIgnoreCase(playerProfile.getName()))
            ? PremiumToggleReason.COMMAND_OTHER : PremiumToggleReason.COMMAND_SELF;
        core.getPlugin().getProxy().getPluginManager().callEvent(
                new BungeeFastLoginPremiumToggleEvent(playerProfile, reason));
        boolean isSelf = senderName.equalsIgnoreCase(targetPlayer);
        safeSendMessage(isSelf ? "add-premium" : "add-premium-other");

        // Kick the target player so they reconnect with the updated profile
        // and the proxy assigns their premium UUID.
        completeKick("add-premium", "premium profile");
    }

    private void safeSendMessage(String localeId) {
        try {
            sendMessage(localeId);
        } catch (RuntimeException ex) {
            // Message delivery is not part of the database result; never turn a
            // saved toggle into a reported failure because the message failed.
            core.getPlugin().getLog().warn("Failed to send toggle message {} for {}",
                    localeId, targetPlayer, ex);
        }
    }

    private void completeKick(String kickMessageKey, String action) {
        if (!core.getConfig().getBoolean("kick-toggle")) {
            result.complete(PremiumToggleResult.success(Kick.DISABLED));
            return;
        }

        ProxiedPlayer target = core.getPlugin().getProxy().getPlayer(targetPlayer);
        if (target == null || (sender != null && senderName.equalsIgnoreCase(targetPlayer) && target != sender)) {
            result.complete(PremiumToggleResult.success(Kick.NOT_ONLINE));
            return;
        }

        try {
            if (core.isDebug()) {
                core.getPlugin().getLog().info("Kicking {} to apply {} (kick-toggle)",
                        targetPlayer, action);
            }
            target.disconnect(TextComponent.fromLegacyText(core.getMessageFor(kickMessageKey, target)));
            result.complete(PremiumToggleResult.success(Kick.SCHEDULED));
        } catch (RuntimeException ex) {
            core.getPlugin().getLog().error("Failed to kick {} after the premium toggle",
                    targetPlayer, ex);
            result.complete(PremiumToggleResult.success(Kick.FAILED));
        }
    }

    private void sendMessage(String localeId) {
        String message = core.getMessageFor(localeId, sender);
        if (isPlayerSender && sender != null) {
            if (message != null) {
                sender.sendMessage(TextComponent.fromLegacyText(message));
            }
        } else {
            CommandSender console = ProxyServer.getInstance().getConsole();
            String log = core.getMessage(localeId);
            if (log != null) {
                console.sendMessage(TextComponent.fromLegacyText(log));
            }
            // The carrier is the admin's connection for an in-game
            // /flp ... <target> command, so mirror the proxy's final result
            // there instead of leaving it in the proxy log only. A WebUI
            // toggle has no carrier.
            if (sender != null && message != null) {
                sender.sendMessage(TextComponent.fromLegacyText(message));
            }
            // route the result back to the backend console that issued the
            // relayed command (over the carrier player's server connection)
            sendFeedbackToBackend(localeId);
        }
    }

    /**
     * Sends the toggle result back to the backend over the carrier player's
     * server connection so the backend console (where the relayed command was
     * typed) sees the outcome without having to check the proxy log.  The
     * payload carries a locale key — the backend renders it with its own
     * language file — plus this proxy's UUID, which the backend validates
     * against allowed-proxies.txt.
     *
     * @param localeId the locale key of the result message
     */
    private void sendFeedbackToBackend(String localeId) {
        // WebUI toggles run with a null sender (result goes to the proxy
        // console only) - dereferencing it here would kill the whole toggle
        // task with an NPE and make the kick step unreachable
        if (sender == null) {
            return;
        }

        Server server = sender.getServer();
        if (server == null) {
            // carrier has no backend connection (yet/anymore) — result stays
            // visible on this proxy's console only
            return;
        }
        try {
            UUID proxyId = UUID.fromString(ProxyServer.getInstance().getConfig().getUuid());
            core.getPlugin().sendPluginMessage(server,
                    new ToggleFeedbackMessage(targetPlayer, localeId, proxyId));
            if (core.isDebug()) {
                core.getPlugin().getLog().info("Sent relay feedback to backend for {}: {}",
                        targetPlayer, localeId);
            }
        } catch (Exception e) {
            core.getPlugin().getLog().warn("Failed to send relay feedback for {}: {}",
                    targetPlayer, e.getMessage());
        }
    }
}
