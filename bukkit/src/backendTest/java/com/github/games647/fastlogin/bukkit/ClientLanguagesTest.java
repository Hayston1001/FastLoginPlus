/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLocaleChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ClientLanguagesTest {
    @Test
    void settingsFollowTheConnectionThroughChangesAndLateDisconnects() {
        ClientLanguages languages = new ClientLanguages();
        Player first = mock(Player.class);
        Player next = mock(Player.class);
        when(first.getName()).thenReturn("Alex");
        when(next.getName()).thenReturn("Alex");
        when(first.getLocale()).thenReturn("zh_cn");
        PlayerJoinEvent join = mock(PlayerJoinEvent.class);
        when(join.getPlayer()).thenReturn(first);
        languages.join(join);
        assertEquals("zh_cn", languages.get(first));
        assertNull(languages.get(next));
        PlayerLocaleChangeEvent change = mock(PlayerLocaleChangeEvent.class);
        when(change.getPlayer()).thenReturn(first);
        when(change.getLocale()).thenReturn("en_us");
        languages.change(change);
        assertEquals("en_us", languages.get(first));
        when(join.getPlayer()).thenReturn(next);
        when(next.getLocale()).thenReturn("zh_tw");
        languages.join(join);
        PlayerQuitEvent quit = mock(PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(first);
        languages.quit(quit);
        assertNull(languages.get(first));
        assertEquals("zh_tw", languages.get(next));
    }
}
