/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLocaleChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/** Capture settings on the player thread; asynchronous messages only read the snapshot. */
final class ClientLanguages implements Listener {
    private final Map<CommandSender, String> settings = Collections.synchronizedMap(new IdentityHashMap<>());

    @EventHandler(priority = EventPriority.LOWEST)
    public void join(PlayerJoinEvent event) {
        settings.put(event.getPlayer(), event.getPlayer().getLocale());
    }

    @EventHandler
    public void change(PlayerLocaleChangeEvent event) {
        settings.put(event.getPlayer(), event.getLocale());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        settings.remove(event.getPlayer());
    }

    String get(CommandSender receiver) {
        return settings.get(receiver);
    }
}
