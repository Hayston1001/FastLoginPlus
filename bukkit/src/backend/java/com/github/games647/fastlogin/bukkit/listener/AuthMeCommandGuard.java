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
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.function.Consumer;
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
 * <p>By default, show a hint. Replacement preserves the sender and dispatches the exact
 * self or admin form so FLP checks the corresponding permissions.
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

    @EventHandler(ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        handle(event.getPlayer(), event.getMessage(), event, event::setMessage);
    }

    @EventHandler(ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        String input = event.getCommand().trim();
        handle(event.getSender(), input.startsWith("/") ? input : "/" + input, event,
                target -> event.setCommand(target.substring(1)));
    }

    // RCON has its own Bukkit handler list.
    @EventHandler(ignoreCancelled = true)
    public void onRemoteCommand(RemoteServerCommandEvent event) {
        onConsoleCommand(event);
    }

    private void handle(CommandSender sender, String message, Cancellable event, Consumer<String> rewrite) {
        if (event.isCancelled()) {
            return;
        }
        String label = blockedLabel(plugin.isPremiumTakeoverActive(), message,
                node -> !(sender instanceof Player) || replaceCommands() || sender.hasPermission(node), key -> {
                    Plugin provider = owner(key);
                    return provider == null ? null : provider.getName();
                });
        if (label == null) {
            return;
        }

        event.setCancelled(true);
        if (!(sender instanceof Player) && !label.startsWith("set")) {
            plugin.getCore().sendLocaleMessage("no-console", sender);
            return;
        }
        if (replaceCommands()) {
            if (sender instanceof Player) {
                AuthPlugin<Player> auth = plugin.getCore().getAuthPluginHook();
                if (auth == null || !auth.isAuthenticated((Player) sender)) {
                    plugin.getCore().sendLocaleMessage("no-permission", sender);
                    return;
                }
            }
            String target = replacement(label, message);
            if (target != null && owner("fastloginplus:flp") == plugin) {
                rewrite.accept(target);
                event.setCancelled(false);
                return;
            }
        }
        plugin.getCore().sendLocaleMessage(blockedMessageKey(label), sender);
        String command = label.startsWith("set") ? "authme " + label : label;
        plugin.getLog().info("{} used AuthMe's /{} - suggested /flp", sender.getName(), command);
    }

    private boolean replaceCommands() {
        return plugin.getConfig().getBoolean("replace-authme-commands", false);
    }

    static String replacement(String label, String message) {
        String[] parts = message.trim().split("\\s+", 4);
        boolean premium = "premium".equals(label) || "setpremium".equals(label);
        String command = premium ? "/fastloginplus:flp premium" : "/fastloginplus:flp cracked";
        if (!label.startsWith("set")) {
            return parts.length == 1 ? command : null;
        }
        // Never turn a missing target into a self toggle or forward selectors and extra arguments.
        return parts.length == 3 && parts[2].matches("[A-Za-z0-9_]{1,16}") ? command + " " + parts[2] : null;
    }

    /**
     * Resolves the command as typed before checking whether the guard should handle it.
     *
     * @param takeoverActive  whether FLP owns premium handling in this server session
     * @param message         the raw message of the command event, e.g. {@code /premium}
     * @param permissionCheck checks AuthMe permission in hint mode; replacement uses FLP permissions
     * @param owner resolves the exact command key, including any namespace, to its owning plugin
     * @return the canonical action, prefixed with {@code set} for admin commands,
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
        String key = message.substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (!"AuthMe".equalsIgnoreCase(owner.apply(key))) {
            return null;
        }

        String node = label.startsWith("set") ? "authme.admin." + label
                : ("premium".equals(label) ? PREMIUM_PERMISSION : FREEMIUM_PERMISSION);
        return permissionCheck.test(node) ? label : null;
    }

    /**
     * Locale key of the hint shown for a label returned by {@link #blockedLabel}.
     *
     * @param label canonical action
     * @return the locale key of that command's hint
     */
    static String blockedMessageKey(String label) {
        if (label.startsWith("set")) {
            return "authme-" + label + "-blocked";
        }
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
     * @return canonical action, or null for unrelated commands
     */
    static String normalizeLabel(String message) {
        String[] parts = message.split("\\s+", 3);
        String raw = parts[0];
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

        if ("authme".equals(label) && parts.length > 1) {
            switch (parts[1].toLowerCase(Locale.ROOT)) {
                case "premium":
                case "setpremium":
                    return "setpremium";
                case "freemium":
                case "setfreemium":
                    return "setfreemium";
                default:
                    return null;
            }
        }
        return "premium".equals(label) || "freemium".equals(label) ? label : null;
    }
}
