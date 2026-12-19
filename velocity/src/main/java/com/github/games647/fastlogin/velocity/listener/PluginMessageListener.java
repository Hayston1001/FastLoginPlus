/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity.listener;

import java.util.Arrays;
import java.util.UUID;
import java.util.Optional;

import com.github.games647.fastlogin.core.hooks.bedrock.FloodgateService;
import com.github.games647.fastlogin.core.message.ChangePremiumMessage;
import com.github.games647.fastlogin.core.message.DeletePremiumMessage;
import com.github.games647.fastlogin.core.message.SuccessMessage;
import com.github.games647.fastlogin.core.message.ProxyAuthenticatedMessage;
import com.github.games647.fastlogin.core.message.ToggleFeedbackMessage;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;
import com.github.games647.fastlogin.velocity.FastLoginVelocity;
import com.github.games647.fastlogin.velocity.VelocityLoginSession;
import com.github.games647.fastlogin.velocity.event.VelocityFastLoginPremiumToggleEvent;
import com.github.games647.fastlogin.velocity.task.AsyncToggleMessage;
import com.google.common.io.ByteArrayDataInput;
import com.google.common.io.ByteStreams;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

public class PluginMessageListener {

    private final FastLoginVelocity plugin;

    private final String successChannel;
    private final String changeChannel;
    private final String deleteChannel;

    public PluginMessageListener(FastLoginVelocity plugin) {
        this.plugin = plugin;

        String prefix = plugin.getName();
        this.successChannel = MinecraftChannelIdentifier.create(prefix, SuccessMessage.SUCCESS_CHANNEL).getId();
        this.changeChannel = MinecraftChannelIdentifier.create(prefix, ChangePremiumMessage.CHANGE_CHANNEL).getId();
        this.deleteChannel = MinecraftChannelIdentifier.create(prefix, DeletePremiumMessage.DELETE_CHANNEL).getId();
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent pluginMessageEvent) {
        String channel = pluginMessageEvent.getIdentifier().getId();
        if (!pluginMessageEvent.getResult().isAllowed() || !channel.startsWith(plugin.getName().toLowerCase())) {
            return;
        }

        //the client shouldn't be able to read the messages in order to know something about server internal states
        //moreover the client shouldn't be able to fake a running premium check by sending the result message
        pluginMessageEvent.setResult(PluginMessageEvent.ForwardResult.handled());

        if (!(pluginMessageEvent.getSource() instanceof ServerConnection)) {
            //check if the message is sent from the server
            return;
        }

        //so that we can safely process this in the background
        byte[] data = Arrays.copyOf(pluginMessageEvent.getData(), pluginMessageEvent.getData().length);
        Player forPlayer = (Player) pluginMessageEvent.getTarget();

        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Received proxy plugin message from server on channel {} for {} size={}",
                    channel, forPlayer.getUsername(), data.length);
        }

        plugin.getScheduler().runAsync(() -> readMessage(forPlayer, channel, data));
    }

    private void readMessage(Player sender, String channel, byte[] data) {
        FastLoginCore<Player, CommandSource, FastLoginVelocity> core = plugin.getCore();

        ByteArrayDataInput dataInput = ByteStreams.newDataInput(data);
        if (successChannel.equals(channel)) {
            SuccessMessage successMessage = new SuccessMessage();
            successMessage.readFrom(dataInput);
            if (rejectUnauthenticated(channel, successMessage)) {
                return;
            }

            onSuccessMessage(sender);
        } else if (changeChannel.equals(channel)) {
            ChangePremiumMessage changeMessage = new ChangePremiumMessage();
            changeMessage.readFrom(dataInput);
            if (rejectUnauthenticated(channel, changeMessage)) {
                return;
            }

            String playerName = changeMessage.getPlayerName();
            boolean isSourceInvoker = changeMessage.isSourceInvoker();
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("ChangePremiumMessage: target={} enable={} sourceInvoker={} carrier={}",
                        playerName, changeMessage.shouldEnable(), isSourceInvoker, sender.getUsername());
            }
            if (changeMessage.shouldEnable()) {
                boolean premiumWarning = plugin.getCore().getConfig().getBoolean("premium-warning");
                // atomic check-and-add: add() returns false when the
                // UUID is already pending, so two concurrent toggles for the same
                // player cannot both pass this gate and double-prompt
                if (isSourceInvoker && playerName.equals(sender.getUsername()) && premiumWarning
                    && core.getPendingConfirms().add(sender.getUniqueId())) {
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Premium-warning gate hit for {}: showing confirmation prompt, "
                                + "toggle deferred until the command is issued again", playerName);
                    }
                    core.sendLocaleMessage("premium-warning", sender);
                    return;
                }

                core.getPendingConfirms().remove(sender.getUniqueId());
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Dispatching premium toggle task for {} (enable=true)", playerName);
                }
                Runnable task = new AsyncToggleMessage(core, sender, playerName, true, isSourceInvoker);
                plugin.getScheduler().runAsync(task);
            } else {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Dispatching premium toggle task for {} (enable=false)", playerName);
                }
                Runnable task = new AsyncToggleMessage(core, sender, playerName, false, isSourceInvoker);
                plugin.getScheduler().runAsync(task);
            }
        } else if (deleteChannel.equals(channel)) {
            DeletePremiumMessage deleteMessage = new DeletePremiumMessage();
            deleteMessage.readFrom(dataInput);
            if (rejectUnauthenticated(channel, deleteMessage)) {
                return;
            }

            String playerName = deleteMessage.getPlayerName();
            boolean isSourceInvoker = deleteMessage.isSourceInvoker();
            plugin.getScheduler().runAsync(() -> {
                try {
                    core.getStorage().withNameLock(playerName, () -> {
                StoredProfile profile = core.getStorage().loadProfile(playerName);
                if (profile == null) {
                    // null only on SQL exception (connection down / lock timeout) — do not
                    // report 'not found'; the database is the thing that failed
                    sendDeleteFeedback(sender, isSourceInvoker, "database-error");
                    return;
                }
                if (!profile.isExistingPlayer()) {
                    sendDeleteFeedback(sender, isSourceInvoker, "delete-not-found");
                    return;
                }
                if (profile.isOnlinemodePreferred()) {
                    sendDeleteFeedback(sender, isSourceInvoker, "delete-premium-denied");
                    return;
                }
                if (core.getStorage().deleteProfile(playerName)) {
                    core.getPlugin().getProxy().getEventManager().fire(
                            new VelocityFastLoginPremiumToggleEvent(profile,
                                    PremiumToggleReason.COMMAND_OTHER));
                    sendDeleteFeedback(sender, isSourceInvoker, "delete-success");
                } else {
                    // affected rows == 0: distinguish real failure from concurrent removal
                    StoredProfile after = core.getStorage().loadProfile(playerName);
                    if (after == null || !after.isExistingPlayer()) {
                        sendDeleteFeedback(sender, isSourceInvoker, "delete-not-found");
                    } else {
                        sendDeleteFeedback(sender, isSourceInvoker, "delete-fail");
                    }
                }
                    });
                } catch (StorageUnavailableException ex) {
                    plugin.getLog().error("Failed to delete profile {}", playerName, ex);
                    sendDeleteFeedback(sender, isSourceInvoker, "database-error");
                }
            });
        }
    }

    private void sendDeleteFeedback(Player carrier, boolean isSourceInvoker, String localeId) {
        FastLoginCore<Player, CommandSource, FastLoginVelocity> core = plugin.getCore();
        String message = core.getMessage(localeId);
        if (isSourceInvoker) {
            carrier.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
        } else {
            core.getPlugin().getProxy().getConsoleCommandSource()
                .sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
            // For an in-game admin command the carrier is the admin, so show
            // the final proxy result there as well as on the proxy console.
            carrier.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
            // mirror the delete result to the backend console that issued the
            // relayed command (over the carrier player's server connection)
            Optional<ServerConnection> server = carrier.getCurrentServer();
            if (server.isPresent()) {
                try {
                    core.getPlugin().sendPluginMessage(server.get(),
                            new ToggleFeedbackMessage(carrier.getUsername(), localeId,
                                    core.getPlugin().getProxyId()));
                } catch (Exception ex) {
                    plugin.getLog().warn("Failed to send delete feedback to backend: {}",
                            ex.getMessage());
                }
            }
        }
    }

    private void onSuccessMessage(Player forPlayer) {
        boolean shouldPersist = forPlayer.isOnlineMode();

        FloodgateService floodgateService = plugin.getFloodgateService();
        if (!shouldPersist && floodgateService != null) {
            // always save floodgate players to lock this username
            shouldPersist = floodgateService.isBedrockPlayer(forPlayer.getUniqueId());
        }

        if (shouldPersist) {
            //bukkit module successfully received and force logged in the user
            //update only on success to prevent corrupt data
            VelocityLoginSession loginSession = plugin.getSession().get(forPlayer.getRemoteAddress());
            if (loginSession == null) {
                // Defensive: the success ack can arrive after the session has been cleaned up
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Received success ack for {} without an active login session",
                            forPlayer.getUsername());
                }
                return;
            }
            StoredProfile playerProfile = loginSession.getProfile();
            loginSession.setRegistered(true);
            // persist under the name-level striped lock so this cannot
            // interleave with a concurrent toggle for the same player; the
            // already-saved check runs inside for the same reason
            plugin.getCore().getStorage().withNameLock(forPlayer.getUsername(), () -> {
                if (loginSession.isAlreadySaved()) {
                    return;
                }
                // re-read the current row: an admin toggle may have revoked the
                // consent after this login started, and the stale session object
                // must not resurrect it
                StoredProfile current = plugin.getCore().getStorage().loadProfile(forPlayer.getUsername());
                if (current == null) {
                    plugin.getLog().warn("Could not reload premium profile for {}; keeping the session unsaved",
                            forPlayer.getUsername());
                    return;
                }
                if (!current.isOnlinemodePreferred() && playerProfile.isOnlinemodePreferred()) {
                    loginSession.setAlreadySaved(true);
                    plugin.getLog().warn("Ignoring the success ack for {}: the consent was revoked"
                            + " during this login", forPlayer.getUsername());
                    return;
                }
                // the backend confirmed a premium outcome (auto-register or
                // auto-login), so the account now belongs to this verified
                // identity — this is what the consent records ("registered as
                // premium", including auth-plugin-created premium accounts).
                // Write the freshly loaded row so concurrent legacy fields survive.
                current.setOnlinemodePreferred(true);
                current.setSameNameCracked(false);
                // a failed write must not mark the session saved, so a later
                // ack can retry the persist instead of silently losing it
                if (plugin.getCore().getStorage().saveQuietly(current)) {
                    loginSession.setAlreadySaved(true);
                } else {
                    plugin.getLog().warn("Could not persist premium profile for {};"
                            + " keeping the session unsaved for the next ack", forPlayer.getUsername());
                }
            });
        }
    }

    /**
     * backend -&gt; proxy messages echo the sending backend's proxy allowlist;
     * the message is only trusted when this proxy's own ID is part of that set.
     *
     * @param channel the plugin message channel (for the warning log)
     * @param message the received message carrying the echoed allowlist
     * @return true when the message must be dropped (strict mode and unauthenticated)
     */
    private boolean rejectUnauthenticated(String channel, ProxyAuthenticatedMessage message) {
        if (!plugin.getCore().getConfig().getBoolean("verify-backend-messages")) {
            // rolling-upgrade escape hatch; see config-proxy.yml
            return false;
        }

        if (accepts(message.getSourceProxyId(), ownProxyId())) {
            return false;
        }

        plugin.getLog().warn("Unauthenticated backend message on {} — echoed proxy id set '{}'"
                + " does not contain this proxy's ID; dropping it", channel, message.getSourceProxyId());
        return true;
    }

    /**
     * Pure authentication decision for backend -&gt; proxy messages.
     *
     * @param echoedProxyIds comma-joined proxy IDs echoed by the sending backend
     * @param ownProxyId this proxy's own ID
     * @return true only when {@code ownProxyId} is a member of the echoed set;
     *         false for empty/legacy payloads, unparsable IDs or a null own ID (fail-closed)
     */
    static boolean accepts(String echoedProxyIds, UUID ownProxyId) {
        if (ownProxyId == null || echoedProxyIds == null || echoedProxyIds.isEmpty()) {
            return false;
        }

        for (String candidate : echoedProxyIds.split(",")) {
            try {
                if (ownProxyId.equals(UUID.fromString(candidate.trim()))) {
                    return true;
                }
            } catch (IllegalArgumentException malformedEntry) {
                // skip malformed entries but keep checking the rest of the set
            }
        }

        return false;
    }

    private UUID ownProxyId() {
        return plugin.getCore().getPlugin().getProxyId();
    }
}
