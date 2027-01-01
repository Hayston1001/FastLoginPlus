/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.command;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.message.ChangePremiumMessage;
import com.github.games647.fastlogin.core.message.ChannelMessage;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageRecipient;

public abstract class ToggleCommand implements CommandExecutor {

    protected final FastLoginBukkit plugin;

    public ToggleCommand(FastLoginBukkit plugin) {
        this.plugin = plugin;
    }

    protected boolean hasOtherPermission(CommandSender sender, String basePermission) {
        if (sender.hasPermission(basePermission + ".other")) {
            return true;
        }

        plugin.getCore().sendLocaleMessage("no-permission", sender);
        return false;
    }

    protected boolean forwardBungeeCommand(CommandSender sender, String target, boolean activate) {
        return forwardBungeeCommand(sender, target, activate, true);
    }

    protected boolean forwardBungeeCommand(CommandSender sender, String target, boolean activate,
                                           boolean sendWaitHint) {
        if (plugin.getBungeeManager().isEnabled()) {
            sendBungeeActivateMessage(sender, target, activate);
            if (sendWaitHint) {
                plugin.getCore().sendLocaleMessage("wait-on-proxy", sender);
            }
            return true;
        }

        return false;
    }

    protected boolean isConsole(CommandSender sender) {
        if (sender instanceof Player) {
            return false;
        }

        sender.sendMessage(plugin.getCore().getMessage("no-console"));
        return true;
    }

    protected void sendBungeeActivateMessage(CommandSender invoker, String target, boolean activate) {
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Forwarding toggle message to proxy: target={} activate={} invoker={}",
                    target, activate, invoker.getName());
        }
        if (invoker instanceof PluginMessageRecipient) {
            ChannelMessage message = new ChangePremiumMessage(target, activate, true);
            plugin.getBungeeManager().sendPluginMessage((PluginMessageRecipient) invoker, message);
        } else {
            // Console path: relay through any online player, or queue the
            // toggle for later delivery - shared with the WebUI so both entry
            // points use the identical proxy flow.
            plugin.relayToggleToProxy(target, activate);
        }
    }
}
