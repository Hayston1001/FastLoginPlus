/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.hook;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserLoginHookTest {

    @TempDir
    File folder;

    @Test
    void detectsSameSizeReplacementEvenWithUnchangedTimestamp() throws Exception {
        File file = new File(folder, "playerData.yml");
        UUID key = UUID.randomUUID();
        Files.write(file.toPath(), (key + ": hash1\n").getBytes(StandardCharsets.UTF_8));
        FileTime modified = Files.getLastModifiedTime(file.toPath());
        UserLoginHook.Snapshot before = new UserLoginHook.Snapshot(file, key);
        assertEquals("hash1", before.password);
        assertTrue(before.matches(file));
        Files.write(file.toPath(), (key + ": hash2\n").getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(file.toPath(), modified);
        assertFalse(before.matches(file));
        assertEquals("hash2", new UserLoginHook.Snapshot(file, key).password);
    }

    @Test
    void deliversOnlyConfirmedPasswordBeforeAnyLoginCallback() throws Exception {
        File file = new File(folder, "playerData.yml");
        UUID key = UUID.randomUUID();
        Files.write(file.toPath(), (key + ":\n  password: saved\n").getBytes(StandardCharsets.UTF_8));
        UserLoginHook.Snapshot saved = new UserLoginHook.Snapshot(file, key);
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
        Player player = mock(Player.class);
        when(plugin.getCore().getMessageFor("auto-register", player)).thenReturn("Password: %password");
        assertFalse(UserLoginHook.confirmRegistration(plugin, player, "generated", "different", saved));
        assertFalse(UserLoginHook.confirmRegistration(plugin, player, "generated", null, saved));
        verify(plugin, never()).sendMessage(any(), anyString());
        assertTrue(UserLoginHook.confirmRegistration(plugin, player, "generated", "saved", saved));
        verify(plugin).sendMessage(player, "Password: generated");
        assertFalse(mock(UserLoginHook.class, CALLS_REAL_METHODS).notifyGeneratedPassword());
    }
}
