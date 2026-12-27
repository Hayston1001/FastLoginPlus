/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.hook;

import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** UserLogin 2.13.1's YAML and offline-UUID profile layout. */
public final class UserLoginHook implements AuthPlugin<Player> {

    private final FastLoginBukkit plugin;
    private final JavaPlugin host;
    private final Class<?> yamlStore;
    private final Method getDatabase;
    private final Method rawPassword;
    private final Method createPassword;
    private final Method getPlayerState;
    private final Method isLoggedIn;
    private final Method authenticate;
    private final Object login;
    private final Object register;

    public UserLoginHook(FastLoginBukkit plugin, JavaPlugin host) {
        this.plugin = plugin;
        this.host = Objects.requireNonNull(host, "UserLogin is not available");
        if (!host.getDescription().getVersion().equals("2.13.1")
                || !host.getClass().getName().equals("com.elchologamer.userlogin.UserLogin")) {
            throw new IllegalStateException("The UserLogin adapter requires version 2.13.1");
        }
        ClassLoader loader = host.getClass().getClassLoader();
        try {
            yamlStore = loader.loadClass("com.elchologamer.userlogin.database.YamlDB");
            Class<?> playerState = loader.loadClass("com.elchologamer.userlogin.ULPlayer");
            Class<?> authType = loader.loadClass("com.elchologamer.userlogin.api.types.AuthType");
            getDatabase = host.getClass().getMethod("getDB");
            rawPassword = yamlStore.getMethod("getRawPassword", UUID.class);
            createPassword = yamlStore.getMethod("createPassword", UUID.class, String.class);
            getPlayerState = playerState.getMethod("get", Player.class);
            isLoggedIn = playerState.getMethod("isLoggedIn");
            authenticate = playerState.getMethod("onAuthenticate", authType);
            login = authType.getField("LOGIN").get(null);
            register = authType.getField("REGISTER").get(null);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("UserLogin API does not match 2.13.1", error);
        }
        requireCompatibleConfig();
    }

    @Override
    public boolean isRegistered(String playerName) throws Exception {
        requireJavaName(playerName);
        requireCompatibleConfig();
        return snapshot(UUIDAdapter.generateOfflineId(playerName)).password != null;
    }

    @Override
    public boolean forceLogin(Player player) {
        return prepare(player, null);
    }

    @Override
    public boolean forceRegister(Player player, String password) {
        return prepare(player, password);
    }

    @Override
    public boolean notifyGeneratedPassword() {
        // Delivery happens at the confirmed write, independently of the cancellable login below.
        return false;
    }

    private boolean prepare(Player player, String newPassword) {
        try {
            String name = player.getName();
            requireJavaName(name);
            UUID key = UUIDAdapter.generateOfflineId(name);
            // Parse on the async auth caller. The player thread checks the exact bytes before mutating.
            Snapshot before = snapshot(key);
            return AuthPlayerThread.call(plugin, player, () -> apply(player, key, before, newPassword));
        } catch (Exception failure) {
            plugin.getLog().warn("UserLogin account could not be read for {} ({})",
                    player.getName(), failure.getClass().getSimpleName());
            return false;
        }
    }

    private boolean apply(Player player, UUID key, Snapshot before, String newPassword) {
        try {
            requireCompatibleConfig();
            if (!key.equals(player.getUniqueId()) || !key.equals(UUIDAdapter.generateOfflineId(player.getName()))) {
                // An online UUID may key a different password account.
                return false;
            }
            Object store = yamlStore.cast(getDatabase.invoke(host));
            synchronized (store) {
                String current = (String) rawPassword.invoke(store, key);
                if (!Objects.equals(before.password, current) || (current == null) != (newPassword != null)
                        || !before.matches(dataFile())) {
                    return false;
                }
                if (newPassword != null) {
                    createPassword.invoke(store, key, newPassword);
                    String written = (String) rawPassword.invoke(store, key);
                    if (!confirmRegistration(plugin, player, newPassword, written, snapshot(key))) {
                        return false;
                    }
                }
            }
            Object state = getPlayerState.invoke(null, player);
            if (newPassword != null || !(boolean) isLoggedIn.invoke(state)) {
                authenticate.invoke(state, newPassword == null ? login : register);
            }
            return (boolean) isLoggedIn.invoke(state);
        } catch (Exception failure) {
            plugin.getLog().warn("UserLogin action not confirmed for {} ({})",
                    player.getName(), failure.getClass().getSimpleName());
            return false;
        }
    }

    static boolean confirmRegistration(FastLoginBukkit plugin, Player player, String password, String written,
                                       Snapshot saved) {
        // UserLogin's YAML writer can swallow a save error. Only announce a confirmed write.
        if (written == null || !written.equals(saved.password)) {
            return false;
        }
        String message = plugin.getCore().getMessageFor("auto-register", player);
        if (message != null) {
            plugin.sendMessage(player, message.replace("%password", password));
        }
        return true;
    }

    private File dataFile() {
        return new File(host.getDataFolder(), "playerData.yml");
    }

    private Snapshot snapshot(UUID key) throws Exception {
        return new Snapshot(dataFile(), key);
    }

    static final class Snapshot {
        private final byte[] contents;
        final String password;

        Snapshot(File file, UUID key) throws Exception {
            contents = Files.readAllBytes(file.toPath());
            YamlConfiguration saved = new YamlConfiguration();
            saved.loadFromString(new String(contents, StandardCharsets.UTF_8));
            Object value = saved.get(key.toString());
            if (value instanceof ConfigurationSection) {
                value = ((ConfigurationSection) value).get("password");
            }
            if (value != null && (!(value instanceof String) || ((String) value).isEmpty())) {
                throw new IllegalStateException("Unusable UserLogin account record");
            }
            password = (String) value;
        }

        boolean matches(File file) throws IOException {
            return Arrays.equals(contents, Files.readAllBytes(file.toPath()));
        }
    }

    private void requireCompatibleConfig() {
        FileConfiguration config = host.getConfig();
        if (!host.isEnabled() || !"yaml".equals(config.getString("database.type", "yaml"))
                || !"playerData.yml".equals(config.getString("database.yaml.file", "playerData.yml"))
                || config.getBoolean("bungeecord.autoLogin") || config.getBoolean("bungeeCord.autoLogin")
                || config.getBoolean("ipRecords.enabled") || config.getLong("ipCache", -1) > 0) {
            throw new IllegalStateException("UserLogin requires default YAML storage and no native auto-login");
        }
    }

    private static void requireJavaName(String name) {
        if (!name.matches("[A-Za-z0-9_]{1,16}")) {
            throw new IllegalArgumentException("Not a valid Java account name");
        }
    }
}
