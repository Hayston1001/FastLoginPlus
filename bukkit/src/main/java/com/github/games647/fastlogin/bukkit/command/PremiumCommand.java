/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.command;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.bukkit.event.BukkitFastLoginPremiumToggleEvent;
import com.github.games647.fastlogin.core.shared.event.FastLoginPremiumToggleEvent.PremiumToggleReason;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Let users activate fast login by command. This only be accessible if
 * the user has access to its account. So we can make sure that not another
 * person with a paid account and the same username can steal their account.
 */
public class PremiumCommand extends ToggleCommand {

    private static final String PERM_PREFIX = "fastloginplus.bukkit.command.";

    public PremiumCommand(FastLoginBukkit plugin) {
        super(plugin);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
                             String[] args) {
        if (args.length == 0) {
            onPremiumSelf(sender);
        } else {
            onPremiumOther(sender, command, args);
        }

        return true;
    }

    private void onPremiumSelf(CommandSender sender) {
        if (isConsole(sender)) {
            return;
        }

        if (!sender.hasPermission(PERM_PREFIX + "premium")) {
            plugin.getCore().sendLocaleMessage("no-permission", sender);
            return;
        }

        if (forwardPremiumCommand(sender, sender.getName(), false)) {
            return;
        }

        Player player = (Player) sender;
        UUID id = player.getUniqueId();
        if (plugin.getConfig().getBoolean("premium-warning") && !plugin.getCore().getPendingConfirms().contains(id)) {
            plugin.getCore().sendLocaleMessage("premium-warning", sender);
            plugin.getCore().getPendingConfirms().add(id);
            return;
        }

        plugin.getCore().getPendingConfirms().remove(id);
        // database calls must not run on the main thread
        plugin.getScheduler().runAsync(() -> {
            // serialize concurrent load-modify-save windows for the
            // same player (two fast commands would otherwise double-save)
            plugin.getCore().getStorage().withNameLock(sender.getName(), () -> {
                StoredProfile profile = plugin.getCore().getStorage().loadProfile(sender.getName());
                if (profile == null) {
                    // null only on SQL exception (lock timeout, DB down) — the database failed
                    plugin.getScheduler().getSyncExecutor().execute(() ->
                            plugin.getCore().sendLocaleMessage("database-error", sender));
                    return;
                }
                if (profile.isOnlinemodePreferred()) {
                    plugin.getScheduler().getSyncExecutor().execute(() ->
                            plugin.getCore().sendLocaleMessage("already-exists", sender));
                } else {
                    //todo: resolve uuid
                    profile.setOnlinemodePreferred(true);
                    // an explicit consent supersedes any same-name cracked observation
                    profile.setSameNameCracked(false);
                    if (!plugin.getCore().getStorage().saveQuietly(profile)) {
                        plugin.getScheduler().getSyncExecutor().execute(() ->
                                plugin.getCore().sendLocaleMessage("database-error", sender));
                        return;
                    }
                    plugin.getServer().getPluginManager().callEvent(
                            new BukkitFastLoginPremiumToggleEvent(sender, profile, PremiumToggleReason.COMMAND_SELF)
                    );

                    plugin.getScheduler().getSyncExecutor().execute(() -> {
                        if (plugin.getCore().getConfig().getBoolean("kick-toggle")) {
                            player.kickPlayer(plugin.getCore().getMessageFor("add-premium", player));
                        } else {
                            plugin.getCore().sendLocaleMessage("add-premium", sender);
                        }
                    });
                }
            });
        });
    }

    private void onPremiumOther(CommandSender sender, Command command, String[] args) {
        if (!hasOtherPermission(sender, PERM_PREFIX + "premium")) {
            return;
        }

        if (forwardPremiumCommand(sender, args[0], true)) {
            return;
        }

        // database calls must not run on the main thread
        plugin.getScheduler().runAsync(() -> {
            // see the self path above
            plugin.getCore().getStorage().withNameLock(args[0], () -> {
                StoredProfile profile = plugin.getCore().getStorage().loadProfile(args[0]);
                if (profile == null) {
                    // null only on SQL exception (lock timeout, DB down) — the database failed
                    plugin.getScheduler().getSyncExecutor().execute(() ->
                            plugin.getCore().sendLocaleMessage("database-error", sender));
                    return;
                }

                if (profile.isOnlinemodePreferred()) {
                    plugin.getScheduler().getSyncExecutor().execute(() ->
                            plugin.getCore().sendLocaleMessage("already-exists-other", sender));
                } else {
                    //todo: resolve uuid
                    profile.setOnlinemodePreferred(true);
                    // an explicit consent supersedes any same-name cracked observation
                    profile.setSameNameCracked(false);
                    if (!plugin.getCore().getStorage().saveQuietly(profile)) {
                        plugin.getScheduler().getSyncExecutor().execute(() ->
                                plugin.getCore().sendLocaleMessage("database-error", sender));
                        return;
                    }
                    plugin.getServer().getPluginManager().callEvent(
                            new BukkitFastLoginPremiumToggleEvent(sender, profile, PremiumToggleReason.COMMAND_OTHER)
                    );

                    plugin.getScheduler().getSyncExecutor().execute(() ->
                            plugin.getCore().sendLocaleMessage("add-premium-other", sender));
                }
            });
        });
    }

    private boolean forwardPremiumCommand(CommandSender sender, String target, boolean sendWaitHint) {
        return forwardBungeeCommand(sender, target, true, sendWaitHint);
    }
}
