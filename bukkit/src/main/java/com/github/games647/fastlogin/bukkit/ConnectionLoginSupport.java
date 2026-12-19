/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.core.shared.LoginMethodDecider;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.google.common.cache.Cache;
import org.bukkit.entity.Player;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.Collection;
import java.util.Locale;
import java.util.UUID;

/** Connection-scoped login rejection and notice helpers. */
final class ConnectionLoginSupport {

    private ConnectionLoginSupport() {
    }

    /**
     * Reads the proxy-attested Mojang UUID off the forwarded GameProfile.
     *
     * <p>Read reflectively: this module compiles against spigot-api, while the
     * profile and its properties are Paper types. Returns null unless the property is present
     * and holds a version-4 UUID — a malformed or non-v4 value is treated as "not attested",
     * falling back to the Mojang-lookup path, exactly as if the property was absent.</p>
     *
     * <p>Both proxies write {@link ForwardingAttributes#PREMIUM_UUID_LEGACY}: Paper rebuilds a
     * legacy-forwarded profile through a {@code \w{0,16}} name filter, and the underscore spelling
     * is also read verbatim on modern forwarding. The hyphenated
     * {@link ForwardingAttributes#PREMIUM_UUID} is still accepted for older proxies.</p>
     *
     * @param profile the Paper player profile from the pre-login or configure event
     * @return the attested premium UUID, or null if the proxy attested nothing
     */
    static UUID readForwardedPremiumUuid(Object profile) {
        try {
            Object props = profile.getClass().getMethod("getProperties").invoke(profile);
            for (Object property : (Collection<?>) props) {
                String name = (String) property.getClass().getMethod("getName").invoke(property);
                if (!ForwardingAttributes.isPremiumUuidProperty(name)) {
                    continue;
                }
                String value = (String) property.getClass().getMethod("getValue").invoke(property);
                UUID uuid = UUID.fromString(value);
                // a real Mojang UUID is version 4; anything else is not an attestation
                return uuid.version() == 4 ? uuid : null;
            }
        } catch (Exception ignored) {
            // reflective read failed — treat as absent and fall back
        }
        return null;
    }

    /**
     * Queues the password explanation for a verified premium connection whose UUID stays offline.
     *
     * <p>Only the notice is produced: no record is created, updated or stamped, because the
     * connection does not carry the verified Mojang UUID. The declaration must already have passed
     * the caller's trust check ({@code trustsPremiumAttestation}); this method adds no
     * authentication of its own and grants nothing.</p>
     *
     * <p>The account read and the decision table are evaluated here as well as in
     * {@code allowsIdentityLogin}. Keep both in step when {@code LoginMethodDecider} changes.</p>
     *
     * @param plugin the plugin owning the pending notices and config
     * @param playerName the connecting player name
     * @param declaration an already trusted proxy declaration, or null when none was declared
     */
    static void queuePasswordNoticeForUnrewritableUuid(FastLoginBukkit plugin, String playerName,
            IdentityClaim declaration) {
        if (declaration == null) {
            return;
        }
        IdentityClaim.Facts facts = declaration.getFacts();
        if (facts == null) {
            return;
        }
        LoginMethodDecider.AccountState account;
        try {
            AuthPlugin<Player> authPlugin = plugin.getCore().getAuthPluginHook();
            account = authPlugin == null
                    ? LoginMethodDecider.AccountState.NONE
                    : authPlugin.inspectAccount(playerName);
        } catch (Exception readError) {
            // an unreadable account never earns the explanation, and never unlocks anything
            return;
        }
        if (account != LoginMethodDecider.AccountState.PASSWORD_ACCOUNT) {
            return;
        }
        boolean autoLogin = LoginMethodDecider.resolvePolicyValue(
                facts.policyDeclared(), facts.autoLogin(),
                () -> plugin.getConfig().getBoolean("autoLogin"));
        boolean autoRegisterUnknown = LoginMethodDecider.resolvePolicyValue(
                facts.policyDeclared(), facts.autoRegisterUnknown(),
                () -> plugin.getConfig().getBoolean("auto-register-unknown"));
        LoginMethodDecider.Outcome outcome = LoginMethodDecider.decide(
                true, account, facts.consent(), autoLogin, autoRegisterUnknown);
        if (outcome == LoginMethodDecider.Outcome.AUTO_LOGIN
                || outcome == LoginMethodDecider.Outcome.AUTO_REGISTER_LOGIN) {
            return;
        }
        plugin.queuePasswordNotice(null, playerName, "premium-password-login");
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Queued premium-password-login for {} on an unrewritable UUID", playerName);
        }
    }

    /**
     * Clears any queued password notice for a connection.
     *
     * @param passwordNotices notices keyed by client socket address
     * @param passwordNoticesByName notices keyed by lowercased player name
     * @param address the client socket address, or null
     * @param playerName the player name
     */
    static void clearPasswordNotice(Cache<InetSocketAddress, String> passwordNotices,
            Cache<String, String> passwordNoticesByName, InetSocketAddress address, String playerName) {
        if (address != null) {
            passwordNotices.invalidate(address);
        }
        passwordNoticesByName.invalidate(playerName.toLowerCase(Locale.ROOT));
    }

    /**
     * Queues a password notice for delivery at join.
     *
     * @param passwordNotices notices keyed by client socket address
     * @param passwordNoticesByName notices keyed by lowercased player name
     * @param address the client socket address, or null when it is not readable yet
     * @param playerName the connecting player name
     * @param key the message key to deliver
     */
    static void queuePasswordNotice(Cache<InetSocketAddress, String> passwordNotices,
            Cache<String, String> passwordNoticesByName, InetSocketAddress address,
            String playerName, String key) {
        if (address != null) {
            passwordNotices.put(address, key);
        } else {
            passwordNoticesByName.put(playerName.toLowerCase(Locale.ROOT), key);
        }
    }

    /**
     * Consumes the queued password notice for this connection, if any.
     *
     * @param passwordNotices notices keyed by client socket address
     * @param passwordNoticesByName notices keyed by lowercased player name
     * @param player the joining player
     * @return the message key, or null when no notice is queued
     */
    static String takePasswordNotice(Cache<InetSocketAddress, String> passwordNotices,
            Cache<String, String> passwordNoticesByName, Player player) {
        InetSocketAddress address = player.getAddress();
        String notice = address == null ? null : passwordNotices.asMap().remove(address);
        return notice != null ? notice
                : passwordNoticesByName.asMap().remove(player.getName().toLowerCase(Locale.ROOT));
    }

    /**
     * Disconnects a configuration-phase connection, deferring rejection to join by socket address
     * when the connection API is unavailable.
     *
     * @param logger the plugin logger
     * @param pendingKicks pending rejection messages keyed by client socket address
     * @param playerName the rejected player name
     * @param connection the Paper configuration connection
     * @param reason the localized rejection reason
     */
    static void disconnectConfiguration(Logger logger, Cache<InetSocketAddress, String> pendingKicks,
            String playerName, Object connection, String reason) {
        try {
            Class<?> component = Class.forName("net.kyori.adventure.text.Component");
            Class<?> serializer = Class.forName("net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer");
            Object legacy = serializer.getMethod("legacySection").invoke(null);
            Object message = serializer.getMethod("deserialize", String.class).invoke(legacy, reason);
            Class.forName("io.papermc.paper.connection.PlayerConnection")
                    .getMethod("disconnect", component).invoke(connection, message);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logger.error("Could not disconnect the configuration connection for {}; deferring rejection to join",
                    playerName, failure);
            try {
                Object address = connection.getClass().getMethod("getClientAddress").invoke(connection);
                if (address instanceof InetSocketAddress) {
                    pendingKicks.put((InetSocketAddress) address, reason);
                    return;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Never transfer this denial to another connection with the same name.
            }
            logger.error("Cannot associate deferred rejection for {} with a client socket", playerName);
        }
    }
}
