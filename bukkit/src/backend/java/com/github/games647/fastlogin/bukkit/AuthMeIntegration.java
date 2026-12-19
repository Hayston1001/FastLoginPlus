/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit;

import com.github.games647.fastlogin.bukkit.compat.AuthMePremiumIntegrator;
import com.github.games647.fastlogin.bukkit.compat.AuthMeVersionDetector;
import com.github.games647.fastlogin.core.shared.LoginMethodDecider;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;

import java.net.InetSocketAddress;
import java.util.UUID;

/** Account mutations owned exclusively by the selected AuthMe adapter. */
final class AuthMeIntegration {

    final AuthMeVersionDetector version;
    final AuthMePremiumIntegrator accounts;
    private final FastLoginBukkit plugin;
    private volatile boolean takeover;
    private boolean warnedPin;

    AuthMeIntegration(FastLoginBukkit plugin, AuthMeVersionDetector version, AuthMePremiumIntegrator accounts) {
        this.plugin = plugin;
        this.version = version;
        this.accounts = accounts;
    }

    void start() {
        accounts.setCrackedOverrideCheck(plugin::hasCrackedOverride);
        if (!version.isAuthMe6()) {
            plugin.getLog().info("AuthMe {} selected: using standard account handling", version.getVersion());
            return;
        }
        boolean proxy = plugin.getBungeeManager().isEnabled();
        PluginManager manager = plugin.getServer().getPluginManager();
        boolean packetEvents = manager.isPluginEnabled("packetevents");
        takeover = accounts.enforceFlpPremiumControl(proxy);
        pinProxy();
        if (!takeover) {
            plugin.getLog().warn("Failed to fully enforce premium control in AuthMe {}", version.getVersion());
        } else if (shouldWarnAboutCommandLayer(takeover, packetEvents, proxy)) {
            plugin.getLog().warn("PacketEvents is absent. AuthMe's own premium verification is off; "
                    + "FastLoginPlus handles verification and redirects /premium and /freemium to /flp.");
        } else if (!proxy) {
            plugin.getLog().info("Took over AuthMe's premium packet verification");
        }
    }

    static boolean shouldWarnAboutCommandLayer(boolean active, boolean packetEvents, boolean proxy) {
        return active && !packetEvents && !proxy;
    }

    boolean ownsCommands() {
        return takeover;
    }

    private void pinProxy() {
        if (!accounts.pinProxyAutoLoginOff() && !warnedPin) {
            warnedPin = true;
            plugin.getLog().warn("AuthMe proxy auto-login pin was not applied; upstream proxy SSO may remain enabled.");
        }
    }

    void reassert(String reason) {
        // Run after AuthMe's reload/packet-library handler, on the host's lifecycle thread.
        plugin.nextGlobalTick(() -> {
            if (!plugin.isServerFullyStarted()) {
                return;
            }
            pinProxy();
            if (plugin.getBungeeManager().isEnabled()) {
                // Startup enforcement would discard the policy received from the proxy.
                if (accounts.hasProxyAutoLoginPolicy()) {
                    boolean applied = accounts.reassertProxyAutoLogin();
                    takeover = accounts.unregisterPremiumPacketListener() && applied;
                }
            } else {
                plugin.getLog().info("Detected {}; reasserting AuthMe premium control", reason);
                takeover = accounts.enforceFlpPremiumControl(false);
            }
        });
    }

    boolean prepareStandalone(String name, BukkitLoginSession session) {
        if (!accounts.isAuthMePremiumEnabled() || !session.isVerifiedPremium()) {
            return true;
        }
        if (plugin.getConfig().getBoolean("autoLogin")) {
            if (plugin.hasCrackedOverride(name)) {
                return false;
            }
            // A verified identity alone does not authorize conversion of a local password account.
            LoginMethodDecider.Outcome decision;
            try {
                decision = LoginMethodDecider.decide(true, LoginMethodDecider.inspectAccount(
                                plugin.getCore().getAuthPluginHook(), name, session.getUuid()),
                        LoginMethodDecider.standaloneConsent(session),
                        true, plugin.getConfig().getBoolean("auto-register-unknown"));
            } catch (Exception unavailable) {
                plugin.getLog().warn("Could not inspect {} before authentication; keeping the password lock",
                        name, unavailable);
                return true;
            }
            if (decision != LoginMethodDecider.Outcome.AUTO_LOGIN
                    && decision != LoginMethodDecider.Outcome.AUTO_REGISTER_LOGIN) {
                return true;
            }
            UUID uuid = session.getUuid();
            accounts.unregisterPremiumPacketListener();
            if (!accounts.markPlayerAsPremium(name, uuid)) {
                return false;
            }
            accounts.injectPendingPremium(name, uuid);
            accounts.injectVerifiedUuid(name, uuid);
            session.setRegistered(true);
            return true;
        }

        LoginMethodDecider.AccountState account;
        try {
            account = LoginMethodDecider.inspectAccount(
                    plugin.getCore().getAuthPluginHook(), name, session.getUuid());
        } catch (Exception unavailable) {
            plugin.getLog().warn("Could not inspect {} before authentication; keeping the password lock",
                    name, unavailable);
            return false;
        }
        if (account != LoginMethodDecider.AccountState.PREMIUM_OWNED) {
            return true;
        }
        AuthMePremiumIntegrator.ReleaseOutcome release =
                accounts.releaseUnusablePlaceholder(name, session.getUuid());
        // A remaining premium-owned row with this UUID would satisfy AuthMe's own
        // v4 bypass and log the player in despite the disabled policy. Keep the
        // connection on its offline UUID unless the placeholder is gone.
        return release == AuthMePremiumIntegrator.ReleaseOutcome.RELEASED
                || release == AuthMePremiumIntegrator.ReleaseOutcome.ALREADY_ABSENT;
    }

    void prepareConfigure(String name, UUID premiumUuid, UUID connectionUuid, Object connection) {
        if (accounts.isAuthMePremiumEnabled() && accounts.markPlayerAsPremium(name, premiumUuid)) {
            accounts.injectVerifiedUuid(name, premiumUuid);
            closeDialogs(connectionUuid, connection);
        }
    }

    boolean markAfterLogin(Player player, UUID verifiedUuid) {
        if (!accounts.isAuthMePremiumEnabled() || plugin.hasCrackedOverride(player.getName())) {
            return false;
        }
        UUID uuid = AuthMePremiumIntegrator.resolvePremiumUuid(verifiedUuid, player.getUniqueId());
        // ForceLoginTask only needs a second login when this call created the account.
        return uuid != null && accounts.stampPremium(player.getName(), uuid)
                == AuthMePremiumIntegrator.StampResult.CREATED;
    }

    void handlePasswordPolicy(String name, UUID owner, UUID connectionUuid, Object connection,
                              InetSocketAddress address, boolean notify) {
        AuthMePremiumIntegrator.ReleaseOutcome result = accounts.releaseUnusablePlaceholder(name, owner);
        switch (result == null ? AuthMePremiumIntegrator.ReleaseOutcome.FAILED : result) {
            case RELEASED:
            case ALREADY_ABSENT:
            case UUID_MISMATCH:
                plugin.clearPasswordNotice(address, name);
                closeDialogs(connectionUuid, connection);
                if (result == AuthMePremiumIntegrator.ReleaseOutcome.UUID_MISMATCH) {
                    String reason = plugin.getCore().getMessage("ownership-conflict");
                    if (connection != null) {
                        plugin.disconnectConfiguration(name, connection, reason);
                    } else {
                        plugin.denyLogin(name, reason);
                    }
                }
                break;
            default:
                if (notify) {
                    plugin.queuePasswordNotice(address, name, "premium-policy-disabled");
                }
        }
    }

    private void closeDialogs(UUID connectionUuid, Object connection) {
        accounts.closePreJoinRegisterDialog(connectionUuid, connection);
        accounts.closePreJoinLoginDialog(connectionUuid, connection);
    }
}
