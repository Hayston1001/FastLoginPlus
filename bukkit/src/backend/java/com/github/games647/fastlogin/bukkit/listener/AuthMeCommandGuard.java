/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;

import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Guards AuthMe's own premium commands while FLP owns premium handling.
 *
 * <p>Forcing AuthMe's {@code enablePremium} also activates its two player commands (their
 * permission nodes are declared {@code default: true}), which then diverge silently from FLP:
 * {@code /premium} on an offline UUID queues a verification and kicks the player, but the packet
 * listener that would finalise it is gone — nothing happens, and the player paid a disconnect for
 * it. {@code /freemium} clears AuthMe's {@code premium_uuid}, which FLP's profile knows nothing
 * about, so the next login writes it straight back.
 *
 * <p>By default, show a hint. Optional replacement rewrites only authenticated self commands
 * so the server still dispatches them as the player and FLP checks its own permissions.
 *
 * <p>Gated on {@link FastLoginBukkit#isPremiumTakeoverActive()}: on AuthMe 5.x, when AuthMe is
 * absent, or when the takeover failed, {@code /premium} is still AuthMe's own working command
 * and must not be touched.
 */
public class AuthMeCommandGuard implements Listener {

    /** Node of AuthMe's {@code /premium} ({@code PlayerPermission.USE_PREMIUM}). */
    private static final String PREMIUM_PERMISSION = "authme.player.premium";

    /** Node of AuthMe's {@code /freemium} ({@code PlayerPermission.USE_FREEMIUM}). */
    private static final String FREEMIUM_PERMISSION = "authme.player.freemium";

    // Keep these keys flat. Both configuration backends in play (the bundled BungeeCord shim,
    // and Bukkit's YamlConfiguration for anything that reads the file directly) resolve a
    // dotted path by splitting on '.' — a flat key that contains a dot is never found, so the
    // hint would silently never reach the player.
    private static final String PREMIUM_BLOCKED_KEY = "authme-premium-blocked";
    private static final String FREEMIUM_BLOCKED_KEY = "authme-freemium-blocked";

    private final FastLoginBukkit plugin;
    private final CommandMap commandMap;

    public AuthMeCommandGuard(FastLoginBukkit plugin) {
        this.plugin = plugin;
        this.commandMap = commandMap(plugin.getServer());
    }

    private static CommandMap commandMap(Server server) {
        try {
            return server.getCommandMap();
        } catch (NoSuchMethodError unavailableOnSpigot) {
            // Spigot registers traditional PluginCommands but lacks Paper's Server#getCommandMap.
            return null;
        }
    }

    private Plugin owner(String key) {
        Command command = commandMap == null
                ? plugin.getServer().getPluginCommand(key) : commandMap.getCommand(key);
        return command instanceof PluginIdentifiableCommand
                ? ((PluginIdentifiableCommand) command).getPlugin() : null;
    }

    /**
     * Handles AuthMe's premium commands without forwarding target names.
     *
     * @param event the command event about to be dispatched
     */
    @EventHandler(ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        String label = blockedLabel(plugin.isPremiumTakeoverActive(), event.getMessage(),
                node -> replaceCommands() || player.hasPermission(node), key -> {
                    Plugin provider = owner(key);
                    return provider == null ? null : provider.getName();
                });
        if (label == null) {
            return;
        }

        event.setCancelled(true);
        if (replaceCommands()) {
            AuthPlugin<Player> auth = plugin.getCore().getAuthPluginHook();
            if (auth == null || !auth.isAuthenticated(player)) {
                plugin.getCore().sendLocaleMessage("no-permission", player);
                return;
            }
            String target = replacement(label, event.getMessage());
            if (target != null && owner("fastloginplus:flp") == plugin) {
                event.setMessage(target);
                event.setCancelled(false);
                return;
            }
        }
        plugin.getCore().sendLocaleMessage(blockedMessageKey(label), player);
        plugin.getLog().info("{} used AuthMe's /{} - suggested /flp", player.getName(), label);
    }

    private boolean replaceCommands() {
        return plugin.getConfig().getBoolean("replace-authme-commands", false);
    }

    static String replacement(String label, String message) {
        if (message.trim().split("\\s+", 2).length != 1) {
            return null;
        }
        return "premium".equals(label) ? "/fastloginplus:flp premium" : "/fastloginplus:flp cracked";
    }

    /**
     * Resolves the command as typed before checking whether the guard should handle it.
     *
     * <p>The permission check is delegated so it can be resolved the way AuthMe would. AuthMe
     * checks an online player through its own {@code PermissionsManager}, which is literally
     * {@code player.hasPermission(node)}; without a permission plugin it falls back to
     * {@code PlayerPermission}'s default, which is ALLOWED — and since the nodes are declared
     * {@code default: true} in AuthMe's plugin.yml, Bukkit answers true as well. Both branches
     * therefore agree. The point of the delegation is that the caller reads the <em>effective</em>
     * value: never the declared default, which a permissions plugin may have revoked.
     *
     * @param takeoverActive  whether FLP owns premium handling in this server session
     * @param message         the raw message of the command event, e.g. {@code /premium}
     * @param permissionCheck checks AuthMe permission in hint mode; replacement uses FLP permissions
     * @param owner resolves the exact command key, including any namespace, to its owning plugin
     * @return {@code "premium"} or {@code "freemium"} when the command must be swallowed,
     *         or null when it has to run untouched
     */
    static String blockedLabel(boolean takeoverActive, String message,
            Predicate<String> permissionCheck, Function<String, String> owner) {
        if (!takeoverActive) {
            return null;
        }

        String label = normalizeLabel(message);
        if (label == null) {
            return null;
        }
        String key = message.regionMatches(true, 1, "authme:", 0, 7) ? "authme:" + label : label;
        if (!"AuthMe".equalsIgnoreCase(owner.apply(key))) {
            return null;
        }

        String node = "premium".equals(label) ? PREMIUM_PERMISSION : FREEMIUM_PERMISSION;
        return permissionCheck.test(node) ? label : null;
    }

    /**
     * Locale key of the hint shown for a label returned by {@link #blockedLabel}.
     *
     * @param label {@code "premium"} or {@code "freemium"}
     * @return the locale key of that command's hint
     */
    static String blockedMessageKey(String label) {
        return "premium".equals(label) ? PREMIUM_BLOCKED_KEY : FREEMIUM_BLOCKED_KEY;
    }

    /**
     * Extracts the AuthMe premium command from a raw command line.
     *
     * <p>CraftBukkit registers each plugin command under its bare label <em>and</em> under
     * {@code <plugin name>:<label>} ({@code SimpleCommandMap#register} puts the fallback-prefixed
     * name into {@code knownCommands} unconditionally), so {@code /authme:premium} runs the very
     * same command and would otherwise stay a way around this guard. Only AuthMe's own namespace
     * is stripped — removing every namespace would also swallow another plugin's
     * {@code /other:premium}.
     *
     * @param message the raw message of the command event, e.g. {@code /premium}
     * @return {@code "premium"} or {@code "freemium"}, or null when this is not AuthMe's command
     */
    static String normalizeLabel(String message) {
        String raw = message.split("\\s+", 2)[0];
        if (raw.isEmpty() || raw.charAt(0) != '/') {
            return null;
        }

        String label = raw.substring(1).toLowerCase(Locale.ROOT);
        int colon = label.indexOf(':');
        if (colon >= 0) {
            if (!"authme".equals(label.substring(0, colon))) {
                return null;
            }
            label = label.substring(colon + 1);
        }

        return "premium".equals(label) || "freemium".equals(label) ? label : null;
    }
}
