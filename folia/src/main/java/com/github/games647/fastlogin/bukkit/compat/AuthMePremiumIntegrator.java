/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.compat;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.hooks.PreLoginAuthPlugin.Registration;
import com.github.games647.fastlogin.core.shared.AuthMeProxyReceiverPin;
import com.github.games647.fastlogin.core.shared.AuthMeShapeProbe;
import com.google.common.util.concurrent.Striped;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;


import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Integrates FastLoginPlus with AuthMe 6.0's premium system via reflection.
 *
 * <p>Provides three injection points:
 * <ul>
 *   <li>{@link #injectPendingPremium} — mark a player as pending premium verification</li>
 *   <li>{@link #injectVerifiedUuid} — store a verified Mojang UUID so AuthMe's
 *       {@code shouldSkipPreJoinDialogForPremium()} returns true</li>
 * </ul>
 *
 * <p>All methods are no-ops if AuthMe 6.0 is not detected.
 *
 * <p><b>How instances are found:</b> AuthMe 6.0 uses {@code ch.jalu.injector.Injector} as its DI
 * container. {@code PendingPremiumCache} and {@code PremiumLoginVerifier} are <em>not</em> fields
 * of {@code AuthMeApi} — they are separate beans managed by the injector and injected into
 * internal classes like {@code AsynchronousJoin} and {@code PaperDialogFlowListener}.
 * This class accesses them by reflecting on the {@code AuthMe.injector} field and calling
 * {@code injector.getSingleton(TargetClass.class)}.
 *
 * <p><b>Relocated libraries:</b> some forks move the bundled libraries into their own namespace
 * (for example {@code fr.xephi.authme.libs.ch.jalu.injector.Injector}). The probes therefore accept
 * the upstream coordinates and a relocated name. Only the lookup tolerates the rename; the object
 * graph handed back is still AuthMe's own, so no verification is skipped.
 */
public final class AuthMePremiumIntegrator {

    /** AuthMe's Paper preJoin dialog listener — holds the pending response maps. */
    private static final String PAPER_DIALOG_LISTENER_CLASS =
        "fr.xephi.authme.listener.PaperDialogFlowListener";

    /**
     * AuthMe's proxy message receiver — one of the two components that cache
     * {@code enablePremium} in a field.
     *
     * <p>Package-private for the test suite, which pins that this name still resolves to an
     * AuthMe component implementing {@code SettingsDependent}: a rename upstream would turn the
     * refresh into a silent no-op, which is the very failure mode the refresh exists to remove.
     */
    static final String BUNGEE_RECEIVER_CLASS =
        "fr.xephi.authme.service.bungeecord.BungeeReceiver";

    /** The single parameter type of a {@code SettingsDependent}'s {@code reload} method. */
    private static final String AUTHME_SETTINGS_CLASS = "fr.xephi.authme.settings.Settings";

    /** AuthMe's proxy-channel settings holder, DI type and ConfigMe base type, upstream names. */
    private static final String HOOKS_SETTINGS_CLASS = "fr.xephi.authme.settings.properties.HooksSettings";
    private static final String INJECTOR_CLASS = "ch.jalu.injector.Injector";
    private static final String CONFIGME_PROPERTY_CLASS = "ch.jalu.configme.properties.Property";

    /** Relocation prefix used by forks that move bundled libraries into their own namespace. */
    private static final String AUTHME_LIB_PREFIX = "fr.xephi.authme.libs.";

    private final FastLoginBukkit plugin;
    private final AuthMeVersionDetector versionDetector;
    enum ProxyPremiumPolicy {
        UNKNOWN,
        ON,
        OFF
    }

    private ProxyPremiumPolicy proxyPremiumPolicy = ProxyPremiumPolicy.UNKNOWN;
    private boolean premiumConsumersNeedRefresh;
    private boolean premiumSettingNeedsSave;
    private boolean proxyReceiverPinLogged;
    private final AtomicBoolean policyMismatchWarned = new AtomicBoolean();
    private final AtomicBoolean releaseUnsupportedLogged = new AtomicBoolean();
    private final Striped<Lock> placeholderLocks = Striped.lazyWeakLock(256);

    public enum ReleaseOutcome {
        RELEASED, ALREADY_ABSENT, UUID_MISMATCH, NOT_APPLICABLE, UNSUPPORTED, FAILED
    }

    // Cached reflection handles (lazy-initialized)
    private Object authMeInjector;
    private Object pendingPremiumCache;
    private Object premiumLoginVerifier;
    private Object dataSource;
    private Object playerCache;
    private Object bungeeSender;

    public AuthMePremiumIntegrator(FastLoginBukkit plugin, AuthMeVersionDetector versionDetector) {
        this.plugin = plugin;
        this.versionDetector = versionDetector;
    }

    /**
     * Returns true if AuthMe 6.0 is present AND enablePremium is true in AuthMe's config.
     * Reads enablePremium from AuthMe's config.yml via Bukkit plugin config.
     *
     * @return true if AuthMe 6.0 premium is enabled
     */
    public boolean isAuthMePremiumEnabled() {
        if (!versionDetector.isAuthMe6()) {
            return false;
        }
        try {
            Plugin authMePlugin = Bukkit.getPluginManager().getPlugin("AuthMe");
            if (authMePlugin == null) {
                return false;
            }
            File authMeConfig = new File(authMePlugin.getDataFolder(), "config.yml");
            if (!authMeConfig.exists()) {
                return false;
            }
            YamlConfiguration config = YamlConfiguration.loadConfiguration(authMeConfig);
            return config.getBoolean("settings.enablePremium", false);
        } catch (Exception e) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Could not read AuthMe enablePremium: {}", e);
            }
            return false;
        }
    }



    /**
     * Inject a pending premium entry into AuthMe's PendingPremiumCache.
     * This causes {@code canBypassWithPremium()} to recognize the player's pending premium
     * enrollment on reconnect. No-op if AuthMe 6.0 is not present.
     *
     * @param playerName the player name
     * @param mojangUuid the verified Mojang UUID
     */
    public void injectPendingPremium(String playerName, UUID mojangUuid) {
        if (!versionDetector.isAuthMe6()) {
            return;
        }
        try {
            Object cache = getPendingPremiumCache();
            if (cache == null) {
                return;
            }

            Method addPending = cache.getClass().getMethod(
                "addPending", String.class, UUID.class);
            addPending.invoke(cache, playerName, mojangUuid);
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Injected pending premium for {} into AuthMe", playerName);
            }
        } catch (Exception e) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("PendingPremiumCache injection failed: {}", e);
            }
        }
    }

    /**
     * Store a verified Mojang UUID in AuthMe's PremiumLoginVerifier.
     * This enables {@code shouldSkipPreJoinDialogForPremium()} to find a verified session
     * (60s TTL) so the preJoin dialog is skipped for this player. No-op if AuthMe 6.0 is
     * not present.
     *
     * @param playerName the player name
     * @param mojangUuid the verified Mojang UUID
     */
    public void injectVerifiedUuid(String playerName, UUID mojangUuid) {
        if (!versionDetector.isAuthMe6()) {
            return;
        }
        try {
            Object verifier = getPremiumLoginVerifier();
            if (verifier == null) {
                return;
            }

            Method storeVerified = verifier.getClass().getMethod(
                "storeVerified", String.class, UUID.class);
            storeVerified.invoke(verifier, playerName, mojangUuid);
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("Injected verified UUID for {} into AuthMe", playerName);
            }
        } catch (Exception e) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("PremiumLoginVerifier injection failed: {}", e);
            }
        }
    }

    /**
     * Directly set the premium UUID in AuthMe's database for the given player.
     * If the player has no AuthMe DB record (first login), pre-creates one
     * with the premium UUID already set so that the preJoin dialog is skipped.
     *
     * <p>A null {@code mojangUuid} is refused without touching the database — see
     * {@link #isStampablePremiumUuid(UUID)}.
     *
     * @param playerName the player name
     * @param mojangUuid the verified Mojang UUID (must not be null)
     * @return true if a new DB record was pre-created, false if an existing
     *         record was updated, the UUID was null, or the operation failed
     */
    public boolean markPlayerAsPremium(String playerName, UUID mojangUuid) {
        if (!versionDetector.isAuthMe6()) {
            return false;
        }
        if (!isStampablePremiumUuid(mojangUuid)) {
            // callers can arrive here with null. The proxy sends its verified Mojang UUID
            // in the force message and BungeeListener adopts it, so null means "the proxy
            // verified nothing": a
            // cracked login, Floodgate, a pre-0.7.0 proxy, or the ProtocolSupport path.
            // AuthMe derives isPremium() from premiumUuid != null, so writing null
            // would CLEAR the flag on an existing record rather than set it — and on
            // the first-login branch below it would create an AuthMe account with a
            // null UUID and an empty password hash. Refuse instead; the UUID-bearing
            // marking already ran during the configuration phase or direct
            // verification.
            plugin.getLog().warn(
                "Refusing to mark {} as premium in AuthMe: no verified UUID", playerName);
            return false;
        }
        try {
            Object injector = getAuthMeInjector();
            if (injector == null) {
                return false;
            }

            // Get DataSource from AuthMe's DI injector
            Class<?> dataSourceClass = Class.forName("fr.xephi.authme.datasource.DataSource");
            Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
            Object dataSource = getSingleton.invoke(injector, dataSourceClass);
            if (dataSource == null) {
                return false;
            }

            String lowerName = playerName.toLowerCase(java.util.Locale.ROOT);

            // Get the auth record
            Method getAuth = dataSource.getClass().getMethod("getAuth", String.class);
            Object auth = getAuth.invoke(dataSource, lowerName);
            if (auth == null) {
                // First login: no AuthMe DB record yet. Pre-create one with the
                // premium UUID so that shouldSkipPreJoinDialogForPremium() sees
                // auth.isPremium()=true during the configuration phase (which
                // runs BEFORE PlayerJoinEvent where forceRegister would normally
                // create the record). Without this, AuthMe shows a blocking
                // register dialog that the player must cancel before FLP can act.
                // propagate the failure — marking the session
                // registered on a record that was never created would make
                // ForceLoginTask forceLogin a non-existent AuthMe record and
                // leave the player unauthenticated
                return preCreatePremiumAuth(dataSource, lowerName, playerName, mojangUuid);
            }

            // Set premium UUID on existing record
            Method setPremiumUuid = auth.getClass().getMethod("setPremiumUuid", UUID.class);
            setPremiumUuid.invoke(auth, mojangUuid);

            // Update in database
            Method updatePremium = dataSource.getClass().getMethod(
                "updatePremiumUuid", auth.getClass());
            boolean success = (boolean) updatePremium.invoke(dataSource, auth);

            if (success) {
                // the UUID is logged because a success line reporting a null
                // write was exactly how this went unnoticed before — seeing the real
                // UUID here makes a regression visible in production logs.
                plugin.getLog().info(
                    "Marked {} as premium in AuthMe database (uuid={})", playerName, mojangUuid);
                // Reverse direction: keep the proxy's premium set in sync so
                // AuthMe's own premium path agrees with the database. Gated on a real
                // UUID — never advertise premium for a record we failed to stamp.
                if (mojangUuid != null) {
                    notifyProxyPremiumSet(playerName);
                }
            }
            return false;
        } catch (Exception e) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("markPlayerAsPremium failed: {}", e);
            }
            return false;
        }
    }

    /**
     * Clears AuthMe 6 premium state when switching to password login.
     * AuthMe 5.x has no premium state to clear and keeps the password account.
     *
     * @param playerName the player name
     */
    public void clearPlayerPremium(String playerName) {
        synchronized (placeholderLocks.get(playerName.toLowerCase(java.util.Locale.ROOT))) {
            clearPlayerPremiumLocked(playerName);
        }
    }

    private void clearPlayerPremiumLocked(String playerName) {
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("clearPlayerPremium called for: {}", playerName);
        }

        if (!versionDetector.isAuthMePresent()) {
            plugin.getLog().warn("clearPlayerPremium: AuthMe not present, aborting");
            return;
        }

        String lowerName = playerName.toLowerCase(java.util.Locale.ROOT);

        // let this administrative switch win over a premium marking that is still in
        // flight for the same player — that task would otherwise re-create the record below.
        plugin.markCrackedOverride(lowerName);

        if (versionDetector.isAuthMe6()) {
            // AuthMe 6.0: clear caches + DB premium flag + forceUnregister.
            // Each step is independent — a failure in one does not skip the others.

            // 1. Clear PendingPremiumCache (5-minute TTL).
            try {
                Object cache = getPendingPremiumCache();
                if (cache != null) {
                    Method removePending = cache.getClass().getMethod("removePending", String.class);
                    removePending.invoke(cache, lowerName);
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Removed {} from AuthMe PendingPremiumCache", playerName);
                    }
                }
            } catch (Exception e) {
                plugin.getLog().warn("Failed to clear AuthMe PendingPremiumCache for {}: {}",
                    playerName, e);
            }

            // 2. Clear PremiumLoginVerifier verified session (60-second TTL).
            try {
                Object verifier = getPremiumLoginVerifier();
                if (verifier != null) {
                    AuthMeRegistrationCleanup.prepareVerifiedRemoval(verifier, lowerName).remove();
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Removed {} from AuthMe PremiumLoginVerifier", playerName);
                    }
                }
            } catch (Exception e) {
                plugin.getLog().warn("Failed to clear AuthMe PremiumLoginVerifier for {}: {}",
                    playerName, e);
            }

            // 3. Remove a premium-flagged record; keep a password account that never
            //    carried premium state. A premium account's password is not something the
            //    player can use after switching back (it may be FLP-generated), so it is
            //    deleted and the player registers. But /flp cracked is also the routine
            //    way to admit offline players, and it runs on plain password accounts too:
            //    deleting those would wipe a password nobody asked to change.
            //    Direct reflection on DataSource avoids AuthMeApi's asynchronous
            //    dispatch (Management.runTask() → runTaskOptionallyAsync()), which
            //    would race with the kick.
            try {
                Object ds = getDataSource();
                if (ds == null) {
                    plugin.getLog().warn("Cannot clear AuthMe DB for {}: DataSource not available", playerName);
                } else {
                    Method getAuth = ds.getClass().getMethod("getAuth", String.class);
                    Object auth = getAuth.invoke(ds, lowerName);
                    if (auth == null) {
                        if (plugin.getCore().isDebug()) {
                            plugin.getLog().info("No AuthMe record for {} (switched to cracked)", playerName);
                        }
                    } else if (shouldRemoveAuthMeRecord(isPremium(auth), hasUsablePassword(auth))) {
                        // Premium record or leftover half-created record: delete it so the
                        // player can register a password.
                        Method removeAuth = ds.getClass().getMethod("removeAuth", String.class);
                        boolean removed = (boolean) removeAuth.invoke(ds, lowerName);
                        if (plugin.getCore().isDebug()) {
                            plugin.getLog().info(
                                "AuthMe removeAuth({}) = {} (switched to cracked)", playerName, removed);
                        }
                        if (!removed) {
                            // The record still exists — clear premium_uuid and reset the
                            // password so re-registration is possible.
                            fallbackClearAuthMeRecord(ds, auth, playerName);
                        }
                    } else if (plugin.getCore().isDebug()) {
                        plugin.getLog().info(
                            "Kept AuthMe password account for {} (never premium, switched to cracked)", playerName);
                    }
                }
            } catch (Exception e) {
                plugin.getLog().warn("Failed to unregister {} from AuthMe 6.0", playerName, e);
            }

            // b) Remove from AuthMe's in-memory player cache (synchronous)
            // independent try-block — a DB failure must not skip the
            // cache cleanup (each step is independent, as the comment promises)
            try {
                Object pc = getPlayerCache();
                if (pc == null) {
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Cannot clear AuthMe PlayerCache for {}: not available", playerName);
                    }
                } else {
                    Method removePlayer = pc.getClass().getMethod("removePlayer", String.class);
                    removePlayer.invoke(pc, lowerName);
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Removed {} from AuthMe PlayerCache", playerName);
                    }
                }
            } catch (Exception e) {
                plugin.getLog().warn("Failed to clear AuthMe PlayerCache for {}: {}",
                    playerName, e);
            }

            // the proxy keeps its own premium cache — the DB writes above bypass it.
            notifyProxyPremiumUnset(playerName);
        }
    }

    /**
     * Classifies the AuthMe account behind a name for the login-method decision:
     * no record, a password account, or an account this plugin or AuthMe's own
     * premium flow established as premium. A premium record counts as an upgrade
     * consent; an empty password hash is the other half of that shape.
     * Reflective read failures propagate so the caller can fail closed.
     *
     * @param playerName the player name
     * @return the account state
     * @throws Exception when the AuthMe account cannot be read
     */
    public com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState inspectAccount(String playerName)
            throws Exception {
        String lowerName = playerName.toLowerCase(java.util.Locale.ROOT);
        Object ds = getDataSource();
        if (ds == null) {
            throw new IllegalStateException("AuthMe DataSource is unavailable");
        }
        Method getAuth = ds.getClass().getMethod("getAuth", String.class);
        Object auth = getAuth.invoke(ds, lowerName);
        if (auth == null) {
            return com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.NONE;
        }
        // AuthMe 5.x stores password accounts, not premium ownership.
        if (!versionDetector.isAuthMe6()) {
            return com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.PASSWORD_ACCOUNT;
        }
        boolean premium = (boolean) auth.getClass().getMethod("isPremium").invoke(auth);
        Object password = auth.getClass().getMethod("getPassword").invoke(auth);
        String hash = password == null ? null
                : (String) password.getClass().getMethod("getHash").invoke(password);
        if (premium || (hash != null && hash.isEmpty())) {
            return com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.PREMIUM_OWNED;
        }
        return com.github.games647.fastlogin.core.shared.LoginMethodDecider.AccountState.PASSWORD_ACCOUNT;
    }

    /**
     * Captures immutable account fields immediately after a successful pre-login registration.
     *
     * @param playerName the name this attempt registered
     * @return the row fingerprint, or null when unsupported, absent or unreadable
     */
    public Registration captureRegistration(String playerName) {
        if (!versionDetector.isAuthMe6() || playerName == null) {
            return null;
        }
        String name = playerName.toLowerCase(java.util.Locale.ROOT);
        synchronized (placeholderLocks.get(name)) {
            try {
                Object ds = getDataSource();
                return ds == null ? null : AuthMeRegistrationCleanup.capture(ds, name);
            } catch (Exception | LinkageError error) {
                plugin.getLog().error("AuthMe registration snapshot failed for {} (errorType={})",
                        name, error.getClass().getSimpleName());
                return null;
            }
        }
    }

    public UUID getPasswordlessPremiumOwner(String playerName) throws Exception {
        return versionDetector.isAuthMe6()
                ? AuthMeRegistrationCleanup.passwordlessPremiumOwner(getDataSource(), playerName) : null;
    }

    public UUID getPremiumOwner(String playerName) throws Exception {
        return versionDetector.isAuthMe6() ? AuthMeRegistrationCleanup.premiumOwner(getDataSource(), playerName) : null;
    }

    public Registration bindLinkedRegistration(Registration registration, UUID linkedUuid,
                                               java.util.function.BooleanSupplier passwordMatches) {
        if (!versionDetector.isAuthMe6() || registration == null) {
            return null;
        }
        String name = registration.getPlayerName();
        synchronized (placeholderLocks.get(name)) {
            try {
                Object source = getDataSource();
                return source == null ? null
                        : AuthMeRegistrationCleanup.bind(source, registration, linkedUuid, passwordMatches);
            } catch (Exception | LinkageError error) {
                plugin.getLog().error("AuthMe linked registration update failed for {} (errorType={})",
                        name, error.getClass().getSimpleName());
                return null;
            }
        }
    }

    /**
     * Deletes a still-matching registration on this thread and verifies removal and cache cleanup.
     * The monitor does not turn independent cached/SQL writers into a database transaction.
     *
     * @param registration the fingerprint captured immediately after this attempt's successful insert
     * @return true only after successful removal, cache cleanup and absent readback
     */
    public boolean deleteRegistration(Registration registration) {
        if (!versionDetector.isAuthMe6() || registration == null) {
            return false;
        }
        String name = registration.getPlayerName();
        synchronized (placeholderLocks.get(name)) {
            try {
                Object ds = getDataSource();
                Object players = getPlayerCache();
                Object pending = getPendingPremiumCache();
                Object verifier = getPremiumLoginVerifier();
                return ds != null && players != null && pending != null && verifier != null
                        && AuthMeRegistrationCleanup.delete(ds, registration, players, pending, verifier);
            } catch (Exception | LinkageError error) {
                plugin.getLog().error("AuthMe registration cleanup failed for {} (errorType={})",
                        name, error.getClass().getSimpleName());
                return false;
            }
        }
    }

    /**
     * Releases only an unusable placeholder for a connection the caller has verified.
     * All operations stay on this thread. AuthMe's unregister API queues work and must
     * not be used here: a queued delete would outlive the lock and could delete a new password.
     *
     * @param playerName the verified player's name
     * @param verifiedUuid the connection's verified Mojang UUID, or null when unavailable
     * @return the synchronous release result, never an optimistic queued result
     */
    public ReleaseOutcome releaseUnusablePlaceholder(String playerName, UUID verifiedUuid) {
        if (verifiedUuid == null) {
            return ReleaseOutcome.NOT_APPLICABLE;
        }
        if (!versionDetector.isAuthMe6()) {
            if (releaseUnsupportedLogged.compareAndSet(false, true)) {
                plugin.getLog().info("AuthMe placeholder release unsupported: AuthMe 6 is required");
            }
            return ReleaseOutcome.UNSUPPORTED;
        }
        String lowerName = playerName.toLowerCase(java.util.Locale.ROOT);
        synchronized (placeholderLocks.get(lowerName)) {
            UUID originalUuid = null;
            ReleaseOutcome outcome;
            try {
                Object ds = getDataSource();
                if (ds == null) {
                    throw new IllegalStateException("AuthMe DataSource unavailable");
                }
                Method getAuth = ds.getClass().getMethod("getAuth", String.class);
                Object auth = getAuth.invoke(ds, lowerName);
                if (auth == null) {
                    outcome = ReleaseOutcome.ALREADY_ABSENT;
                } else {
                    originalUuid = (UUID) auth.getClass().getMethod("getPremiumUuid").invoke(auth);
                    Object password = auth.getClass().getMethod("getPassword").invoke(auth);
                    String hash = password == null ? null
                            : (String) password.getClass().getMethod("getHash").invoke(password);
                    if (hash != null && !hash.isEmpty()) {
                        outcome = ReleaseOutcome.NOT_APPLICABLE;
                    } else if (originalUuid != null && !originalUuid.equals(verifiedUuid)) {
                        outcome = ReleaseOutcome.UUID_MISMATCH;
                    } else {
                        // Resolve every handle before deleting. Missing integration must not
                        // delete a row and only then discover that its caches cannot be cleared.
                        Method removeAuth = ds.getClass().getMethod("removeAuth", String.class);
                        Object pending = getPendingPremiumCache();
                        Object verifier = getPremiumLoginVerifier();
                        if (pending == null || verifier == null) {
                            throw new IllegalStateException("AuthMe premium caches unavailable");
                        }
                        Method removePending = pending.getClass().getMethod("removePending", String.class);
                        AuthMeRegistrationCleanup.VerifiedRemoval verified =
                                AuthMeRegistrationCleanup.prepareVerifiedRemoval(verifier, lowerName);
                        auditPlaceholderRelease(playerName, verifiedUuid, originalUuid, "ATTEMPT");
                        boolean removed = (boolean) removeAuth.invoke(ds, lowerName);
                        removePending.invoke(pending, lowerName);
                        verified.remove();
                        if (getAuth.invoke(ds, lowerName) != null) {
                            outcome = ReleaseOutcome.FAILED;
                            plugin.getLog().error("AuthMe placeholder release readback still found a row for {}",
                                    playerName);
                        } else {
                            outcome = removed ? ReleaseOutcome.RELEASED : ReleaseOutcome.ALREADY_ABSENT;
                        }
                    }
                }
            } catch (Exception | LinkageError error) {
                outcome = error instanceof ClassNotFoundException || error instanceof NoSuchMethodException
                        || error instanceof NoSuchFieldException || error instanceof LinkageError
                        ? ReleaseOutcome.UNSUPPORTED : ReleaseOutcome.FAILED;
                // Exceptions from external code can contain credentials. Log only the type.
                plugin.getLog().error("AuthMe placeholder release failed for {} (errorType={})",
                        playerName, error.getClass().getSimpleName());
            }
            auditPlaceholderRelease(playerName, verifiedUuid, originalUuid, outcome.name());
            return outcome;
        }
    }

    private void auditPlaceholderRelease(String playerName, UUID verifiedUuid, UUID originalUuid, String result) {
        plugin.getLog().info("AuthMe placeholder release: name={} verifiedUuid={} originalPremiumUuid={} "
                + "reason=auto-login policy disabled and no usable password result={}",
                playerName, verifiedUuid, originalUuid, result);
    }

    /**
     * Lightweight check called during cracked-session login to detect and clean
     * up stale AuthMe premium records left over from a failed
     * {@link #clearPlayerPremium(String)}. Only triggers full cleanup if the
     * AuthMe record still has {@code isPremium()=true} AND FLP's own profile
     * row exists (a genuine stale /cracked retry) — normal cracked players are
     * not affected.
     *
     * <p>When the AuthMe record is premium-flagged but FLP has no profile row
     * (DB reset, /flp delete or first login), the record is left in place
     * (fail-closed): deleting it would open a registration window for impostors
     * on the premium-verified name, while the surviving record keeps AuthMe's
     * own lockout for the legitimate owner.</p>
     *
     * @param playerName            the player name
     * @param existingCrackedPlayer whether FLP's own profile row exists for this
     *                              player (cracked-session path)
     */
    public void ensureNotPremium(String playerName, boolean existingCrackedPlayer) {
        synchronized (placeholderLocks.get(playerName.toLowerCase(java.util.Locale.ROOT))) {
            ensureNotPremiumLocked(playerName, existingCrackedPlayer);
        }
    }

    private void ensureNotPremiumLocked(String playerName, boolean existingCrackedPlayer) {
        if (!versionDetector.isAuthMe6()) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("ensureNotPremium: {} skipped (not AuthMe 6.0)", playerName);
            }
            return;
        }

        String lowerName = playerName.toLowerCase(java.util.Locale.ROOT);
        try {
            Object ds = getDataSource();
            if (ds == null) {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("ensureNotPremium: {} skipped (DataSource null)", playerName);
                }
                return;
            }

            Method getAuth = ds.getClass().getMethod("getAuth", String.class);
            Object auth = getAuth.invoke(ds, lowerName);
            if (auth == null) {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("ensureNotPremium: {} clean (no AuthMe record)", playerName);
                }
                return;
            }

            Method isPremium = auth.getClass().getMethod("isPremium");
            boolean premium = (boolean) isPremium.invoke(auth);
            if (!premium) {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info(
                        "ensureNotPremium: {} clean (isPremium=false, normal cracked)", playerName);
                }
                return;
            }

            // premium-flagged record: only clean up when FLP's own profile row
            // still exists (stale /cracked retry).  A premium-flagged record
            // without an FLP row is a DB desync — deleting it would open a
            // registration window for impostors, so fail closed and warn.
            if (!shouldClearPremiumRecord(premium, existingCrackedPlayer)) {
                plugin.getLog().warn(
                    "ensureNotPremium: {} is premium-flagged in AuthMe but no FLP profile "
                        + "exists — possible DB desync; leaving record (fail-closed); "
                        + "admin should verify with /authme uuid other {}",
                    playerName, playerName);
                return;
            }

            // Stale premium record from a failed /cracked cleanup
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info(
                    "ensureNotPremium: {} STALE (isPremium=true) → triggering cleanup",
                    playerName);
            }
            clearPlayerPremiumLocked(playerName);
        } catch (Exception e) {
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info(
                "ensureNotPremium check failed for {}: {}", playerName, e);
            }
        }
    }

    /**
     * Decide whether the destructive AuthMe cleanup may run on the
     * cracked-session path (extracted as a pure function for testability).
     *
     * @param authMePremium         whether the AuthMe record is premium-flagged
     * @param existingCrackedPlayer whether FLP's own profile row exists for the player
     * @return true if the record is a stale premium entry that may be cleared
     */
    static boolean shouldClearPremiumRecord(boolean authMePremium, boolean existingCrackedPlayer) {
        return authMePremium && existingCrackedPlayer;
    }

    /**
     * Whether FLP may stamp AuthMe's {@code premium_uuid} column with the given UUID.
     * Extracted as a pure function for testability (mirrors
     * {@link #shouldClearPremiumRecord}).
     *
     * <p>AuthMe derives {@code isPremium()} from {@code premiumUuid != null}, so a null
     * write is not a no-op — it <em>clears</em> the premium flag on an existing record,
     * and on the first-login branch it would create an AuthMe account with a null UUID
     * and an empty password hash. Only a UUID verified against Mojang may be persisted.</p>
     *
     * <p><b>Version, not just nullness.</b> A non-null UUID is not sufficient: AuthMe
     * itself reads v3 as "name-derived, therefore unverified" and only treats v4 as
     * Mojang-issued. Stamping a v3 value makes
     * {@code AsynchronousJoin.canBypassWithPremium}'s v4 comparison miss permanently, so the
     * player silently loses premium auto-login until the record is repaired. Enforcing the
     * version here is what stops this gate from depending on every caller having already
     * filtered its input.</p>
     *
     * @param mojangUuid the UUID to persist, or null when the caller has none
     * @return true if the UUID may be written to AuthMe's database
     */
    static boolean isStampablePremiumUuid(UUID mojangUuid) {
        return mojangUuid != null && mojangUuid.version() == 4;
    }

    /**
     * Picks the UUID to stamp into AuthMe when the login session carries none. Pure so it can be
     * tested directly, like {@link #isStampablePremiumUuid(UUID)}.
     *
     * <p>The version decides: <b>v4</b> is Mojang-issued (the proxy forwarded the verified UUID),
     * <b>v3</b> is name-derived and therefore offline — {@code premiumUuid:false}, a cracked
     * player, or a Floodgate account. AuthMe draws the same distinction in
     * {@code canBypassWithPremium}, so this is not a heuristic invented here.</p>
     *
     * <p>Neither source is trusted for free. The verified UUID travels in the proxy's force
     * message, so the connection-UUID fallback is only needed for an older proxy and the
     * ProtocolSupport path; and the session UUID is no proof on its own, because AuthMe's Velocity
     * premium handler rewrites {@code GameProfileRequestEvent}'s profile to the offline UUID before
     * FLP's listener reads it. Without this gate a verified premium player would be stamped as an
     * offline account, whose only way in is the AuthMe password FLP generated at random.</p>
     *
     * @param sessionUuid    the UUID carried by the login session, null on the proxy paths
     * @param connectionUuid the joining player's UUID on this backend, null if unavailable
     * @return the UUID to stamp, or null when neither source can be trusted
     */
    public static UUID resolvePremiumUuid(UUID sessionUuid, UUID connectionUuid) {
        if (sessionUuid != null && sessionUuid.version() == 4) {
            return sessionUuid;
        }
        if (connectionUuid == null || connectionUuid.version() != 4) {
            return null;
        }
        return connectionUuid;
    }

    /**
     * What {@link #notifyProxyPremium} should do, decided from the two facts that only
     * become known after reflection has run.
     */
    enum ProxySyncDecision {
        /** Push the notification to the proxy. */
        SEND,
        /** Proxy configured, but nobody is online to carry the message — queue it for relay. */
        QUEUE,
        /** No proxy integration configured — nothing to keep in sync, stay silent. */
        SKIP,
        /** Sender unresolvable — a proxy may exist with a stale cache; warn the admin. */
        WARN
    }

    /**
     * Decides how a premium-state change should reach the AuthMe proxy. Extracted as a
     * pure function for testability (mirrors {@link #shouldClearPremiumRecord}).
     *
     * <p>The {@link ProxySyncDecision#SKIP} / {@link ProxySyncDecision#WARN} split carries
     * the load: a server with no proxy integration (direct-connect setups) must not log a
     * warning on every cracked toggle, while an unresolvable sender means the notification
     * silently did not happen — and on the cracked path that leaves the player forced into
     * online-mode and unable to join until the proxy resyncs.</p>
     *
     * <p>{@link ProxySyncDecision#QUEUE} is the fourth case: the proxy is configured, but no
     * player is online to carry the plugin message. AuthMe drops the notification in that
     * state — its {@code BungeeSender} needs a carrier connection — so it is queued for relay
     * instead of being sent into a void.</p>
     *
     * @param senderResolved   whether AuthMe's {@code BungeeSender} could be obtained
     * @param proxyEnabled     whether AuthMe reports its proxy integration as enabled
     * @param carrierAvailable whether a player is online to carry the plugin message
     * @return the action to take
     */
    static ProxySyncDecision decideProxySync(boolean senderResolved, boolean proxyEnabled,
                                             boolean carrierAvailable) {
        if (!senderResolved) {
            return ProxySyncDecision.WARN;
        }
        if (!proxyEnabled) {
            return ProxySyncDecision.SKIP;
        }
        return carrierAvailable ? ProxySyncDecision.SEND : ProxySyncDecision.QUEUE;
    }

    /**
     * Whether the AuthMe record carries a password hash a player could still use.
     * Premium-first records are created with an empty hash and are not usable.
     *
     * @param auth the AuthMe PlayerAuth record (non-null)
     * @return true if the record has a non-empty password hash
     * @throws Exception on reflection failure
     */
    private static boolean hasUsablePassword(Object auth) throws Exception {
        Object hashed = auth.getClass().getMethod("getPassword").invoke(auth);
        if (hashed == null) {
            return false;
        }
        Object hash = hashed.getClass().getMethod("getHash").invoke(hashed);
        return hash instanceof String && !((String) hash).isEmpty();
    }

    /**
     * Whether AuthMe marks the record as premium ({@code premium_uuid != null}).
     *
     * @param auth the AuthMe PlayerAuth record (non-null)
     * @return true if the record is premium
     * @throws Exception on reflection failure
     */
    private static boolean isPremium(Object auth) throws Exception {
        return (boolean) auth.getClass().getMethod("isPremium").invoke(auth);
    }

    /**
     * Decides whether switching to cracked removes the AuthMe record.
     *
     * <p>AuthMe 6 keeps premium accounts without a usable password (FLP pre-creates one
     * with an empty hash) and may have generated the password for a premium player, so a
     * premium record is removed and the player registers. A record that was never premium
     * and already has a password is left alone: {@code /flp cracked} is also the routine
     * way to admit offline players, and removing their password would be data loss.</p>
     *
     * @param premium whether AuthMe marks the record as premium
     * @param usablePassword whether the record has a non-empty password hash
     * @return true if the record should be removed
     */
    static boolean shouldRemoveAuthMeRecord(boolean premium, boolean usablePassword) {
        return premium || !usablePassword;
    }

    /**
     * Fallback for when {@link #clearPlayerPremium(String)} cannot delete the
     * AuthMe database record (removeAuth returns false). Clears the premium UUID
     * so that {@code isPremium()=false} (AuthMe's preJoin dialog will be shown)
     * and resets the password to an empty hash so the player can re-register.
     *
     * @param ds AuthMe's DataSource singleton
     * @param auth the PlayerAuth record (non-null)
     * @param playerName the player name (for logging)
     */
    private void fallbackClearAuthMeRecord(Object ds, Object auth, String playerName) throws Exception {
        plugin.getLog().warn(
            "AuthMe record for {} still exists after removeAuth returned false. "
            + "Falling back to clear premium flag + reset password.", playerName);

        // Clear premium UUID → isPremium() = false
        Method setPremiumUuid = auth.getClass().getMethod("setPremiumUuid", UUID.class);
        setPremiumUuid.invoke(auth, (UUID) null);
        Method updatePremium = ds.getClass().getMethod("updatePremiumUuid", auth.getClass());
        updatePremium.invoke(ds, auth);
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Cleared premium flag for {} in AuthMe (fallback)", playerName);
        }

        // Reset password to empty → player can re-register
        Class<?> hashedPwClass = Class.forName("fr.xephi.authme.security.crypts.HashedPassword");
        Object emptyHash = hashedPwClass.getConstructor(String.class).newInstance("");
        Method setPassword = auth.getClass().getMethod("setPassword", hashedPwClass);
        setPassword.invoke(auth, emptyHash);
        Method saveAuth = ds.getClass().getMethod("saveAuth", auth.getClass());
        saveAuth.invoke(ds, auth);
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Reset password for {} in AuthMe (fallback)", playerName);
        }
    }

    /**
     * Pre-creates a PlayerAuth record with the premium UUID already set,
     * so that AuthMe's preJoin dialog check sees isPremium()=true and
     * skips the blocking register dialog for first-time premium players.
     *
     * <p>Uses reflection to call DataSource.saveAuth(PlayerAuth). The
     * PlayerAuth is built with a empty hash (the player never needs
     * it — premium bypass skips password auth entirely) and the Mojang
     * UUID as both the premium UUID and the player UUID.
     *
     * @param dataSource AuthMe's DataSource singleton
     * @param lowerName lowercase player name (DB key)
     * @param playerName original-case player name (for realName field)
     * @param mojangUuid the verified Mojang UUID
     * @return true when the AuthMe record was created. Its premium UUID may still be
     *         missing — see {@link #persistPreCreatedPremium} — but the row exists either
     *         way, which is what the callers act on. False means no row was inserted.
     * @throws Exception on reflection or database failure
     */
    private boolean preCreatePremiumAuth(Object dataSource, String lowerName,
                                          String playerName, UUID mojangUuid) throws Exception {
        // Build: PlayerAuth.builder().name(lowerName).realName(playerName)
        //   .password(new HashedPassword("")).uuid(mojangUuid).premiumUuid(mojangUuid).build()
        Class<?> hashedPasswordClass = Class.forName(
            "fr.xephi.authme.security.crypts.HashedPassword");
        java.lang.reflect.Constructor<?> hpCtor =
            hashedPasswordClass.getConstructor(String.class);
        Object emptyPassword = hpCtor.newInstance("");

        Class<?> builderClass = Class.forName("fr.xephi.authme.data.auth.PlayerAuth$Builder");
        Object builder = Class.forName("fr.xephi.authme.data.auth.PlayerAuth")
            .getMethod("builder").invoke(null);

        Method nameMethod = builderClass.getMethod("name", String.class);
        nameMethod.invoke(builder, lowerName);

        Method realNameMethod = builderClass.getMethod("realName", String.class);
        realNameMethod.invoke(builder, playerName);

        Method passwordMethod = builderClass.getMethod("password", hashedPasswordClass);
        passwordMethod.invoke(builder, emptyPassword);

        Method uuidMethod = builderClass.getMethod("uuid", UUID.class);
        uuidMethod.invoke(builder, mojangUuid);

        Method premiumUuidMethod = builderClass.getMethod("premiumUuid", UUID.class);
        premiumUuidMethod.invoke(builder, mojangUuid);

        Method buildMethod = builderClass.getMethod("build");
        Object playerAuth = buildMethod.invoke(builder);

        Method saveAuth = dataSource.getClass().getMethod("saveAuth",
            Class.forName("fr.xephi.authme.data.auth.PlayerAuth"));
        boolean success = (boolean) saveAuth.invoke(dataSource, playerAuth);

        if (!success) {
            plugin.getLog().warn(
                "Failed to pre-create premium AuthMe record for {}", playerName);
            return false;
        }

        // saveAuth does NOT insert the premium_uuid column (AuthMe's AbstractSqlDataSource
        // only inserts NAME, NICK_NAME, PASSWORD, SALT, EMAIL, REGISTRATION_DATE,
        // REGISTRATION_IP, UUID), so the UUID needs a second write. That write reports a
        // failure by returning false rather than by throwing (AuthMeColumnsHandler swallows
        // the SQLException), which is why its result must not be discarded: the caller turns
        // it into "the player is registered", and a record without a premium UUID is not a
        // premium record.
        Method setPremiumUuid = playerAuth.getClass().getMethod("setPremiumUuid", UUID.class);
        setPremiumUuid.invoke(playerAuth, mojangUuid);
        Method updatePremium = dataSource.getClass().getMethod(
            "updatePremiumUuid", playerAuth.getClass());
        if (persistPreCreatedPremium(new PremiumStampOps() {

            @Override
            public boolean stampPremiumUuid() {
                try {
                    return (boolean) updatePremium.invoke(dataSource, playerAuth);
                } catch (Exception e) {
                    // Convert, don't swallow: an AuthMe API change (reflection failure) and
                    // a transient DB error both arrive here, and the failure log below has
                    // to let an admin tell which one happened.
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info(
                            "AuthMe premium_uuid write for {} threw: {}", playerName, e);
                    }
                    return false;
                }
            }
        })) {
            plugin.getLog().info(
                "Pre-created premium AuthMe record for {} (uuid={})", playerName, mojangUuid);
            // Reverse direction: the record is premium — tell the proxy so its
            // premium set matches the database instead of waiting for the next resync.
            // Only after a confirmed stamp: advertising premium for a row we failed to
            // stamp is exactly the drift this class exists to prevent.
            if (mojangUuid != null) {
                notifyProxyPremiumSet(playerName);
            }
        } else {
            // The row exists but is not a premium record. AuthMe reads a null premium_uuid
            // as "not premium", so the player is treated as a cracked account whose
            // password hash is empty — they cannot answer the login dialog it triggers,
            // and the session was already started as registered. The next login replays
            // this path and retries the write, so a transient fault repairs itself.
            plugin.getLog().error(
                "Created the AuthMe record for {} but could not persist its premium UUID. "
                + "The player counts as non-premium until that write succeeds; the next "
                + "login retries it. If this repeats, check the database connection and "
                + "AuthMe's schema.", playerName);
        }
        return true;
    }

    /**
     * The premium-UUID write performed right after a record is created. Injected so the
     * retry below can be tested without an AuthMe datasource.
     */
    interface PremiumStampOps {

        /**
         * Attempts to write the premium UUID onto the row that was just created.
         *
         * @return true when AuthMe reports the write as successful
         */
        boolean stampPremiumUuid();
    }

    /**
     * Persists the premium UUID of a freshly pre-created AuthMe record, retrying once.
     *
     * <p>AuthMe reports a failed {@code updatePremiumUuid} by returning false — its
     * {@code AuthMeColumnsHandler} swallows the {@code SQLException} — so ignoring that value
     * leaves the caller believing in a premium record while the row carries no premium UUID.
     * AuthMe reads that null as "not premium", so the player faces a login dialog for an account
     * whose password hash is empty, which nobody can satisfy. One retry covers the transient
     * failures this guards against (SQLite busy, a dropped MySQL connection); the write is
     * idempotent.</p>
     *
     * <p><b>The row is deliberately not rolled back when the write fails.</b> The decisive reason
     * is that callers read this method's {@code true} as "an AuthMe record now exists":
     * {@code FastLoginBukkit.applyPremiumAtConfigure} passes {@code registered=true} on anyway, so
     * a rollback would send it into {@code forceLogin} against a row that is gone — AuthMe does
     * nothing, the player stays unauthenticated and the proxy is told the action succeeded.
     * Deletion is also unverifiable ({@code DataSource.removeAuth} reports success for any DELETE
     * that runs, matched row or not) and buys little: both end states are equally unusable for a
     * password login.</p>
     *
     * @param ops the write, injected so the retry can be tested without a datasource
     * @return true when AuthMe reports the premium UUID as persisted
     */
    static boolean persistPreCreatedPremium(PremiumStampOps ops) {
        if (ops.stampPremiumUuid()) {
            return true;
        }
        // One retry: the failure modes here are transient and the write is idempotent, so a
        // second attempt costs nothing and usually succeeds. Its result is the one returned.
        return ops.stampPremiumUuid();
    }

    /**
     * Notifies the AuthMe proxy (BungeeCord/Velocity) that the given player is no longer
     * premium, so the proxy drops the name from its premium cache.
     *
     * <p>The proxy keeps its own premium name set — fed only by
     * {@code premium.set}/{@code premium.unset} messages or a full resync at proxy start —
     * and drives {@code forceOnlineMode()} from it. Writing AuthMe's database directly (as
     * this class otherwise does) leaves that set untouched, so a player switched to cracked
     * keeps being rejected at connect time until the proxy restarts with a player online to
     * trigger the resync.</p>
     *
     * @param playerName the player name
     * @return true if the notification was handed to AuthMe; false if it was queued
     * for relay or could not be sent
     */
    public boolean notifyProxyPremiumUnset(String playerName) {
        return notifyProxyPremium(playerName, "sendPremiumUnset", "unset", false);
    }

    /**
     * Notifies the AuthMe proxy that the given player is now premium, so the proxy adds the
     * name to its premium cache and forces online-mode verification on the next connection.
     * Counterpart to {@link #notifyProxyPremiumUnset(String)}.
     *
     * @param playerName the player name
     * @return true if the notification was handed to AuthMe; false if it was queued
     * for relay or could not be sent
     */
    public boolean notifyProxyPremiumSet(String playerName) {
        return notifyProxyPremium(playerName, "sendPremiumSet", "set", true);
    }

    /**
     * Resolves AuthMe's {@code BungeeSender} and invokes the given premium notification on
     * it. Silently no-ops when AuthMe's proxy integration is disabled (there is no remote
     * cache to update) and warns when the sender cannot be resolved at all.
     *
     * <p>AuthMe can only deliver this message while a player is online to carry it; its
     * {@code BungeeSender} picks one and otherwise drops the notification after a warning of
     * its own. Instead of sending into that void, the notification is queued and relayed once
     * anybody reaches the play phase. This matters most for {@code premium.unset}: the proxy's
     * premium set drives {@code forceOnlineMode()}, so losing that direction locks a demoted
     * player out until the proxy restarts.</p>
     *
     * @param playerName the player name
     * @param methodName the {@code BungeeSender} method to invoke
     * @param action     short action label used in log messages
     * @param isSet      true for {@code premium.set}, false for {@code premium.unset}
     * @return true if the notification was handed to AuthMe
     */
    private boolean notifyProxyPremium(String playerName, String methodName, String action,
                                       boolean isSet) {
        if (!versionDetector.isAuthMe6()) {
            return false;
        }
        try {
            Object sender = getBungeeSender();
            boolean proxyEnabled = false;
            if (sender != null) {
                Method isEnabled = sender.getClass().getMethod("isEnabled");
                proxyEnabled = Boolean.TRUE.equals(isEnabled.invoke(sender));
            }

            // AuthMe picks its carrier from the very same list (its BukkitService delegates
            // straight to Bukkit#getOnlinePlayers), so this probe cannot count a player that
            // AuthMe would not. BungeeManager is the second gate: AuthMe's bungeecord hook
            // being on does not prove a proxy is in front of this server, and queueing for a
            // proxy that never answers would only rotate the entry forever.
            boolean carrierAvailable = proxyEnabled
                    && plugin.getBungeeManager().isEnabled()
                    && !Bukkit.getOnlinePlayers().isEmpty();

            switch (decideProxySync(sender != null, proxyEnabled, carrierAvailable)) {
                case WARN:
                    warnProxyCacheStale(playerName, action);
                    return false;
                case SKIP:
                    // No proxy integration configured — nothing to keep in sync.
                    return false;
                case QUEUE:
                    if (plugin.getPendingRelayStore().queuePremiumNotice(playerName, isSet)) {
                        // schedule a retry only for a newly queued entry — an entry already
                        // waiting has a live retry task, which reads the latest state at
                        // send time
                        plugin.schedulePremiumRelay(playerName);
                        plugin.getLog().info("Queued AuthMe premium.{} for {} — no online player "
                                + "available as message carrier; relaying once one is",
                            action, playerName);
                    }
                    return false;
                default:
                    Method notify = sender.getClass().getMethod(methodName, String.class);
                    notify.invoke(sender, playerName);
                    // a direct send supersedes anything still queued for the same player
                    plugin.getPendingRelayStore().removePremiumNotice(playerName);
                    if (plugin.getCore().isDebug()) {
                        plugin.getLog().info("Sent premium.{} notification to proxy for {}",
                            action, playerName);
                    }
                    return true;
            }
        } catch (Exception e) {
            warnProxyCacheStale(playerName, action);
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("notifyProxyPremium({}) failed: {}", action, e);
            }
            return false;
        }
    }

    /**
     * Warns that the proxy's premium cache could not be updated. The cracked direction is
     * the dangerous one: a stale entry makes the proxy force online-mode for a player who
     * is no longer premium, locking them out until the proxy resyncs.
     *
     * @param playerName the player name
     * @param action     short action label used in the message
     */
    private void warnProxyCacheStale(String playerName, String action) {
        plugin.getLog().warn(
            "Could not send the AuthMe premium.{} message for {}. If AuthMe runs on both the "
                + "proxy and the backend, the proxy premium cache is now stale: a player switched "
                + "to cracked stays forced into online-mode and cannot join until the proxy "
                + "restarts with a player online to trigger the resync.",
            action, playerName);
    }

    // --- Reflection helpers ---

    /**
     * Returns AuthMe's {@code ch.jalu.injector.Injector} instance by reflecting on the
     * {@code AuthMe.injector} field. Cached after first successful lookup.
     *
     * @return the injector instance, or null if not found
     */
    private synchronized Object getAuthMeInjector() throws Exception {
        if (authMeInjector != null) {
            return authMeInjector;
        }
        Plugin authMePlugin = Bukkit.getPluginManager().getPlugin("AuthMe");
        if (authMePlugin == null) {
            return null;
        }
        authMeInjector = findInjector(authMePlugin);
        if (authMeInjector != null) {
            return authMeInjector;
        }
        if (plugin.getCore().isDebug()) {
            plugin.getLog().info("Could not find AuthMe's Injector field");
        }
        return null;
    }

    // Finds AuthMe's injector field, accepting the library at its upstream or a relocated name.
    static Object findInjector(Object authMePlugin) throws IllegalAccessException {
        for (Class<?> type = authMePlugin.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (isJaluType(field.getType().getName(), INJECTOR_CLASS)) {
                    field.setAccessible(true);
                    return field.get(authMePlugin);
                }
            }
        }
        return null;
    }

    /**
     * Whether a reflected type name is the Jalu type, exact or under any relocation prefix.
     *
     * @param actualTypeName the name observed through reflection
     * @param originalName   the upstream fully qualified name
     * @return true when the name matches exactly or carries a relocation prefix
     */
    static boolean isJaluType(String actualTypeName, String originalName) {
        return actualTypeName != null
                && (actualTypeName.equals(originalName) || actualTypeName.endsWith("." + originalName));
    }

    // Resolves a library class, falling back to the relocated candidates in order.
    static Class<?> resolveRelocated(String original, String... relocatedNames)
            throws ClassNotFoundException {
        try {
            return Class.forName(original);
        } catch (ClassNotFoundException originalMissing) {
            for (String relocatedName : relocatedNames) {
                try {
                    return Class.forName(relocatedName);
                } catch (ClassNotFoundException ignored) {
                    // try the next candidate
                }
            }
            throw originalMissing;
        }
    }

    // Resolves ConfigMe's {@code Property} base type, accepting a relocated copy.
    private static Class<?> configMePropertyClass() throws ClassNotFoundException {
        String[] prefixes = relocationPrefixes();
        String[] candidates = new String[prefixes.length];
        for (int i = 0; i < prefixes.length; i++) {
            candidates[i] = prefixes[i] + CONFIGME_PROPERTY_CLASS;
        }
        return resolveRelocated(CONFIGME_PROPERTY_CLASS, candidates);
    }

    // Relocation prefixes to try, most specific first.
    private static String[] relocationPrefixes() {
        Plugin authMePlugin = Bukkit.getPluginManager().getPlugin("AuthMe");
        String derived = authMePlugin == null || authMePlugin.getClass().getPackage() == null ? null
                : authMePlugin.getClass().getPackage().getName() + ".libs.";
        return derived == null || derived.equals(AUTHME_LIB_PREFIX)
                ? new String[] {AUTHME_LIB_PREFIX} : new String[] {derived, AUTHME_LIB_PREFIX};
    }

    // Whether AuthMe's own proxy channel is enabled; read before the shape gate.
    boolean proxyChannelEnabled(Object injector) throws ReflectiveOperationException {
        Method singleton = injector.getClass().getMethod("getSingleton", Class.class);
        Object settings = singleton.invoke(injector, Class.forName(AUTHME_SETTINGS_CLASS));
        Object enabled = Class.forName(HOOKS_SETTINGS_CLASS).getField("BUNGEECORD").get(null);
        Method get = settings.getClass().getMethod("getProperty", configMePropertyClass());
        return Boolean.TRUE.equals(get.invoke(settings, enabled));
    }

    /**
     * Gets the {@code PendingPremiumCache} singleton from AuthMe's DI injector.
     * The injector's {@code getSingleton()} method returns the managed instance.
     *
     * @return the PendingPremiumCache instance, or null if not found
     */
    private synchronized Object getPendingPremiumCache() throws Exception {
        if (pendingPremiumCache != null) {
            return pendingPremiumCache;
        }
        Object injector = getAuthMeInjector();
        if (injector == null) {
            return null;
        }
        Class<?> cacheClass = Class.forName("fr.xephi.authme.service.PendingPremiumCache");
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        pendingPremiumCache = getSingleton.invoke(injector, cacheClass);
        return pendingPremiumCache;
    }

    /**
     * Gets the {@code PremiumLoginVerifier} singleton from AuthMe's DI injector.
     * The injector's {@code getSingleton()} method returns the managed instance.
     *
     * @return the PremiumLoginVerifier instance, or null if not found
     */
    private synchronized Object getPremiumLoginVerifier() throws Exception {
        if (premiumLoginVerifier != null) {
            return premiumLoginVerifier;
        }
        Object injector = getAuthMeInjector();
        if (injector == null) {
            return null;
        }
        Class<?> verifierClass = Class.forName("fr.xephi.authme.service.PremiumLoginVerifier");
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        premiumLoginVerifier = getSingleton.invoke(injector, verifierClass);
        return premiumLoginVerifier;
    }

    /**
     * Gets the {@code DataSource} singleton from AuthMe's DI injector.
     *
     * @return the DataSource instance, or null if not found
     */
    private synchronized Object getDataSource() throws Exception {
        if (dataSource != null) {
            return dataSource;
        }
        Object injector = getAuthMeInjector();
        if (injector == null) {
            return null;
        }
        Class<?> dsClass = Class.forName("fr.xephi.authme.datasource.DataSource");
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        dataSource = getSingleton.invoke(injector, dsClass);
        return dataSource;
    }

    /**
     * Gets the {@code BungeeSender} singleton from AuthMe's DI injector. This is the
     * same instance AuthMe's own {@code PremiumService} uses, so invoking its
     * notification methods produces exactly the plugin messages AuthMe itself would
     * send — no direct database writes, no AuthMe command feedback, no player kick.
     *
     * @return the BungeeSender instance, or null if not found
     */
    private synchronized Object getBungeeSender() throws Exception {
        if (bungeeSender != null) {
            return bungeeSender;
        }
        Object injector = getAuthMeInjector();
        if (injector == null) {
            return null;
        }
        Class<?> senderClass = Class.forName("fr.xephi.authme.service.bungeecord.BungeeSender");
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        bungeeSender = getSingleton.invoke(injector, senderClass);
        return bungeeSender;
    }

    /**
     * Gets the {@code PlayerCache} singleton from AuthMe's DI injector.
     *
     * @return the PlayerCache instance, or null if not found
     */
    private Object getPlayerCache() throws Exception {
        if (playerCache != null) {
            return playerCache;
        }
        Object injector = getAuthMeInjector();
        if (injector == null) {
            return null;
        }
        Class<?> cacheClass = Class.forName("fr.xephi.authme.data.auth.PlayerCache");
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        playerCache = getSingleton.invoke(injector, cacheClass);
        return playerCache;
    }

    /**
     * Forces AuthMe's {@code settings.enablePremium} to {@code true}.
     *
     * <p>This is required because AuthMe 6.0 short-circuits ALL premium checks
     * (preJoin dialog skip, canBypassWithPremium, PremiumService) when
     * {@code enablePremium=false}. FLP does the actual Mojang verification via
     * ProtocolLib, but AuthMe's checks must still be "unlocked" for FLP's
     * injected state to be read.
     *
     * <p>Implementation:
     * <ol>
     *   <li>Modify AuthMe's config.yml on disk (persisted across restarts)</li>
     *   <li>Call Settings.setProperty(ENABLE_PREMIUM, true) to update memory</li>
     *   <li>Call Settings.save() to persist to disk</li>
     *   <li>Refresh every component that caches {@code enablePremium} in a field
     *       (PacketEventsService and BungeeReceiver) — see
     *       {@link #reloadEnablePremiumConsumers}</li>
     * </ol>
     *
     * @return true if the operation succeeded
     */
    public synchronized boolean forceEnablePremium() {
        return setPremiumEnabled(true, false);
    }

    /**
     * Applies an explicitly declared proxy policy through the existing Settings/consumer mechanism.
     *
     * @param enabled the trusted proxy's autoLogin value, never a locally inferred value
     * @return whether settings and the required consumer refresh succeeded
     */
    public synchronized boolean applyProxyAutoLogin(boolean enabled) {
        proxyPremiumPolicy = enabled ? ProxyPremiumPolicy.ON : ProxyPremiumPolicy.OFF;
        return setPremiumEnabled(enabled, false);
    }

    /**
     * Reapplies the last declared policy after AuthMe's reload, including cached consumers.
     * Unknown policy is a successful no-op, not an implicit request to enable premium.
     *
     * @return whether synchronization succeeded
     */
    public synchronized boolean reassertProxyAutoLogin() {
        return proxyPremiumPolicy == ProxyPremiumPolicy.UNKNOWN
                || setPremiumEnabled(proxyPremiumPolicy == ProxyPremiumPolicy.ON, true);
    }

    /**
     * Disables AuthMe's independent proxy login receiver without disabling notifications.
     * No old secret is logged, backed up, or restored when FLP is removed.
     *
     * <p>The shape gate applies only while AuthMe's proxy channel is enabled. With the
     * channel off there is no receiver that could auto-login, so a standalone server on
     * another build must not be told its shape is unsupported.
     *
     * @return whether the pin succeeded or the integration is absent/disabled
     */
    public synchronized boolean pinProxyAutoLoginOff() {
        if (!versionDetector.isAuthMePresent()) {
            plugin.getLog().info("AuthMe 6 proxy receiver absent; skipping proxy auto-login pin");
            return true;
        }
        try {
            Object injector = getAuthMeInjector();
            if (injector == null) {
                throw new IllegalStateException("AuthMe injector unavailable");
            }
            if (!proxyChannelEnabled(injector)) {
                // nothing AuthMe could auto-login through, so no shape check is needed
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("AuthMe proxy channel is disabled; nothing to pin");
                }
                return true;
            }
            AuthMeShapeProbe.Result shape = proxyReceiverShape(injector);
            if (!AuthMeShapeProbe.isApproved(shape)) {
                plugin.getLog().error("AuthMe proxy receiver shape is unexpected; proxy auto-login "
                        + "disablement is NOT guaranteed. Update FastLoginPlus or use a supported "
                        + "AuthMe build.");
                return false;
            }
            if (plugin.getCore().isDebug()) {
                plugin.getLog().info("AuthMe proxy receiver shape: " + shape.getDescriptor());
            }
            boolean active = pinProxyReceiver(injector);
            if (active && !proxyReceiverPinLogged) {
                plugin.getLog().warn("AuthMe proxy auto-login, including cross-server SSO, is disabled; "
                        + "password players must log in again after switching servers. "
                        + "Hooks.bungeecord stays enabled. Restore Hooks.proxySharedSecret yourself "
                        + "if FastLoginPlus is removed.");
                proxyReceiverPinLogged = true;
            }
            return true;
        } catch (ClassNotFoundException ex) {
            plugin.getLog().error("AuthMe proxy receiver integration classes are missing or renamed; "
                    + "proxy auto-login disablement is NOT guaranteed. Update FastLoginPlus or use "
                    + "a supported AuthMe build.");
            return false;
        } catch (Exception | LinkageError ex) {
            // Exception messages and causes can contain configuration values, including secrets.
            plugin.getLog().error("Failed to pin/read back AuthMe Hooks.proxySharedSecret as empty; "
                    + "proxy auto-login is NOT guaranteed disabled. Check the AuthMe build or "
                    + "update FastLoginPlus.");
            return false;
        }
    }

    AuthMeShapeProbe.Result proxyReceiverShape(Object injector) throws ClassNotFoundException {
        return AuthMeShapeProbe.probeProxyReceiver(injector, Class.forName(AUTHME_SETTINGS_CLASS),
                Class.forName(HOOKS_SETTINGS_CLASS), configMePropertyClass(),
                Class.forName(BUNGEE_RECEIVER_CLASS));
    }

    boolean pinProxyReceiver(Object injector) throws ReflectiveOperationException {
        return AuthMeProxyReceiverPin.pin(injector, Class.forName(AUTHME_SETTINGS_CLASS),
                Class.forName(HOOKS_SETTINGS_CLASS), configMePropertyClass(), Class.forName(BUNGEE_RECEIVER_CLASS));
    }

    /**
     * Whether a trusted proxy has supplied a policy that can be reasserted.
     *
     * @return false while startup policy is unknown
     */
    public synchronized boolean hasProxyAutoLoginPolicy() {
        return proxyPremiumPolicy != ProxyPremiumPolicy.UNKNOWN;
    }

    // Package-visible to test remembered-policy/reload requests separately from AuthMe's private DI graph.
    boolean setPremiumEnabled(boolean enabled, boolean refreshConsumers) {
        if (!versionDetector.isAuthMe6()) {
            return false;
        }
        try {
            Object injector = getAuthMeInjector();
            if (injector == null) {
                // a silent failure here leaves the whole 6.0
                // integration dead without any signal — warn loudly
                plugin.getLog().warn("AuthMe injector not found — cannot enforce"
                        + " FastLogin premium control (is the AuthMe version supported?)");
                return false;
            }

            // 1. Get Settings singleton from AuthMe's DI injector
            Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
            Class<?> settingsClass = Class.forName("fr.xephi.authme.settings.Settings");
            Object settings = getSingleton.invoke(injector, settingsClass);
            if (settings == null) {
                return false;
            }

            // 2. Check current value
            Class<?> premiumSettingsClass = Class.forName(
                "fr.xephi.authme.settings.properties.PremiumSettings");
            Field enablePremiumField = premiumSettingsClass.getField("ENABLE_PREMIUM");
            Object enablePremiumProperty = enablePremiumField.get(null);

            Class<?> propertyBase = configMePropertyClass();
            Method getProperty = settings.getClass().getMethod("getProperty", propertyBase);
            boolean currentValue = (boolean) getProperty.invoke(settings, enablePremiumProperty);

            warnIfPolicyDisabled(currentValue, enabled);
            if (currentValue == enabled && !refreshConsumers && !premiumConsumersNeedRefresh) {
                return true;
            }

            premiumConsumersNeedRefresh = true;
            boolean changed = currentValue != enabled;
            if (changed) {
                // Persist the same setting as the startup takeover; never alter player records/lists.
                Method setProperty = settings.getClass().getMethod("setProperty",
                    propertyBase, Object.class);
                premiumSettingNeedsSave = true;
                setProperty.invoke(settings, enablePremiumProperty, enabled);
            }
            if (premiumSettingNeedsSave) {
                settings.getClass().getMethod("save").invoke(settings);
                premiumSettingNeedsSave = false;
            }
            if (changed && enabled) {
                plugin.getLog().info(
                    "FLP has forced AuthMe's enablePremium=true (was false). "
                    + "FLP handles Mojang verification; AuthMe's premium checks are now unlocked.");
            }

            // 4. Refresh every component that caches enablePremium, so the forced value takes
            //    effect without a restart or a manual /authme reload
            reloadEnablePremiumConsumers(injector, settings);
            premiumConsumersNeedRefresh = false;

            return true;
        } catch (Exception e) {
            plugin.getLog().error("Failed to synchronize AuthMe enablePremium={}", enabled, e);
            return false;
        }
    }

    void warnIfPolicyDisabled(boolean wasEnabled, boolean enabled) {
        if (proxyPremiumPolicy == ProxyPremiumPolicy.OFF && wasEnabled && !enabled
                && policyMismatchWarned.compareAndSet(false, true)) {
            plugin.getLog().warn("Proxy declared autoLogin=false but AuthMe enablePremium was true; "
                    + "synchronizing AuthMe premium mode to false. "
                    + "FLP does not edit player records or proxy premium lists.");
        }
    }

    /**
     * Refreshes the components that cache {@code enablePremium} in a field, so the value FLP has
     * just forced in memory takes effect.
     *
     * <p>AuthMe's {@code SettingsDependent} contract is "classes that keep a local copy of certain
     * settings" — such a component picks up a new value only when {@code reload(Settings)} is called
     * on it. Exactly two components cache this one (checked against AuthMe 6.0.1 by following every
     * {@code ENABLE_PREMIUM} reference; the other seven read it on each use):
     * {@code PacketEventsService} and {@code BungeeReceiver}. A stale {@code BungeeReceiver} answers
     * the next {@code proxy.started} with an empty premium list, which wipes the proxy's cache of
     * verified premium players.
     *
     * <p>Deliberately not a full {@code SettingsDependent} refresh (what AuthMe's own
     * {@code /authme reload} performs): that would call {@code reload()} on twelve further
     * components to fix one known stale field.
     *
     * @param injector AuthMe's DI injector
     * @param settings AuthMe's Settings singleton
     * @throws Exception when PacketEventsService cannot be reloaded
     */
    private void reloadEnablePremiumConsumers(Object injector, Object settings) throws Exception {
        // unchanged from before this fix: a failure here still fails the whole force
        reloadPacketEventsService(injector, settings);

        // this one must only warn on failure — see refreshCachedEnablePremium
        refreshCachedEnablePremium(BUNGEE_RECEIVER_CLASS, AUTHME_SETTINGS_CLASS, injector, settings,
            failure -> plugin.getLog().warn("Could not refresh AuthMe's BungeeReceiver after forcing"
                + " enablePremium — the proxy's premium list may be wiped on the next"
                + " proxy.started message: {}", failure));
    }

    /**
     * Refreshes one AuthMe component that caches {@code enablePremium} in a field.
     *
     * <p>The two failure kinds are kept apart on purpose. A component this AuthMe build does not
     * ship — the class is looked up by name — is normal and silent: not every build has every
     * component, and warning on it would fire on every startup of such a build. A component that
     * exists but cannot be reloaded is handed to {@code warnOnFailure}. Neither is propagated:
     * a throw here would reach {@code forceEnablePremium}'s catch, which turns any exception into a
     * {@code false} return and marks the whole AuthMe integration as failed — a disproportionate
     * answer to a possibly stale proxy premium list.
     *
     * <p>The two class names are parameters rather than constants inside this method so that the
     * refresh can be exercised against a stand-in component — the same reason
     * {@link #persistPreCreatedPremium} takes its write as a parameter.
     *
     * @param consumerClassName the AuthMe component's class name
     * @param settingsClassName the settings class its {@code reload} method takes as its argument
     * @param injector          AuthMe's DI injector
     * @param settings          AuthMe's Settings singleton
     * @param warnOnFailure     receives the cause when the component exists but cannot be reloaded
     * @return true when the component was reloaded
     */
    static boolean refreshCachedEnablePremium(String consumerClassName, String settingsClassName,
            Object injector, Object settings, Consumer<Exception> warnOnFailure) {
        try {
            Class<?> consumerClass = Class.forName(consumerClassName);
            Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
            Object consumer = getSingleton.invoke(injector, consumerClass);
            if (consumer == null) {
                // the injector never created this component — nothing to refresh
                return false;
            }
            Method reload = consumerClass.getMethod("reload", Class.forName(settingsClassName));
            reload.invoke(consumer, settings);
            return true;
        } catch (ClassNotFoundException e) {
            // this AuthMe build has no such component — normal, not a failure
            return false;
        } catch (Exception e) {
            warnOnFailure.accept(e);
            return false;
        }
    }

    /**
     * Removes AuthMe's {@code PremiumVerificationPacketListener} so FLP's ProtocolLib listener is
     * the sole packet-level Mojang verification — and leaves AuthMe itself believing the listener
     * is still registered, so it does not put it back.
     *
     * <p>With {@code enablePremium=true} AuthMe registers its own PacketEvents listener for
     * START/ENCRYPTION_RESPONSE. It is redundant — FLP verifies and injects the result into
     * AuthMe's own state (PendingPremiumCache, PremiumLoginVerifier) — and it conflicts with FLP's
     * listener.</p>
     *
     * <p><b>Why the flag is left at {@code true}:</b> {@code PacketEventsService.setup()} registers
     * only {@code if (!premiumVerificationRegistered)}, and it runs again on every {@code /authme
     * reload} and whenever the {@code packetevents} plugin is enabled. Writing {@code false} would
     * invite AuthMe to re-register the listener and silently restore the double interception, so
     * leaving it {@code true} makes {@code setup()} skip instead. In AuthMe 6.0.0/6.0.1 the field
     * appears only in {@code setup()} and {@code disable()}, never in a business rule, so it drives
     * nothing else.</p>
     *
     * <p>Two upstream paths do reset it ({@code disable()}, and {@code setup()}'s else-branch when
     * {@code enablePremium} turns false), so calling this again is safe and cheap — it is the
     * re-assert primitive behind {@code AuthMeTakeoverListener} and the login-time fallback.</p>
     *
     * <p>Uses AuthMe's own {@code PacketInterceptionAdapter.unregisterPremiumVerification()}, which
     * null-guards the listener, so calling it with nothing registered is a no-op. Silently: only
     * the caller knows what its triggering event deserves to log.</p>
     *
     * @return true when AuthMe's object graph was driven successfully; false when the listener
     *         could not be removed (it may still be registered)
     */
    public boolean unregisterPremiumPacketListener() {
        if (!versionDetector.isAuthMe6()) {
            return false;
        }
        try {
            Object injector = getAuthMeInjector();
            if (injector == null) {
                return false;
            }

            // Get PacketInterceptionAdapter (implemented by the platform adapter, which
            // delegates to PacketEventsListenerRegistry)
            Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
            Class<?> adapterClass = Class.forName(
                "fr.xephi.authme.platform.PacketInterceptionAdapter");
            Object adapter = getSingleton.invoke(injector, adapterClass);
            if (adapter == null) {
                return false;
            }

            // Call unregisterPremiumVerification() on the adapter. Upstream null-guards the
            // listener, so this is a no-op when there is nothing registered (no PacketEvents,
            // proxy mode, or a previous call already removed it).
            Method unregister = adapterClass.getMethod("unregisterPremiumVerification");
            unregister.invoke(adapter);

            // leave AuthMe's flag at "registered" so its own reload path
            // (PacketEventsService.setup()) skips re-registration — see the javadoc
            Class<?> pesClass = Class.forName(
                "fr.xephi.authme.listener.packetevents.PacketEventsService");
            Object pes = getSingleton.invoke(injector, pesClass);
            if (pes != null) {
                Field registeredField = pesClass.getDeclaredField("premiumVerificationRegistered");
                registeredField.setAccessible(true);
                registeredField.setBoolean(pes, true);
            }

            return true;
        } catch (Exception e) {
            plugin.getLog().warn("Failed to unregister premium packet listener: {}", e);
            return false;
        }
    }

    /**
     * Performs standalone AuthMe 6.0 takeover: forces enablePremium=true and
     * unregisters AuthMe's redundant packet listener. Called once at startup after
     * AuthMe has fully initialized; the individual halves are what later re-assertions
     * use (see {@link #unregisterPremiumPacketListener()}).
     *
     * @return true if both operations succeeded
     */
    public boolean enforceFlpPremiumControl() {
        return enforceFlpPremiumControl(false);
    }

    /**
     * Takes over verification without inventing a proxy policy at startup.
     *
     * @param proxyMode whether the initialized backend proxy manager is enabled
     * @return whether required startup operations succeeded
     */
    public synchronized boolean enforceFlpPremiumControl(boolean proxyMode) {
        if (!versionDetector.isAuthMe6()) {
            return false;
        }
        if (proxyMode) {
            proxyPremiumPolicy = ProxyPremiumPolicy.UNKNOWN;
        }
        boolean forced = proxyMode || forceEnablePremium();
        boolean unregistered = unregisterPremiumPacketListener();
        if (!proxyMode && forced && !unregistered) {
            // half-applied state — enablePremium was persisted but
            // AuthMe's packet listener may still be registered, which would
            // double-intercept START/ENCRYPTION_RESPONSE
            plugin.getLog().warn("enablePremium was set but AuthMe's premium packet"
                    + " listener could not be unregistered — verify no double"
                    + " interception of login packets occurs");
        }
        return forced && unregistered;
    }

    /**
     * Reloads AuthMe's PacketEventsService so it re-evaluates listener
     * registration with the updated enablePremium setting.
     *
     * @param injector AuthMe's DI injector
     * @param settings AuthMe's Settings singleton
     */
    private void reloadPacketEventsService(Object injector, Object settings) throws Exception {
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        Class<?> pesClass = Class.forName(
            "fr.xephi.authme.listener.packetevents.PacketEventsService");
        Object pes = getSingleton.invoke(injector, pesClass);
        if (pes == null) {
            return;
        }
        // Call reload(settings) which re-reads enablePremium and calls setup()
        Method reload = pesClass.getMethod("reload",
            Class.forName("fr.xephi.authme.settings.Settings"));
        reload.invoke(pes, settings);
    }

    /**
     * Closes AuthMe 6.0's blocking preJoin registration dialog for the given
     * player by completing the pending register response CompletableFuture.
     *
     * @param playerId   the player's connection UUID (v3 or v4, as assigned by Paper)
     * @param connection the Paper {@code PlayerConfigurationConnection} of this login
     *                   attempt, or null when unavailable — used to resolve AuthMe
     *                   6.0.1's per-connection dialog session id
     */
    public void closePreJoinRegisterDialog(UUID playerId, Object connection) {
        if (!versionDetector.isAuthMe6()) {
            return;
        }
        try {
            Object dialogListener = getPaperDialogFlowListener();
            if (dialogListener == null) {
                return;
            }
            if (completePreJoinDialog(dialogListener, "pendingRegisterResponses",
                    connection, playerId)) {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Closed AuthMe preJoin register dialog for {}", playerId);
                }
            }
        } catch (Exception e) {
            plugin.getLog().warn("Failed to close AuthMe preJoin dialog: {}", e);
        }
    }

    /**
     * Closes AuthMe 6.0's blocking preJoin login dialog for the given player.
     * This is the LOGIN dialog (for existing records with password), not the
     * REGISTER dialog.  Needed when a cracked→premium toggle creates a record
     * that AuthMe's HIGHEST handler sees as non-premium (async timing race)
     * and shows a login dialog.
     *
     * @param playerId   the player's connection UUID (v3 or v4, as assigned by Paper)
     * @param connection the Paper {@code PlayerConfigurationConnection} of this login
     *                   attempt, or null when unavailable — used to resolve AuthMe
     *                   6.0.1's per-connection dialog session id
     */
    public void closePreJoinLoginDialog(UUID playerId, Object connection) {
        if (!versionDetector.isAuthMe6()) {
            return;
        }
        try {
            Object dialogListener = getPaperDialogFlowListener();
            if (dialogListener == null) {
                return;
            }
            if (completePreJoinDialog(dialogListener, "pendingLoginResponses",
                    connection, playerId)) {
                if (plugin.getCore().isDebug()) {
                    plugin.getLog().info("Closed AuthMe preJoin login dialog for {}", playerId);
                }
            }
        } catch (Exception e) {
            plugin.getLog().warn("Failed to close AuthMe preJoin dialog: {}", e);
        }
    }

    /**
     * Resolves AuthMe's {@code PaperDialogFlowListener} singleton, which holds
     * the pending preJoin dialog responses.
     *
     * @return the listener instance, or null when AuthMe is not injected yet
     * @throws Exception when AuthMe's injector cannot be queried
     */
    private Object getPaperDialogFlowListener() throws Exception {
        Object injector = getAuthMeInjector();
        if (injector == null) {
            return null;
        }
        Class<?> dialogListenerClass = Class.forName(PAPER_DIALOG_LISTENER_CLASS);
        Method getSingleton = injector.getClass().getMethod("getSingleton", Class.class);
        return getSingleton.invoke(injector, dialogListenerClass);
    }

    /**
     * Completes the pending preJoin dialog future registered for the given connection.
     *
     * @param dialogListener AuthMe's {@code PaperDialogFlowListener} singleton
     * @param fieldName      {@code pendingRegisterResponses} or {@code pendingLoginResponses}
     * @param connection     the Paper connection object, or null
     * @param playerId       the player's connection UUID
     * @return true when a pending future was found and completed
     * @throws Exception when the response map cannot be read reflectively
     * @see #completePendingDialog(Class, Object, String, Object, UUID)
     */
    private boolean completePreJoinDialog(Object dialogListener, String fieldName,
            Object connection, UUID playerId) throws Exception {
        Object matchedKey = completePendingDialog(Class.forName(PAPER_DIALOG_LISTENER_CLASS),
            dialogListener, fieldName, connection, playerId);
        if (matchedKey == null) {
            return false;
        }
        if (matchedKey instanceof Long && plugin.getCore().isDebug()) {
            plugin.getLog().info("Closed AuthMe {} via session id {}", fieldName, matchedKey);
        }
        return true;
    }

    /**
     * Completes the pending preJoin dialog future registered for the given connection.
     *
     * <p>AuthMe 6.0.1 re-keyed {@code pendingLoginResponses} and {@code pendingRegisterResponses}
     * from the player {@link UUID} to a {@code Long} session id, which lives in the separate,
     * connection-keyed {@code connectionSessions} map. Generics are erased at runtime, so the old
     * {@code Map<UUID, ...>} lookup still compiled and still ran — it always returned null and the
     * dialog stayed open until AuthMe's own timeout, with no exception and no log line.</p>
     *
     * <p>Both key shapes are tried rather than branching on a version number: a version check
     * needs a reliable way to read AuthMe's version and would break again at the next refactor,
     * whereas a lookup miss is harmless — {@code ConcurrentHashMap.get} returns null for a key of
     * an unrelated type. When neither key matches, nothing happens, as before.</p>
     *
     * <p>The register dialog cannot go through AuthMe's own {@code approvePreJoinForceLogin}:
     * {@code handleBlockingRegisterDialog} never registers its future with
     * {@code PreJoinDialogService}, only the login dialog does.</p>
     *
     * @param listenerClass AuthMe's {@code PaperDialogFlowListener} class
     * @param listener      the listener singleton holding the pending response maps
     * @param fieldName     {@code pendingRegisterResponses} or {@code pendingLoginResponses}
     * @param connection    the Paper connection object, or null
     * @param playerId      the player's connection UUID
     * @return the key the future was found under — the session id on 6.0.1, the player
     *         UUID on 6.0.0 — or null when no pending dialog was registered
     * @throws Exception when the response map cannot be read reflectively
     */
    static Object completePendingDialog(Class<?> listenerClass, Object listener, String fieldName,
            Object connection, UUID playerId) throws Exception {
        Field responsesField = listenerClass.getDeclaredField(fieldName);
        responsesField.setAccessible(true);
        Object responsesValue = responsesField.get(listener);
        if (!(responsesValue instanceof java.util.Map)) {
            return null;
        }
        java.util.Map<?, ?> responses = (java.util.Map<?, ?>) responsesValue;

        // AuthMe 6.0.1 — keyed by the session id opened for this connection
        Long sessionId = resolveDialogSessionId(listenerClass, listener, connection);
        if (sessionId != null && completeDialogFuture(responses.get(sessionId))) {
            return sessionId;
        }

        // AuthMe 6.0.0 — keyed by the player UUID assigned to the connection
        return completeDialogFuture(responses.get(playerId)) ? playerId : null;
    }

    /**
     * Resolves the preJoin dialog session id AuthMe opened for the given connection.
     *
     * @param listenerClass AuthMe's {@code PaperDialogFlowListener} class
     * @param listener      the listener singleton holding the session registry
     * @param connection    the Paper connection object, or null
     * @return the session id, or null when this AuthMe build keeps no session
     *         registry (6.0.0 and earlier) or has no open session for this connection
     */
    static Long resolveDialogSessionId(Class<?> listenerClass, Object listener, Object connection) {
        if (connection == null) {
            return null;
        }
        try {
            Field sessionsField = listenerClass.getDeclaredField("connectionSessions");
            sessionsField.setAccessible(true);
            Object sessions = sessionsField.get(listener);
            if (!(sessions instanceof java.util.Map)) {
                return null;
            }
            Object sessionId = ((java.util.Map<?, ?>) sessions).get(connection);
            return sessionId instanceof Long ? (Long) sessionId : null;
        } catch (NoSuchFieldException e) {
            // AuthMe 6.0.0 — the response maps are UUID-keyed, there is no session registry
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Completes a pending dialog future with null, which AuthMe reads as
     * "no kick message" and proceeds without kicking the player.
     *
     * @param future the value read from a response map, or null when absent
     * @return true when a future was present and has been completed
     */
    static boolean completeDialogFuture(Object future) {
        if (!(future instanceof java.util.concurrent.CompletableFuture)) {
            return false;
        }
        ((java.util.concurrent.CompletableFuture<?>) future).complete(null);
        return true;
    }
}
