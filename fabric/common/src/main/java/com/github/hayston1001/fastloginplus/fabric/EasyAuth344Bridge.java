/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.github.hayston1001.fastloginplus.fabric.protocol.IdentityClaim;
import com.github.hayston1001.fastloginplus.fabric.protocol.IdentityClaim.Decision;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** EasyAuth account and login bridge for the supported Minecraft and mod pairs. */
final class EasyAuth344Bridge {

    private static final Logger LOGGER = LoggerFactory.getLogger("fastloginplus_fabric");
    private static final String EASY_AUTH = "xyz.nikitacartes.easyauth.EasyAuth";
    private static final String PLAYER_AUTH = "xyz.nikitacartes.easyauth.interfaces.PlayerAuth";
    private static final String ENTRY = "xyz.nikitacartes.easyauth.storage.PlayerEntryV1";
    private static final String IP_LIMIT = "xyz.nikitacartes.easyauth.utils.IpLimitManager";
    private static final String PLAYERS_CACHE = "xyz.nikitacartes.easyauth.utils.PlayersCache";
    private static final String[] RENAME_FIELDS = {
        "password", "uuid", "lastIp", "lastAuthenticatedDate", "loginTries", "lastKickedDate",
        "onlineAccount", "registrationDate", "dataVersion", "forcedUuid"
    };

    private final Class<?> easyAuth;
    private final Class<?> playerAuth;
    private final Class<?> entryType;
    private final Class<?> ipLimit;
    private final Class<?> playersCache;
    private final Map<ReleaseConfirmation, Long> pendingCrackedReleases = new ConcurrentHashMap<>();
    private boolean storageChecked;
    private volatile Object guardedStorage;
    private volatile Object storageDelegate;

    private record ReleaseConfirmation(String actor, String target) {
    }

    EasyAuth344Bridge() {
        var mod = FabricLoader.getInstance().getModContainer("easyauth")
                .orElseThrow(() -> new IllegalStateException("EasyAuth is required"));
        String minecraft = FabricLoader.getInstance().getModContainer("minecraft").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        String version = mod.getMetadata().getVersion().getFriendlyString();
        if (!EasyAuthVersionPolicy.supports(minecraft, version)) {
            throw new IllegalStateException("Unsupported EasyAuth version: " + version);
        }
        try {
            easyAuth = Class.forName(EASY_AUTH);
            playerAuth = Class.forName(PLAYER_AUTH);
            entryType = Class.forName(ENTRY);
            ipLimit = Class.forName(IP_LIMIT);
            playersCache = Class.forName(PLAYERS_CACHE);
            // Resolve every internal member before accepting a connection.
            playerAuth.getMethod("easyAuth$isAuthenticated");
            playerAuth.getMethod("easyAuth$setAuthenticated", boolean.class);
            playerAuth.getMethod("easyAuth$restoreTrueLocation");
            playerAuth.getMethod("easyAuth$getPlayerEntryV1");
            playerAuth.getMethod("easyAuth$getIpAddress");
            ipLimit.getMethod("invalidateCache", String.class);
            playersCache.getMethod("get", String.class);
            Class<?> dbType = Class.forName("xyz.nikitacartes.easyauth.storage.database.DbApi");
            dbType.getMethod("getUserData", String.class);
            if ("3.5.3".equals(version)) {
                dbType.getMethod("updateUserData", entryType);
                dbType.getMethod("deleteUserData", String.class);
                dbType.getMethod("getAllData");
                dbType.getMethod("isClosed");
                playersCache.getMethod("put", String.class, entryType);
                entryType.getConstructor(String.class, String.class, String.class, String.class);
                for (String name : RENAME_FIELDS) {
                    entryType.getField(name);
                }
            }
            entryType.getField("password");
            entryType.getField("uuid");
            entryType.getField("onlineAccount");
            entryType.getField("lastKickedDate");
            entryType.getField("lastAuthenticatedDate");
            entryType.getField("loginTries");
            entryType.getField("lastIp");
            entryType.getField("username");
        } catch (ReflectiveOperationException missingMember) {
            throw new IllegalStateException("EasyAuth " + version + " API member is unavailable: "
                    + missingMember.getMessage(), missingMember);
        }
        warnReleaseJar(mod, LOGGER, minecraft);
    }

    static void warnReleaseJar(ModContainer mod, Logger logger, String minecraft) {
        String actual = null;
        try {
            ModOrigin origin = mod.getOrigin();
            if (origin.getKind() == ModOrigin.Kind.PATH && origin.getPaths().size() == 1) {
                Path jar = origin.getPaths().get(0);
                if (Files.isRegularFile(jar) && jar.getFileName().toString().endsWith(".jar")) {
                    actual = fingerprint(jar);
                }
            }
        } catch (IOException | NoSuchAlgorithmException | RuntimeException unavailable) {
            // A missing or unreadable fingerprint is advisory, including development origins.
        }
        EasyAuthVersionPolicy.fingerprintWarning(EasyAuthVersionPolicy.fingerprint(minecraft), actual)
                .ifPresent(logger::warn);
    }

    private static String fingerprint(Path jar) throws IOException, NoSuchAlgorithmException {
        try (InputStream stream = Files.newInputStream(jar)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16 * 1024];
            for (int read; (read = stream.read(buffer)) != -1;) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    // Invoked by the configuration task on the server thread.
    void beforeConfigure(MinecraftServer server, IdentityClaim claim) {
        try {
            verifyPolicy();
            Object entry = invoke(playersCache, null, "get", String.class, claim.getPlayerName());
            if (entry == null || !entryType.isInstance(entry)) {
                throw new IllegalStateException("EasyAuth account was not loaded before configuration");
            }
            if (claim.getDecision() == Decision.PREMIUM_VERIFIED) {
                synchronized (EasyAuthAccountUpdate.class) {
                    followRename(entry, claim.getPlayerName(), claim.getVerifiedMojangUuid());
                }
            }
            AccountState.Snapshot state = accountStatus(claim.getPlayerName());
            if (claim.getDecision() == Decision.PREMIUM_VERIFIED) {
                if (!claim.getFacts().policyDeclared()) {
                    return;
                }
                PremiumGate.Action action = PremiumGate.decideVerified(claim.getConsent(), state,
                        claim.getVerifiedMojangUuid(), claim.isAutoLogin(), claim.getFacts().autoRegisterUnknown());
                if (action == PremiumGate.Action.REJECT) {
                    throw FabricMessages.failure("ownership-conflict");
                }
                if (action == PremiumGate.Action.PASSWORD_LOCK) {
                    return;
                }
                if (action == PremiumGate.Action.CLAIM_AND_LOGIN) {
                    checkBindingEntry(entry, claim.getPlayerName());
                } else {
                    checkPremiumEntry(entry, claim.getPlayerName(), claim.getVerifiedMojangUuid());
                }
            } else {
                if (PremiumGate.decideUnverified(claim.getConsent(), state) == PremiumGate.Action.REJECT) {
                    throw FabricMessages.failure("ownership-conflict");
                }
                checkOfflineEntry(entry, claim.getPlayerName(), claim.getForwardedUuid());
            }
        } catch (RuntimeException error) {
            throw authUnavailable("EasyAuth account check failed before configuration", error);
        }
    }

    record BedrockOwner(BedrockAccount account, Object cached) {
    }

    BedrockOwner beforeBedrock(MinecraftServer server, String name, UUID uuid) {
        try {
            verifyPolicy();
            Object db = field(easyAuth, null, "DB");
            BedrockAccount stored = BedrockAccount.read(entryType, readAccount(db, name));
            Object cached = invoke(playersCache, null, "get", String.class, name);
            return stored != null && stored.owns(name, uuid)
                    && stored.equals(BedrockAccount.read(entryType, cached))
                    ? new BedrockOwner(stored, cached) : null;
        } catch (RuntimeException failure) {
            throw authUnavailable("EasyAuth Bedrock account check failed", failure);
        }
    }

    void onBedrockJoin(ServerPlayer player, BedrockOwner owner) {
        try {
            applyBedrockLogin(player, owner);
        } catch (FabricMessages.PlayerFailure denied) {
            throw denied;
        } catch (AuthUnavailableException unavailable) {
            throw unavailable;
        } catch (IllegalStateException unavailable) {
            // EasyAuth's reflective helpers and storage layer report through IllegalStateException.
            throw new AuthUnavailableException("EasyAuth Bedrock login failed", unavailable);
        }
    }

    private void applyBedrockLogin(ServerPlayer player, BedrockOwner owner) {
        verifyPolicy();
        String name = player.getGameProfile().name();
        UUID uuid = player.getGameProfile().id();
        if (!playerAuth.isInstance(player) || !player.getUUID().equals(uuid)
                || player.connection.player != player
                || !player.connection.isAcceptingMessages()
                || Boolean.TRUE.equals(invoke(player, "easyAuth$isAuthenticated"))) {
            throw FabricMessages.failure("bedrock-unsupported");
        }
        Object entry = invoke(player, "easyAuth$getPlayerEntryV1");
        Object db = field(easyAuth, null, "DB");
        BedrockAccount stored = BedrockAccount.read(entryType, readAccount(db, name));
        if (!owner.account().owns(name, uuid) || entry != owner.cached()
                || entry != invoke(playersCache, null, "get", String.class, name)
                || !owner.account().equals(stored)
                || !owner.account().equals(BedrockAccount.read(entryType, entry))) {
            throw FabricMessages.failure("bedrock-unsupported");
        }
        Object config = field(easyAuth, null, "config");
        String oldIp = (String) field(entryType, entry, "lastIp");
        String ip = (String) invoke(player, "easyAuth$getIpAddress");
        var context = new EasyAuthLoginFlow.LoginContext(ZonedDateTime.now(),
                (ZonedDateTime) field(entryType, entry, "lastKickedDate"),
                number(config, "resetLoginAttemptsTimeout"), ip, oldIp);
        EasyAuthLoginFlow.authenticateBedrock(entryType, entry, context,
                candidate -> Boolean.TRUE.equals(invoke(db, "updateUserData", entryType, candidate)), () -> {
                    if (!player.connection.isAcceptingMessages() || player.connection.player != player
                            || !uuid.equals(player.getUUID())
                            || !name.equals(player.getGameProfile().name())
                            || !uuid.equals(player.getGameProfile().id())
                            || entry != invoke(player, "easyAuth$getPlayerEntryV1")
                            || entry != invoke(playersCache, null, "get", String.class, name)
                            || !owner.account().equals(BedrockAccount.read(entryType, entry))) {
                        throw new IllegalStateException("Bedrock connection or account changed before authentication");
                    }
                    invoke(ipLimit, null, "invalidateCache", String.class, oldIp);
                    if (!oldIp.equals(ip)) {
                        invoke(ipLimit, null, "invalidateCache", String.class, ip);
                    }
                    invoke(player, "easyAuth$restoreTrueLocation");
                    invoke(player, "easyAuth$setAuthenticated", boolean.class, true);
                    if (!Boolean.TRUE.equals(invoke(player, "easyAuth$isAuthenticated"))) {
                        throw new IllegalStateException("EasyAuth did not accept Bedrock authentication");
                    }
                    FabricMessages.send(player::sendSystemMessage, FabricMessages.forPlayer(player, "authenticated"));
                });
    }

    private static RuntimeException authUnavailable(String message, Throwable failure) {
        boolean wrappedByEasyAuth = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof FabricMessages.PlayerFailure || cause instanceof AuthUnavailableException) {
                return (RuntimeException) cause;
            }
            wrappedByEasyAuth |= cause instanceof IllegalStateException;
        }
        if (failure instanceof RuntimeException unexpected && !wrappedByEasyAuth) {
            // Programming/runtime failures outside EasyAuth's storage and API wrappers stay unexpected.
            return unexpected;
        }
        return new AuthUnavailableException(message, failure);
    }

    private RenameFollow.Row renameRow(Object entry) {
        return new RenameFollow.Row((String) field(entryType, entry, "username"),
                (String) field(entryType, entry, "password"),
                Objects.toString(field(entryType, entry, "onlineAccount")),
                (UUID) field(entryType, entry, "uuid"));
    }

    private void followRename(Object entry, String name, UUID verifiedUuid) {
        RenameFollow.Row current = renameRow(entry);
        if (!name.equals(current.name())) {
            throw FabricMessages.failure("ownership-conflict");
        }
        if (!RenameFollow.needsLookup(current, verifiedUuid)) {
            return;
        }
        Object db = field(easyAuth, null, "DB");
        Map<?, ?> rows = renameCandidates(db, verifiedUuid);
        RenameFollow.Result result = RenameFollow.decide(name, current,
                rows.values().stream().map(this::renameRow).toList(), verifiedUuid);
        if (result.action() == RenameFollow.Action.CONFLICT) {
            LOGGER.warn("Conflicting EasyAuth rename sources for {} ({}): {}", name, verifiedUuid, result.names());
            throw FabricMessages.failure("rename-conflict");
        }
        if (result.action() == RenameFollow.Action.MIGRATE) {
            String oldName = result.names().getFirst();
            migrateRename(db, entry, rows.get(oldName), name, oldName);
        }
    }

    private Map<?, ?> renameCandidates(Object db, UUID verifiedUuid) {
        db = storageImplementation(db);
        if (!db.getClass().getName().equals("xyz.nikitacartes.easyauth.storage.database.SQLite")) {
            return (Map<?, ?>) invoke(db, "getAllData");
        }
        SQLiteStorage storage = sqliteStorage(db);
        Map<String, Object> matches = new HashMap<>();
        for (SQLiteAccountReader.Row row : SQLiteAccountReader.findByUuid(
                storage.connection(), storage.table(), verifiedUuid)) {
            matches.put(row.username(), sqliteEntry(row));
        }
        return matches;
    }

    private void migrateRename(Object db, Object entry, Object previous, String name, String oldName) {
        Field[] fields = new Field[RENAME_FIELDS.length];
        Object[] original = new Object[fields.length];
        Object[] replacement = new Object[fields.length];
        boolean copying = false;
        Method put;
        try {
            // Resolve before touching the live cache or saving the new row; older 3.4.x APIs may lack put.
            put = playersCache.getMethod("put", String.class, entryType);
            for (int i = 0; i < fields.length; i++) {
                fields[i] = entryType.getField(RENAME_FIELDS[i]);
                original[i] = fields[i].get(entry);
                replacement[i] = fields[i].get(previous);
            }
            copying = true;
            for (int i = 0; i < fields.length; i++) {
                fields[i].set(entry, replacement[i]);
            }
            if (!Boolean.TRUE.equals(invoke(db, "updateUserData", entryType, entry))) {
                throw new IllegalStateException("EasyAuth did not save the renamed account");
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            if (copying) {
                for (int i = 0; i < fields.length; i++) {
                    try {
                        fields[i].set(entry, original[i]);
                    } catch (IllegalAccessException | RuntimeException restoreFailure) {
                        failure.addSuppressed(restoreFailure);
                    }
                }
            }
            LOGGER.error("Could not migrate EasyAuth account {} to {}", oldName, name, failure);
            throw FabricMessages.failure("rename-failed", failure);
        }
        try {
            put.invoke(null, name, entry);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            // The new row is durable. Keep the old row too and refuse this login so a retry can re-read it.
            LOGGER.error("EasyAuth account {} was saved, but its renamed cache entry is unavailable", name, failure);
            throw FabricMessages.failure("rename-failed", failure);
        }
        try {
            if (!Boolean.TRUE.equals(invoke(db, "deleteUserData", String.class, oldName))) {
                LOGGER.warn("Renamed EasyAuth account to {}, but old row {} was not deleted", name, oldName);
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("Renamed EasyAuth account to {}, but old row {} could not be deleted", name, oldName, failure);
        }
    }

    // Install before accepting logins. A replaced DB must not silently bypass the shared monitor.
    void guardStorage() {
        try {
            Field field = easyAuth.getField("DB");
            Object current = field.get(null);
            if (current == null) {
                throw new IllegalStateException("EasyAuth database is unavailable");
            }
            if (current != guardedStorage) {
                Object guarded = EasyAuthAccountUpdate.serializedStorage(field.getType(), current);
                storageDelegate = current;
                guardedStorage = guarded;
                field.set(null, guarded);
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot serialize EasyAuth storage access", failure);
        }
    }

    private Object storageImplementation(Object db) {
        return db == guardedStorage ? storageDelegate : db;
    }

    void warnUnverifiedStorage() {
        warnUnverifiedStorage(LOGGER);
    }

    synchronized void warnUnverifiedStorage(Logger logger) {
        if (storageChecked) {
            return;
        }
        Object db = storageImplementation(field(easyAuth, null, "DB"));
        String className = db == null ? null : db.getClass().getName();
        storageChecked = true;
        if (!isVerifiedStorage(className)) {
            logger.warn("EasyAuth storage {} is an unverified combination. EasyAuth getUserData returns null "
                    + "on SQL exceptions; read failures may be treated as no account (fail-open). "
                    + "The supported combination is local SQLite on both sides.", className);
        }
    }

    static boolean isVerifiedStorage(String className) {
        return "xyz.nikitacartes.easyauth.storage.database.SQLite".equals(className);
    }

    void verifyPolicy() {
        Object config = field(easyAuth, null, "config");
        Object extended = field(easyAuth, null, "extendedConfig");
        Object db = field(easyAuth, null, "DB");
        if (config == null || extended == null || db == null) {
            throw new IllegalStateException("EasyAuth config or database is unavailable");
        }
        if (db != guardedStorage) {
            throw new IllegalStateException("EasyAuth database is not guarded. Restart the server.");
        }
        if (bool(config, "premiumAutoLogin")) {
            throw new IllegalStateException("EasyAuth premium-auto-login must be false");
        }
        if (bool(config, "offlineByDefault")) {
            throw new IllegalStateException("EasyAuth offline-by-default must be false for first premium login");
        }
        if (bool(config, "floodgateAutoLogin")) {
            throw new IllegalStateException("EasyAuth floodgate-auto-login must be false");
        }
        if (bool(config, "enableGlobalPassword") && !bool(config, "singleUseGlobalPassword")) {
            throw new IllegalStateException("EasyAuth reusable global password cannot prove account ownership");
        }
        if (number(config, "sessionTimeout") != -1) {
            throw new IllegalStateException("EasyAuth session-timeout must be -1");
        }
        if (bool(extended, "skipAllAuthChecks") || bool(extended, "allowAllPackets")) {
            throw new IllegalStateException("EasyAuth authentication bypasses must be false");
        }
        if (Boolean.TRUE.equals(invoke(db, "isClosed"))) {
            throw new IllegalStateException("EasyAuth database is closed");
        }
    }

    AccountState.Snapshot accountStatus(String name) {
        verifyPolicy();
        Object db = field(easyAuth, null, "DB");
        Object entry = readAccount(db, name);
        return accountStatus(name, entry);
    }

    private AccountState.Snapshot accountStatus(String name, Object entry) {
        if (entry == null) {
            return new AccountState.Snapshot(AccountState.OPEN, null);
        }
        if (!entryType.isInstance(entry) || !name.equals(field(entryType, entry, "username"))) {
            return new AccountState.Snapshot(AccountState.CONFLICT, null);
        }
        String password = (String) field(entryType, entry, "password");
        if (password == null) {
            return new AccountState.Snapshot(AccountState.CONFLICT, null);
        }
        String kind = Objects.toString(field(entryType, entry, "onlineAccount"));
        UUID uuid = (UUID) field(entryType, entry, "uuid");
        if ("TRUE".equals(kind) && uuid != null) {
            return new AccountState.Snapshot(AccountState.BOUND, uuid);
        }
        if (!password.isEmpty() && offlineUuid(name).equals(uuid)
                && ("FALSE".equals(kind) || "UNKNOWN".equals(kind))) {
            return new AccountState.Snapshot(AccountState.PASSWORD, null);
        }
        if (password.isEmpty() && "UNKNOWN".equals(kind)) {
            return new AccountState.Snapshot(AccountState.OPEN, null);
        }
        return new AccountState.Snapshot(AccountState.CONFLICT, null);
    }

    void onJoin(ServerPlayer player, IdentityClaim claim) {
        try {
            applyJoin(player, claim);
        } catch (FabricMessages.PlayerFailure denied) {
            throw denied;
        } catch (AuthUnavailableException unavailable) {
            throw unavailable;
        } catch (IllegalStateException unavailable) {
            // EasyAuth's reflective helpers and storage layer report through IllegalStateException.
            throw new AuthUnavailableException("EasyAuth login failed", unavailable);
        }
    }

    private void applyJoin(ServerPlayer player, IdentityClaim claim) {
        verifyPolicy();
        if (!playerAuth.isInstance(player)) {
            throw new IllegalStateException("EasyAuth did not attach PlayerAuth to the player");
        }
        Object entry = invoke(player, "easyAuth$getPlayerEntryV1");
        if (entry == null || !entryType.isInstance(entry)
                || Boolean.TRUE.equals(invoke(player, "easyAuth$isAuthenticated"))) {
            throw new IllegalStateException("EasyAuth account is missing or was authenticated before FLP");
        }
        AccountState.Snapshot state = accountStatus(claim.getPlayerName());
        if (claim.getDecision() == Decision.OFFLINE) {
            if (PremiumGate.decideUnverified(claim.getConsent(), state) == PremiumGate.Action.REJECT) {
                throw FabricMessages.failure("ownership-conflict");
            }
            checkOfflineEntry(entry, claim.getPlayerName(), claim.getForwardedUuid());
            if (FabricConfig.isDebug()) {
                LOGGER.info("EasyAuth password lock remains active for {}", player.getGameProfile().name());
            }
            return;
        }
        if (claim.getDecision() != Decision.PREMIUM_VERIFIED) {
            throw new IllegalStateException("Unresolved identity claim");
        }
        if (!claim.getFacts().policyDeclared()) {
            // an older proxy declared nothing: keep the password lock
            if (FabricConfig.isDebug()) {
                LOGGER.info("Premium login not applied; the proxy declared no policy for {}",
                        player.getGameProfile().name());
            }
            FabricMessages.send(player::sendSystemMessage,
                    FabricMessages.forPlayer(player, passwordLockMessage(claim, state)));
            return;
        }
        PremiumGate.Action action = PremiumGate.decideVerified(claim.getConsent(), state,
                claim.getVerifiedMojangUuid(), claim.isAutoLogin(), claim.getFacts().autoRegisterUnknown());
        if (action == PremiumGate.Action.PASSWORD_LOCK) {
            // Missing consent or disabled policy keeps the password/registration flow.
            if (FabricConfig.isDebug()) {
                LOGGER.info("Premium login not applied; the password lock stays for {}",
                        player.getGameProfile().name());
            }
            FabricMessages.send(player::sendSystemMessage,
                    FabricMessages.forPlayer(player, passwordLockMessage(claim, state)));
            return;
        }
        if (action == PremiumGate.Action.REJECT) {
            throw FabricMessages.failure("ownership-conflict");
        }
        if (action == PremiumGate.Action.CLAIM_AND_LOGIN) {
            checkBindingEntry(entry, claim.getPlayerName());
            try {
                authenticatePremium(player, entry, claim.getVerifiedMojangUuid(), true);
            } catch (RuntimeException failure) {
                AccountState.Snapshot saved = accountStatus(claim.getPlayerName());
                if (saved.state() == AccountState.BOUND
                        && claim.getVerifiedMojangUuid().equals(saved.uuid())) {
                    LOGGER.error("Premium status was saved for {}, but EasyAuth could not finish this login",
                            claim.getPlayerName(), failure);
                    player.connection.disconnect(FabricMessages.forPlayer(player, "binding-saved-reconnect"));
                    return;
                }
                throw failure;
            }
            if (FabricConfig.isDebug()) {
                LOGGER.info("Enabled premium login for EasyAuth account {} with verified Mojang UUID {}",
                        claim.getPlayerName(), claim.getVerifiedMojangUuid());
            }
            return;
        }
        authenticatePremium(player, entry, claim.getVerifiedMojangUuid());
    }

    static String passwordLockMessage(IdentityClaim claim, AccountState.Snapshot state) {
        if (!claim.isAutoLogin()) {
            return "premium-policy-disabled";
        }
        if (state.state() == AccountState.OPEN) {
            return "registration-required";
        }
        return "binding-consent-required";
    }

    /**
     * Requests proxy consent for an authenticated password holder. Only a later
     * verified connection with recorded consent enables premium login, retaining
     * the password as a dormant credential.
     *
     * @param player the authenticated password account holder
     * @param claim  the identity facts of the current connection
     */
    void beginBinding(ServerPlayer player, IdentityClaim claim) {
        verifyPolicy();
        String name = player.getGameProfile().name();
        boolean authenticated = Boolean.TRUE.equals(invoke(player, "easyAuth$isAuthenticated"));
        if (!authenticated) {
            throw FabricMessages.failure("binding-login-required");
        }
        Object entry = invoke(player, "easyAuth$getPlayerEntryV1");
        AccountState.Snapshot state = accountStatus(name);
        BindingRequest.requireBindable(claim.getDecision(), authenticated, state.state());
        checkBindingEntry(entry, name);
        FabricConfig.StartupSettings config = FabricConfig.startup();
        FabricConfig.warnIfUntrusted(config);
        if (!player.connection.isAcceptingMessages()) {
            throw new IllegalStateException("Premium message carrier disconnected");
        }
        BindingConsentWriter.send(player, name, config.allowedProxyIds());
        FabricMessages.send(player::sendSystemMessage, FabricMessages.forPlayer(player, "premium-requested"));
    }

    /**
     * Authorizes another name without password-holder proof. Called on the server
     * thread. Conversion still requires a later verified connection and recorded
     * proxy consent, and never erases the password.
     *
     * @param carrier    the player connection relaying consent
     * @param targetName exact name whose premium login is authorized
     * @param actor      command source name for the audit log
     * @param recipient  issuing player or null for console
     * @param feedback   command-source feedback, invoked on the server thread
     */
    void adminPremium(ServerPlayer carrier, String targetName,
                      String actor, ServerPlayer recipient, Consumer<Component> feedback) {
        try {
            AccountState.Snapshot state = accountStatus(targetName);
            if (state.state() == AccountState.BOUND) {
                FabricMessages.send(feedback,
                        FabricMessages.forPlayer(recipient, "admin-premium-already", "{player}", targetName));
                return;
            }
            if (state.state() == AccountState.CONFLICT) {
                FabricMessages.send(feedback, FabricMessages.forPlayer(recipient, "ownership-conflict"));
                return;
            }
            FabricConfig.StartupSettings config = FabricConfig.startup();
            FabricConfig.warnIfUntrusted(config);
            String proxyIds = config.allowedProxyIds();
            sendAdminConsent(carrier, targetName, proxyIds);
            LOGGER.info("Admin premium authorization: actor={} target={} state={}", actor, targetName, state.state());
        } catch (RuntimeException failure) {
            adminPremiumFailure(actor, targetName, recipient, feedback, failure);
        }
    }

    private static void sendAdminConsent(ServerPlayer carrier, String name, String proxyIds) {
        if (!carrier.connection.isAcceptingMessages()) {
            throw new IllegalStateException("Admin premium message carrier disconnected");
        }
        BindingConsentWriter.sendForOther(carrier, name, proxyIds);
    }

    private static void adminPremiumFailure(String actor, String name, ServerPlayer recipient,
                                            Consumer<Component> feedback,
                                            RuntimeException failure) {
        LOGGER.error("Admin premium authorization failed: actor={} target={}", actor, name, failure);
        FabricMessages.send(feedback, FabricMessages.forPlayer(recipient, "auth-unavailable"));
    }

    void cracked(ServerPlayer player) {
        String name = player.getGameProfile().name();
        requestCracked(player, name, name, true, player, player::sendSystemMessage);
    }

    void adminCracked(ServerPlayer carrier, String targetName, String actor,
                      ServerPlayer recipient, Consumer<Component> feedback) {
        requestCracked(carrier, targetName, actor, false, recipient, feedback);
    }

    private void requestCracked(ServerPlayer carrier, String name, String actor,
                                boolean sourceInvoker, ServerPlayer recipient, Consumer<Component> feedback) {
        AccountState state = null;
        boolean release = false;
        boolean unbound = false;
        boolean sent = false;
        try {
            verifyPolicy();
            if (sourceInvoker && !Boolean.TRUE.equals(invoke(carrier, "easyAuth$isAuthenticated"))) {
                FabricMessages.send(feedback, FabricMessages.forPlayer(recipient, "cracked-login-required"));
                return;
            }
            Object db = field(easyAuth, null, "DB");
            Object entry = readAccount(db, name);
            AccountState.Snapshot snapshot = accountStatus(name, entry);
            state = snapshot.state();
            if (state == AccountState.CONFLICT) {
                FabricMessages.send(feedback, FabricMessages.forPlayer(recipient, "ownership-conflict"));
                return;
            }
            Runnable unbind = null;
            if (state == AccountState.BOUND) {
                release = ((String) field(entryType, entry, "password")).isEmpty();
                Object cached = invoke(playersCache, null, "get", String.class, name);
                if (cached != null) {
                    checkPremiumEntry(cached, name, snapshot.uuid());
                    if (!Objects.equals(field(entryType, entry, "password"), field(entryType, cached, "password"))) {
                        throw FabricMessages.failure("ownership-conflict");
                    }
                }
                EasyAuthAccountUpdate.StorageUpdate update = candidate ->
                        Boolean.TRUE.equals(invoke(db, "updateUserData", entryType, candidate));
                unbind = release ? EasyAuthAccountUpdate.prepareOpen(entryType, entry, cached, update)
                        : EasyAuthAccountUpdate.prepareUnbind(entryType, entry, cached, offlineUuid(name), update);
                if (release && !confirmCrackedRelease(actor, name)) {
                    FabricMessages.send(feedback,
                            FabricMessages.forPlayer(recipient, "cracked-release-confirm", "{player}", name));
                    return;
                }
            }
            String proxyIds = commandProxyIds(carrier);
            BindingConsentWriter.sendToggle(carrier, name, false, sourceInvoker, proxyIds);
            sent = true;
            if (unbind != null) {
                unbind.run();
                unbound = true;
            }
            if (sourceInvoker) {
                String message = release ? "cracked-release-requested" : "cracked-requested";
                FabricMessages.send(feedback, FabricMessages.forPlayer(recipient, message, "{player}", name));
            }
        } catch (RuntimeException failure) {
            LOGGER.error("Cracked request failed: actor={} target={} proxyRequestSent={}", actor, name, sent, failure);
            FabricMessages.send(feedback, FabricMessages.reason(recipient, failure, "auth-unavailable"));
        } finally {
            LOGGER.info("Cracked request: actor={} target={} state={} release={} localUnbound={} proxyRequestSent={}",
                    actor, name, state, release, unbound, sent);
        }
    }

    private boolean confirmCrackedRelease(String actor, String name) {
        long now = System.nanoTime();
        long timeout = TimeUnit.SECONDS.toNanos(30);
        pendingCrackedReleases.entrySet().removeIf(pending -> now - pending.getValue() >= timeout);
        return pendingCrackedReleases.compute(new ReleaseConfirmation(actor, name), (key, pending) ->
                pending != null && now - pending < timeout ? null : now) == null;
    }

    void adminDelete(ServerPlayer carrier, String targetName, String actor,
                     ServerPlayer recipient, Consumer<Component> feedback) {
        AccountState state = null;
        boolean sent = false;
        try {
            state = accountStatus(targetName).state();
            if (state == AccountState.BOUND) {
                FabricMessages.send(feedback,
                        FabricMessages.forPlayer(recipient, "delete-premium-denied", "{player}", targetName));
                return;
            }
            // Always relayed: the proxy reports the final result to the
            // relaying carrier and its console; the backend feedback above is
            // only the request hand-off.
            DeleteConsentWriter.send(carrier, targetName, false, commandProxyIds(carrier));
            sent = true;
        } catch (RuntimeException failure) {
            LOGGER.error("Profile deletion request failed: actor={} target={}", actor, targetName, failure);
            FabricMessages.send(feedback, FabricMessages.reason(recipient, failure, "auth-unavailable"));
        } finally {
            LOGGER.info("Profile deletion request: actor={} target={} state={} proxyRequestSent={}",
                    actor, targetName, state, sent);
        }
    }

    private static String commandProxyIds(ServerPlayer carrier) {
        FabricConfig.StartupSettings config = FabricConfig.startup();
        FabricConfig.warnIfUntrusted(config);
        if (!carrier.connection.isAcceptingMessages()) {
            throw new IllegalStateException("Command message carrier disconnected");
        }
        return config.allowedProxyIds();
    }

    private void checkBindingEntry(Object entry, String name) {
        if (entry == null || !entryType.isInstance(entry)
                || !name.equals(field(entryType, entry, "username"))
                || !offlineUuid(name).equals(field(entryType, entry, "uuid"))
                || !(field(entryType, entry, "password") instanceof String password) || password.isEmpty()
                || (!"FALSE".equals(Objects.toString(field(entryType, entry, "onlineAccount")))
                && !"UNKNOWN".equals(Objects.toString(field(entryType, entry, "onlineAccount"))))) {
            throw FabricMessages.failure("binding-password-required");
        }
    }

    private void authenticatePremium(ServerPlayer player, Object entry, UUID verifiedUuid) {
        authenticatePremium(player, entry, verifiedUuid, false);
    }

    private void authenticatePremium(ServerPlayer player, Object entry, UUID verifiedUuid, boolean binding) {
        if (binding) {
            checkBindingEntry(entry, player.getGameProfile().name());
        } else {
            checkPremiumEntry(entry, player.getGameProfile().name(), verifiedUuid);
        }
        Object config = field(easyAuth, null, "config");
        ZonedDateTime lastKick = (ZonedDateTime) field(entryType, entry, "lastKickedDate");
        String ip = (String) invoke(player, "easyAuth$getIpAddress");
        String oldIp = (String) field(entryType, entry, "lastIp");

        Object db = field(easyAuth, null, "DB");
        var context = new EasyAuthLoginFlow.LoginContext(ZonedDateTime.now(), lastKick,
                number(config, "resetLoginAttemptsTimeout"), ip, oldIp);
        EasyAuthLoginFlow.authenticate(entryType, entry, verifiedUuid, context,
                candidate -> {
                    boolean saved;
                    try {
                        saved = Boolean.TRUE.equals(invoke(db, "updateUserData", entryType, candidate));
                    } catch (RuntimeException failure) {
                        if (binding) {
                            throw FabricMessages.failure("binding-save-failed", failure);
                        }
                        throw failure;
                    }
                    if (!saved && binding) {
                        throw FabricMessages.failure("binding-save-failed");
                    }
                    return saved;
                }, () -> {
                    invoke(ipLimit, null, "invalidateCache", String.class, oldIp);
                    if (!oldIp.equals(ip)) {
                        invoke(ipLimit, null, "invalidateCache", String.class, ip);
                    }
                    invoke(player, "easyAuth$restoreTrueLocation");
                    invoke(player, "easyAuth$setAuthenticated", boolean.class, true);
                    if (!Boolean.TRUE.equals(invoke(player, "easyAuth$isAuthenticated"))) {
                        throw new IllegalStateException("EasyAuth did not accept the premium authentication state");
                    }
                    FabricMessages.send(player::sendSystemMessage, FabricMessages.forPlayer(player, "authenticated"));
                    if (FabricConfig.isDebug()) {
                        LOGGER.info("Completed EasyAuth premium login for {}", player.getGameProfile().name());
                    }
                });
    }

    private void checkPremiumEntry(Object entry, String name, UUID verifiedUuid) {
        String accountName = (String) field(entryType, entry, "username");
        String password = (String) field(entryType, entry, "password");
        UUID accountUuid = (UUID) field(entryType, entry, "uuid");
        String accountKind = Objects.toString(field(entryType, entry, "onlineAccount"));
        boolean unclaimed = "UNKNOWN".equals(accountKind)
                && (accountUuid == null || accountUuid.equals(offlineUuid(name))
                || accountUuid.equals(verifiedUuid));
        boolean bound = "TRUE".equals(accountKind) && verifiedUuid.equals(accountUuid);
        if (!name.equals(accountName) || password == null || (!bound && (!unclaimed || !password.isEmpty()))) {
            throw FabricMessages.failure("ownership-conflict");
        }
    }

    private static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private Object readAccount(Object db, String name) {
        db = storageImplementation(db);
        if (!db.getClass().getName().equals("xyz.nikitacartes.easyauth.storage.database.SQLite")) {
            synchronized (EasyAuthAccountUpdate.class) {
                return invoke(db, "getUserData", String.class, name);
            }
        }
        SQLiteStorage storage = sqliteStorage(db);
        Object extended = field(easyAuth, null, "extendedConfig");
        boolean caseInsensitive = bool(extended, "allowCaseInsensitiveUsername");
        SQLiteAccountReader.Row row;
        synchronized (EasyAuthAccountUpdate.class) {
            row = SQLiteAccountReader.read(storage.connection(), storage.table(), name, caseInsensitive);
        }
        return row == null ? null : sqliteEntry(row);
    }

    private static SQLiteStorage sqliteStorage(Object db) {
        try {
            Field connectionField = db.getClass().getDeclaredField("connection");
            connectionField.setAccessible(true);
            Field configField = db.getClass().getDeclaredField("config");
            configField.setAccessible(true);
            Object storageConfig = configField.get(db);
            Object sqliteConfig = field(storageConfig.getClass(), storageConfig, "sqlite");
            String table = (String) field(sqliteConfig.getClass(), sqliteConfig, "sqliteTable");
            return new SQLiteStorage((Connection) connectionField.get(db), table);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("EasyAuth SQLite storage is unavailable", error);
        }
    }

    private Object sqliteEntry(SQLiteAccountReader.Row row) {
        try {
            Constructor<?> constructor = entryType.getConstructor(
                    String.class, String.class, String.class, String.class);
            return constructor.newInstance(row.username(), row.usernameLowerCase(), row.uuid(), row.data());
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("EasyAuth SQLite account read is unavailable", error);
        }
    }

    private record SQLiteStorage(Connection connection, String table) {
    }

    private void checkOfflineEntry(Object entry, String name, UUID forwardedUuid) {
        String accountName = (String) field(entryType, entry, "username");
        UUID accountUuid = (UUID) field(entryType, entry, "uuid");
        String accountKind = Objects.toString(field(entryType, entry, "onlineAccount"));
        if (!name.equals(accountName) || "TRUE".equals(accountKind)
                || (!"UNKNOWN".equals(accountKind) && !"FALSE".equals(accountKind))
                || (accountUuid != null && !accountUuid.equals(forwardedUuid))) {
            throw FabricMessages.failure("ownership-conflict");
        }
    }

    private static boolean bool(Object owner, String name) {
        return Boolean.TRUE.equals(field(owner.getClass(), owner, name));
    }

    private static long number(Object owner, String name) {
        return ((Number) field(owner.getClass(), owner, name)).longValue();
    }

    private static Object field(Class<?> type, Object owner, String name) {
        try {
            return type.getField(name).get(owner);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("EasyAuth field is unavailable: " + name, error);
        }
    }

    private static Object invoke(Object owner, String name) {
        return invoke(owner.getClass(), owner, name);
    }

    private static Object invoke(Class<?> type, Object owner, String name) {
        return invoke(type, owner, name, null, null);
    }

    private static Object invoke(Object owner, String name, Class<?> parameter, Object argument) {
        return invoke(owner.getClass(), owner, name, parameter, argument);
    }

    private static Object invoke(Class<?> type, Object owner, String name, Class<?> parameter, Object argument) {
        try {
            Method method = parameter == null ? type.getMethod(name) : type.getMethod(name, parameter);
            return parameter == null ? method.invoke(owner) : method.invoke(owner, argument);
        } catch (InvocationTargetException error) {
            throw new IllegalStateException("EasyAuth operation failed: " + name, error.getCause());
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("EasyAuth operation is unavailable: " + name, error);
        }
    }
}
