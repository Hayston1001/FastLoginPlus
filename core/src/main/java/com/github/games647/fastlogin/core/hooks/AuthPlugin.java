/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.hooks;

import java.util.UUID;

/**
 * Represents a supporting authentication plugin in BungeeCord and Bukkit/Spigot/... servers
 *
 * @param <P> either {@link org.bukkit.entity.Player} for Bukkit or {@link net.md_5.bungee.api.connection.ProxiedPlayer}
 *           for BungeeCord
 */
public interface AuthPlugin<P> {

    /**
     * Routing hint only, never proof of ownership or consent.
     *
     * @param playerName local account name
     * @return owner of a passwordless premium placeholder, or null if absent or unsupported
     * @throws Exception when the registered account cannot be read
     */
    default UUID getPasswordlessPremiumOwner(String playerName) throws Exception {
        return null;
    }

    /**
     * The UUID that owns this local premium account, if the integration stores one.
     *
     * @param playerName the local account name
     * @return the stored owner, or null when no owner is recorded
     * @throws Exception when the owner cannot be read
     */
    default UUID getPremiumOwner(String playerName) throws Exception {
        return null;
    }

    String ALREADY_AUTHENTICATED = "Player {} is already authenticated. Cancelling force login.";

    /**
     * Login the premium (paid account) player after the player joined successfully the server.
     * <p>
     * <strong>This operation will be performed async while the player successfully
     * joined the server.</strong>
     *
     * @param player the player that needs to be logged in
     * @return if the operation was successful
     */
    boolean forceLogin(P player);

    /**
     * Whether the auth plugin already considers this player authenticated.
     * <p>
     * The backend Floodgate pre-login path can authenticate a Bedrock player
     * before the proxy's own force message arrives. A hook that can answer lets
     * the duplicate message be ignored instead of running a second force login.
     * Hooks that cannot answer keep the previous behaviour.
     *
     * @param player the online player
     * @return true when no further force login is needed
     */
    default boolean isAuthenticated(P player) {
        return false;
    }

    /**
     * Forces a register in order to protect the paid account.
     * <p>
     * <strong>This operation will be performed async while the player successfully
     * joined the server.</strong>
     * <p>
     * After a successful registration the player should be logged
     * in too.
     * <p>
     * The method will be called only for premium accounts.
     * So it's recommended to set additionally premium property
     * if possible.
     * <p>
     * Background: If we don't register an account, cracked players
     * could steal the unregistered account from the paid
     * player account
     *
     * @param player the premium account
     * @param password a strong random generated password
     * @return if the operation was successful
     */
    boolean forceRegister(P player, String password);

    /**
     * Whether the message carrying the password FastLogin generated should be sent to the player.
     * <p>
     * The password is only useful if the plugin really stored it: it is the player's only way back
     * into an account FastLogin registered on their behalf, in case the name is ever treated as
     * cracked (an administrator switching them to cracked, a lost premium session, or a server that
     * goes offline mode). Plugins that persist it keep the default.
     * <p>
     * AuthMe 6.0's takeover answers {@code false}: FastLogin pre-creates that record itself with an
     * empty password hash, so the generated password never reaches the database and announcing it
     * would promise something the player cannot use.
     *
     * @return true when the generated password is stored and worth telling the player about
     */
    default boolean notifyGeneratedPassword() {
        return true;
    }

    /**
     * Checks whether an account exists for this player name.
     * <p>
     * This check should check if a cracked player account exists,
     * so we can be sure the premium player doesn't steal the account
     * of that player.
     * <p>
     * This operation will be performed async while the player is
     * connecting.
     *
     * @param playerName player name
     * @return if the player has an account
     * @throws Exception if an error occurred
     */
    boolean isRegistered(String playerName) throws Exception;

    /**
     * Classifies the account behind a name so the login-method decision can tell
     * a password account from one the auth plugin itself established as premium
     * (such a record counts as an upgrade consent).
     * <p>
     * Failures must propagate: the caller maps them to
     * {@link com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState#READ_FAILURE},
     * which fails closed to the password lock and is logged.
     *
     * @param playerName player name
     * @return the account state, never null
     * @throws Exception when the account state cannot be read
     */
    default com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState inspectAccount(
            String playerName) throws Exception {
        return isRegistered(playerName)
                ? com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.PASSWORD_ACCOUNT
                : com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.NONE;
    }
}
