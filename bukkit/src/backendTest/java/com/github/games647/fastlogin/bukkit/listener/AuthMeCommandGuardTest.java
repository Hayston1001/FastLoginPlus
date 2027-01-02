/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;

import net.md_5.bungee.config.Configuration;
import net.md_5.bungee.config.ConfigurationProvider;
import net.md_5.bungee.config.YamlConfiguration;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Tests the AuthMe premium command guard.
 *
 * <p>Both platforms use the same listener and command mappings.
 */
class AuthMeCommandGuardTest {

    @Test
    void adminAliasesResolveTheExactRootAndKeepTheTarget() {
        for (String root : new String[]{"authme", "authme:authme"}) {
            for (String action : new String[]{"premium", "freemium", "setpremium", "setfreemium"}) {
                String message = "/" + root + "  " + action + " Test_User9";
                boolean enable = action.equals("premium") || action.equals("setpremium");
                String canonical = enable ? "setpremium" : "setfreemium";
                String permission = "authme.admin." + canonical;
                assertEquals(canonical, AuthMeCommandGuard.blockedLabel(true, message, permission::equals,
                        key -> root.equals(key) ? "AuthMe" : "Other"));
                assertNull(AuthMeCommandGuard.blockedLabel(false, message, node -> true, key -> "AuthMe"));
                assertNull(AuthMeCommandGuard.blockedLabel(true, message, node -> false, key -> "AuthMe"));
                assertNull(AuthMeCommandGuard.blockedLabel(true, message, node -> true, key -> "Other"));
                assertNull(AuthMeCommandGuard.blockedLabel(true, message, node -> true, key -> null));
                String expected = enable ? "premium" : "cracked";
                assertEquals("/fastloginplus:flp " + expected + " Test_User9",
                        AuthMeCommandGuard.replacement(canonical, message));
            }
        }
        assertEquals("setpremium", AuthMeCommandGuard.normalizeLabel("/AuthMe:AuthMe SETPremium Steve"));
        for (String unrelated : new String[]{"/authme reload", "/authme help premium", "/authme unregister Steve",
                "/authme setpremiums Steve", "/other:authme premium Steve", "/setpremium Steve"}) {
            assertNull(AuthMeCommandGuard.normalizeLabel(unrelated));
        }
    }

    @Test
    void consoleAndRconKeepAdminCommandsSeparateFromSelfCommands() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            checkConsoleCommands();
        }
    }

    private void checkConsoleCommands() {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
        ConsoleCommandSender sender = mock(ConsoleCommandSender.class);
        when(plugin.isPremiumTakeoverActive()).thenReturn(true);
        when(plugin.getServer().getCommandMap()).thenReturn(null);
        when(plugin.getServer().getPluginCommand("authme").getPlugin().getName()).thenReturn("AuthMe");
        when(plugin.getServer().getPluginCommand("authme:authme").getPlugin().getName()).thenReturn("AuthMe");
        when(plugin.getServer().getPluginCommand("fastloginplus:flp").getPlugin()).thenReturn(plugin);
        AuthMeCommandGuard guard = new AuthMeCommandGuard(plugin);
        ServerCommandEvent hint = new ServerCommandEvent(sender, "authme premium Alex");
        guard.onConsoleCommand(hint);
        assertTrue(hint.isCancelled());
        verify(plugin.getCore()).sendLocaleMessage("authme-setpremium-blocked", sender);

        when(plugin.getConfig().getBoolean("replace-authme-commands", false)).thenReturn(true);
        ServerCommandEvent local = new ServerCommandEvent(sender, "authme setpremium Alex");
        guard.onConsoleCommand(local);
        assertFalse(local.isCancelled());
        assertEquals("fastloginplus:flp premium Alex", local.getCommand());
        RemoteServerCommandEvent remote = new RemoteServerCommandEvent(sender, "/authme:authme setfreemium Steve");
        guard.onRemoteCommand(remote);
        assertFalse(remote.isCancelled());
        assertEquals("fastloginplus:flp cracked Steve", remote.getCommand());
        for (String target : new String[]{"", "  ", " Steve Alex", " @a", " /op", " 12345678901234567"}) {
            ServerCommandEvent invalid = new ServerCommandEvent(sender, "authme freemium" + target);
            guard.onConsoleCommand(invalid);
            assertTrue(invalid.isCancelled());
        }
        ServerCommandEvent cancelled = new ServerCommandEvent(sender, "authme premium Steve");
        cancelled.setCancelled(true);
        guard.onConsoleCommand(cancelled);
        assertTrue(cancelled.isCancelled());
        assertEquals("authme premium Steve", cancelled.getCommand());
    }

    @Test
    void rewritesOnlyAuthenticatedSelfCommandsToTheRegisteredFlpCommand() {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
        Player player = mock(Player.class);
        when(player.getServer()).thenAnswer(invocation -> plugin.getServer());
        when(plugin.isPremiumTakeoverActive()).thenReturn(true);
        Command wrapped = mock(Command.class, withSettings().extraInterfaces(PluginIdentifiableCommand.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(((PluginIdentifiableCommand) wrapped).getPlugin().getName()).thenReturn("AuthMe");
        when(plugin.getServer().getCommandMap().getCommand("premium")).thenReturn(wrapped);
        when(plugin.getServer().getCommandMap().getCommand("authme")).thenReturn(wrapped);
        when(plugin.getCommand("flp").getPlugin()).thenReturn(plugin);
        when(plugin.getServer().getCommandMap().getCommand("fastloginplus:flp"))
                .thenAnswer(invocation -> plugin.getCommand("flp"));
        when(plugin.getConfig().getBoolean("replace-authme-commands", false)).thenReturn(true);
        AuthMeCommandGuard guard = new AuthMeCommandGuard(plugin);
        PlayerCommandPreprocessEvent locked = new PlayerCommandPreprocessEvent(player, "/premium");
        guard.onCommandPreprocess(locked);
        assertTrue(locked.isCancelled());
        assertEquals("/premium", locked.getMessage());
        PlayerCommandPreprocessEvent lockedAdmin = new PlayerCommandPreprocessEvent(player, "/authme premium Alex");
        guard.onCommandPreprocess(lockedAdmin);
        assertTrue(lockedAdmin.isCancelled());

        when(plugin.getCore().getAuthPluginHook().isAuthenticated(player)).thenReturn(true);
        PlayerCommandPreprocessEvent self = new PlayerCommandPreprocessEvent(player, "/premium");
        guard.onCommandPreprocess(self);
        assertFalse(self.isCancelled());
        assertEquals("/fastloginplus:flp premium", self.getMessage());
        PlayerCommandPreprocessEvent admin = new PlayerCommandPreprocessEvent(player, "/authme freemium Alex");
        guard.onCommandPreprocess(admin);
        assertFalse(admin.isCancelled());
        assertEquals("/fastloginplus:flp cracked Alex", admin.getMessage());

        PlayerCommandPreprocessEvent other = new PlayerCommandPreprocessEvent(player, "/premium Steve");
        guard.onCommandPreprocess(other);
        assertTrue(other.isCancelled());
        assertEquals("/premium Steve", other.getMessage());

        when(plugin.getConfig().getBoolean("replace-authme-commands", false)).thenReturn(false);
        when(player.hasPermission("authme.player.premium")).thenReturn(true);
        PlayerCommandPreprocessEvent hint = new PlayerCommandPreprocessEvent(player, "/premium");
        guard.onCommandPreprocess(hint);
        assertTrue(hint.isCancelled());
        assertEquals("/premium", hint.getMessage());
    }

    @Test
    void spigotWithoutPaperCommandMapStillGuardsTraditionalCommands() {
        FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
        Player player = mock(Player.class);
        when(player.getServer()).thenAnswer(invocation -> plugin.getServer());
        when(plugin.isPremiumTakeoverActive()).thenReturn(true);
        when(plugin.getServer().getCommandMap()).thenThrow(new NoSuchMethodError());
        when(plugin.getServer().getPluginCommand("premium").getPlugin().getName()).thenReturn("AuthMe");
        when(player.hasPermission("authme.player.premium")).thenReturn(true);
        AuthMeCommandGuard guard = new AuthMeCommandGuard(plugin);
        PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(player, "/premium");
        guard.onCommandPreprocess(event);
        assertTrue(event.isCancelled());
        when(plugin.getServer().getPluginCommand("premium").getPlugin().getName()).thenReturn("Other");
        PlayerCommandPreprocessEvent other = new PlayerCommandPreprocessEvent(player, "/premium");
        guard.onCommandPreprocess(other);
        assertFalse(other.isCancelled());
    }

    @Test
    void replacementNeverPassesArguments() {
        assertEquals("/fastloginplus:flp premium", AuthMeCommandGuard.replacement("premium", "/premium "));
        assertEquals("/fastloginplus:flp cracked", AuthMeCommandGuard.replacement("freemium", "/AUTHME:FREEMIUM"));
        assertNull(AuthMeCommandGuard.replacement("premium", "/premium Steve"));
        assertNull(AuthMeCommandGuard.replacement("freemium", "/authme:freemium\tSteve"));
    }

    @Test
    void recognisesBothAuthMeCommandsInEveryAcceptedSpelling() {
        assertEquals("premium", AuthMeCommandGuard.normalizeLabel("/premium"));
        assertEquals("freemium", AuthMeCommandGuard.normalizeLabel("/freemium"));
        assertEquals("premium", AuthMeCommandGuard.normalizeLabel("/PREMIUM"));
        assertEquals("premium", AuthMeCommandGuard.normalizeLabel("/Premium"));
        assertEquals("premium", AuthMeCommandGuard.normalizeLabel("/authme:premium"));
        assertEquals("freemium", AuthMeCommandGuard.normalizeLabel("/AUTHME:FREEMIUM"));
        assertEquals("premium", AuthMeCommandGuard.normalizeLabel("/authme:premium extra"));
        assertEquals("premium", AuthMeCommandGuard.normalizeLabel("/premium  \t"));
    }

    @Test
    void ignoresEveryOtherLabel() {
        assertNull(AuthMeCommandGuard.normalizeLabel("/other:premium"));
        assertNull(AuthMeCommandGuard.normalizeLabel("/authme.sub:premium"));
        assertNull(AuthMeCommandGuard.normalizeLabel("/authme:premiums"));
        assertNull(AuthMeCommandGuard.normalizeLabel("/authme:premium:extra"));
        assertNull(AuthMeCommandGuard.normalizeLabel("/premiums"));
        assertNull(AuthMeCommandGuard.normalizeLabel("/authme"));
        assertNull(AuthMeCommandGuard.normalizeLabel("premium"));
        assertNull(AuthMeCommandGuard.normalizeLabel(" //premium"));
        assertNull(AuthMeCommandGuard.normalizeLabel("/"));
        assertNull(AuthMeCommandGuard.normalizeLabel(""));
    }

    @Test
    void staysInertWithoutTheTakeover() {
        List<String> consulted = new ArrayList<>();
        assertNull(AuthMeCommandGuard.blockedLabel(false, "/premium", node -> {
            consulted.add(node);
            return true;
        }, key -> "AuthMe"));
        // AuthMe's command is its own on AuthMe 5.x / after a failed takeover — not even the
        // permission is looked at
        assertTrue(consulted.isEmpty());
    }

    @Test
    void blocksPremiumForAPlayerWhoCouldRunIt() {
        assertEquals("premium", AuthMeCommandGuard.blockedLabel(true, "/premium",
                "authme.player.premium"::equals, key -> "AuthMe"));
    }

    @Test
    void blocksFreemiumForAPlayerWhoCouldRunIt() {
        assertEquals("freemium", AuthMeCommandGuard.blockedLabel(true, "/freemium",
                "authme.player.freemium"::equals, key -> "AuthMe"));
    }

    @Test
    void blocksTheNamespacedForm() {
        assertEquals("premium", AuthMeCommandGuard.blockedLabel(true, "/authme:premium",
                "authme.player.premium"::equals, key -> "AuthMe"));
    }

    @Test
    void resolvesTheActualRegistrationBeforeCheckingPermissions() {
        for (String message : new String[]{"/premium", "/freemium", "/authme:premium", "/authme:freemium"}) {
            assertNull(AuthMeCommandGuard.blockedLabel(true, message, node -> true, key -> "Other"));
            assertNull(AuthMeCommandGuard.blockedLabel(true, message, node -> true, key -> null));
        }
        assertEquals("premium", AuthMeCommandGuard.blockedLabel(true, "/AUTHME:Premium extra",
                node -> true, key -> "authme:premium".equals(key) ? "AuthMe" : "Other"));
        assertNull(AuthMeCommandGuard.blockedLabel(true, "/Premium authme:premium",
                node -> true, key -> "premium".equals(key) ? "Other" : "AuthMe"));
    }

    @Test
    void leavesAPlayerWithoutPermissionToAuthMesOwnMessage() {
        // AuthMe's own NO_PERMISSION message is the answer here; the guard adds nothing
        assertNull(AuthMeCommandGuard.blockedLabel(true, "/freemium", node -> false, key -> "AuthMe"));
    }

    @Test
    void checksTheNodeThatMatchesTheCommand() {
        List<String> premiumChecks = new ArrayList<>();
        assertEquals("premium", AuthMeCommandGuard.blockedLabel(true, "/authme:premium", node -> {
            premiumChecks.add(node);
            return true;
        }, key -> "AuthMe"));
        assertEquals(Collections.singletonList("authme.player.premium"), premiumChecks);

        List<String> freemiumChecks = new ArrayList<>();
        assertEquals("freemium", AuthMeCommandGuard.blockedLabel(true, "/freemium", node -> {
            freemiumChecks.add(node);
            return true;
        }, key -> "AuthMe"));
        assertEquals(Collections.singletonList("authme.player.freemium"), freemiumChecks);
    }

    @Test
    void ignoresAnotherPluginsPremiumCommand() {
        List<String> consulted = new ArrayList<>();
        assertNull(AuthMeCommandGuard.blockedLabel(true, "/other:premium", node -> {
            consulted.add(node);
            return true;
        }, key -> "AuthMe"));
        assertTrue(consulted.isEmpty());
    }

    @Test
    void mapsEachCommandToItsOwnHint() {
        assertEquals("authme-premium-blocked", AuthMeCommandGuard.blockedMessageKey("premium"));
        assertEquals("authme-freemium-blocked", AuthMeCommandGuard.blockedMessageKey("freemium"));
    }

    @Test
    void hintKeysResolveFromTheBundledLanguageFiles() throws IOException {
        for (String language : new String[]{"messages_en.yml", "messages_zh.yml"}) {
            Configuration messages = load(language);
            for (String label : new String[]{"premium", "freemium", "setpremium", "setfreemium"}) {
                String key = AuthMeCommandGuard.blockedMessageKey(label);
                // a dotted key would be a false pass here: both configuration backends split
                // the path on '.' and never find a flat key that contains one
                assertNotNull(messages.get(key), language + " does not resolve " + key);
            }
        }
    }

    private static Configuration load(String resource) throws IOException {
        ConfigurationProvider provider = ConfigurationProvider.getProvider(YamlConfiguration.class);
        try (InputStream stream = AuthMeCommandGuardTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(stream, resource + " is not on the test classpath");
            return provider.load(stream);
        }
    }
}
