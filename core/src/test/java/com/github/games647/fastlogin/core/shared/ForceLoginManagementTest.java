/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.hooks.DefaultPasswordGenerator;
import com.github.games647.fastlogin.core.shared.event.FastLoginAutoLoginEvent;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import net.md_5.bungee.config.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.mockito.ArgumentCaptor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ForceLoginManagementTest {

    @ParameterizedTest
    @EnumSource(LoginMethodDecider.AccountState.class)
    void unverifiedFactsNeverAuthenticateAcrossPolicyAndConsentMatrix(
            LoginMethodDecider.AccountState account) throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser")).thenReturn(account);
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("ownership-conflict"), any()))
                .thenReturn("ownership-conflict");
        for (IdentityClaim.Consent consent : IdentityClaim.Consent.values()) {
            for (boolean autoLogin : new boolean[]{false, true}) {
                TestLoginSession session = new TestLoginSession("TestUser", true, null);
                session.setUuid(UUID.randomUUID()); // even an injected UUID is not verification
                session.setFacts(new IdentityClaim.Facts(false, false, consent, autoLogin, true, false));
                TestForceLoginManagement management = createManagement(session, false);
                management.run();
                assertFalse(management.premiumHandlingAllowed);
                assertEquals(0, management.ackCount);
                if (account == LoginMethodDecider.AccountState.PREMIUM_OWNED
                        || account == LoginMethodDecider.AccountState.OWNER_MISMATCH
                        || autoLogin && account == LoginMethodDecider.AccountState.PASSWORD_ACCOUNT
                        && consent == IdentityClaim.Consent.YES) {
                    assertEquals("ownership-conflict", management.denied);
                } else {
                    assertNull(management.denied);
                }
            }
        }
        verify(authPlugin, never()).forceLogin(any());
        verify(authPlugin, never()).forceRegister(any(), anyString());
        verify(storage, never()).saveQuietly(any());
        verify(core, never()).resetVerificationState(anyString());
    }

    private FastLoginCore<Object, Object, PlatformPlugin<Object>> core;
    private PlatformPlugin<Object> plugin;
    private Configuration config;
    private SQLStorage storage;
    private Logger logger;
    private AuthPlugin<Object> authPlugin;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        core = mock(FastLoginCore.class);
        plugin = mock(PlatformPlugin.class);
        config = mock(Configuration.class);
        storage = mock(SQLStorage.class);
        logger = mock(Logger.class);
        authPlugin = mock(AuthPlugin.class);

        doReturn(plugin).when(core).getPlugin();
        when(core.getConfig()).thenReturn(config);
        when(core.getStorage()).thenReturn(storage);
        when(plugin.getLog()).thenReturn(logger);
        // mock FastLoginCore never initializes localeMessages → stub to no-op
        doNothing().when(core).sendLocaleMessage(anyString(), any());
        // plugins that store the generated password keep the interface default
        when(authPlugin.notifyGeneratedPassword()).thenReturn(true);
        // the mocked storage reports a successful write unless a test overrides it
        when(storage.saveQuietly(any())).thenReturn(true);
        // the production save windows run inside withNameLock - the
        // mock must execute the passed runnable so the wrapped saves still happen
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return null;
        }).when(storage).withNameLock(anyString(), any(Runnable.class));
        // production re-reads the row inside the lock; the mock applies the
        // changes to the session profile and persists it, so the existing
        // saveQuietly assertions still describe what the row receives
        when(storage.saveProfileLocked(anyString(), any(StoredProfile.class), any()))
                .thenAnswer(invocation -> {
                    StoredProfile sessionProfile = invocation.getArgument(1);
                    Consumer<StoredProfile> changes = invocation.getArgument(2);
                    changes.accept(sessionProfile);
                    return storage.saveQuietly(sessionProfile) ? sessionProfile : null;
                });
    }

    // ---- proxy without auth hook: record the observation, never the consent ----

    @Test
    void proxyWithoutAuthHookRecordsObservationWithoutConsent() {
        // Velocity: authPlugin is always null (no setAuthPluginHook call in the
        // velocity module). The proxy verified the session, so the observation
        // must be written locally instead of waiting for a SuccessMessage ack —
        // but this write happens BEFORE the backend decided, and a mismatched
        // identity or ownership can still reject the login, so the write must
        // never grant the upgrade consent.
        UUID premiumUuid = UUID.randomUUID();
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(premiumUuid);

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        assertFalse(profile.isOnlinemodePreferred(),
                "the pre-decision write must not grant the upgrade consent");
        assertEquals(premiumUuid, profile.getId());
        assertFalse(profile.isSameNameCracked(), "a passing verification refutes the observation");
        verify(storage).saveQuietly(profile);
        assertEquals(1, mgmt.ackCount, "proxy must still forward the force-login action");
    }

    @Test
    void proxyWriteRecordsPremiumUuidOnStaleCrackedRow() {
        // Locks the null-branch save semantics: a StoredProfile backed by an
        // existing premium=false row gets the premium UUID observation (which is
        // what routes the name through verification on the next login), while the
        // consent bit is left untouched. Reachable via JoinManagement.isNameChanged,
        // which passes an existing row (premium=false, rowId>=0) into
        // requestPremiumLogin when a player changed their name.
        UUID premiumUuid = UUID.randomUUID();
        StoredProfile profile = new StoredProfile(1, null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1",
                java.time.Instant.now());
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(premiumUuid);

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        assertFalse(profile.isOnlinemodePreferred(), "the observation write never flips the consent");
        assertEquals(premiumUuid, profile.getId());
        verify(storage).saveQuietly(profile);
    }

    @Test
    void linkedBedrockReconnectDoesNotEraseAJavaUuid() {
        UUID premiumUuid = UUID.randomUUID();
        StoredProfile profile = new StoredProfile(premiumUuid, "TestUser", true, FloodgateState.LINKED, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setBedrockVerified(true);

        createManagement(session, true).run();

        assertEquals(premiumUuid, profile.getId());
        assertTrue(profile.isOnlinemodePreferred());
        verify(storage).saveQuietly(profile);
        verify(core, never()).resetVerificationState(anyString());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "false, false, false, false", // Unverified: the local placeholder cannot be opened.
        "true, false, false, false",  // Mojang verified a different owner.
        "true, true, false, false",   // Legacy row: a password account has no recorded consent.
        "true, true, true, true"      // Only the verified linked owner authenticates.
    })
    void linkedAccountRequiresMatchingVerifiedOwner(boolean verified, boolean matching, boolean bound, boolean login)
            throws Exception {
        UUID owner = UUID.randomUUID();
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.LINKED, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.NO, true, true, false));
        session.setUuid(matching ? owner : UUID.randomUUID());
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("ownership-conflict"), any()))
                .thenReturn("ownership-conflict");
        when(authPlugin.inspectAccount("TestUser")).thenReturn(bound || !matching
                ? LoginMethodDecider.AccountState.PREMIUM_OWNED : LoginMethodDecider.AccountState.PASSWORD_ACCOUNT);
        when(authPlugin.getPremiumOwner("TestUser")).thenReturn(owner);
        when(authPlugin.forceLogin(any())).thenReturn(true);

        TestForceLoginManagement management = createManagement(session, verified);
        management.run();

        assertEquals(login, management.premiumHandlingAllowed);
        assertEquals(login ? 1 : 0, management.ackCount);
        assertEquals(login, profile.isOnlinemodePreferred());
        assertEquals(login ? owner : null, profile.getId());
        assertEquals(!matching ? "ownership-conflict" : null, management.denied);
        verify(authPlugin, org.mockito.Mockito.times(login ? 1 : 0)).forceLogin(any());
        verify(authPlugin, never()).forceRegister(any(), anyString());
    }

    // ---- backend with AuthMe 6.0 bypass (forceLogin returns false) ----

    @Test
    void verifiedPremiumLoginSkipsForceLoginWhenAuthMeBypassedAndStillAcKs() throws Exception {
        // AuthMe 6.0: AsynchronousJoin.canBypassWithPremium() authenticates the
        // player before FLP's ForceLoginTask, so forceLogin() returns false.
        // In proxy mode the backend session keeps profile=null — the branch must
        // not NPE and still has to ack the proxy so it persists the premium row.
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(true);
        when(authPlugin.forceLogin(any())).thenReturn(false);
        // the bypass leaves the player authenticated, which is what licenses the ack
        when(authPlugin.isAuthenticated(any())).thenReturn(true);

        TestLoginSession session = new TestLoginSession("TestUser", true, null);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(storage, never()).saveQuietly(any());
        assertEquals(1, mgmt.ackCount, "backends must ack verified premium sessions even when forceLogin fails");
    }

    // ---- regression: successful forceLogin keeps saving + acking ----

    @Test
    void profileSaveRetriesOnceThenSucceedsAndAcknowledges() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(true);
        when(authPlugin.forceLogin(any())).thenReturn(true);
        when(storage.saveQuietly(any())).thenReturn(false, true);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(storage, times(2)).saveProfileLocked(eq("TestUser"), same(profile), any());
        assertNull(mgmt.denied);
        assertEquals(1, mgmt.ackCount);
        assertTrue(profile.isOnlinemodePreferred());
    }

    @Test
    void profileSaveFailureAfterRetryDisconnectsWithMessageAndDoesNotAck() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(true);
        when(authPlugin.forceLogin(any())).thenReturn(true);
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("profile-save-failed"), any()))
                .thenReturn("profile-save-failed");
        when(storage.saveQuietly(any())).thenReturn(false, false);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(storage, times(2)).saveQuietly(profile);
        assertEquals("profile-save-failed", mgmt.denied);
        assertEquals(0, mgmt.ackCount, "a failed profile save must not acknowledge the login");
    }

    @Test
    void alreadyAuthenticatedPremiumStillDisconnectsWhenProfileSaveFailsAfterRetry() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PREMIUM_OWNED);
        when(authPlugin.forceLogin(any())).thenReturn(false);
        when(authPlugin.isAuthenticated(any())).thenReturn(true);
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("profile-save-failed"), any()))
                .thenReturn("profile-save-failed");
        when(storage.saveQuietly(any())).thenReturn(false, false);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        session.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, true, false, false));

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(storage, times(2)).saveQuietly(profile);
        assertEquals("profile-save-failed", mgmt.denied);
        assertEquals(0, mgmt.ackCount, "an authenticated session must still not be acknowledged without a saved FLP profile");
    }

    @Test
    void crackedProfileSaveFailureAfterRetryDisconnectsWithoutObservationNotice() {
        StoredProfile profile = new StoredProfile(1, null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1",
                java.time.Instant.now());
        profile.setSameNameCracked(true);
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("profile-save-failed"), any()))
                .thenReturn("profile-save-failed");
        when(storage.saveQuietly(any())).thenReturn(false, false);

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        verify(storage, times(2)).saveQuietly(profile);
        assertEquals("profile-save-failed", mgmt.denied);
        verify(core, never()).consumeSameNameCrackedNotice(anyString());
    }

    @Test
    void proxyProfileSaveFailureAfterRetryDisconnectsWithoutDeclaration() {
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("profile-save-failed"), any()))
                .thenReturn("profile-save-failed");
        when(storage.saveQuietly(any())).thenReturn(false, false);

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(storage, times(2)).saveQuietly(profile);
        assertEquals("profile-save-failed", mgmt.denied);
        assertEquals(0, mgmt.ackCount, "a proxy must not declare the login before persisting its profile");
    }

    @Test
    void preAdmissionSaveAllowsEntryWithoutDuplicateSaveOrConfirmation() {
        UUID premiumUuid = UUID.randomUUID();
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(premiumUuid);
        AtomicInteger denied = new AtomicInteger();

        boolean allowed = LoginProfilePersistence.saveBeforeAdmission(
                storage, logger, session, "TestUser", true, denied::incrementAndGet);

        assertTrue(allowed);
        assertEquals(0, denied.get());
        assertEquals(premiumUuid, profile.getId());
        assertTrue(session.isProfileSavedBeforeAdmission());
        verify(storage, times(1)).saveProfileLocked(eq("TestUser"), same(profile), any());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(storage, times(1)).saveProfileLocked(eq("TestUser"), same(profile), any());
        assertEquals(1, mgmt.ackCount, "the connected task must confirm once and not save again");
        assertFalse(session.isProfileSavedBeforeAdmission());
    }

    @Test
    void preAdmissionFirstFailureRetriesOnceThenAllowsEntry() {
        when(storage.saveQuietly(any())).thenReturn(false, true);
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        AtomicInteger denied = new AtomicInteger();

        boolean allowed = LoginProfilePersistence.saveBeforeAdmission(
                storage, logger, session, "TestUser", true, denied::incrementAndGet);

        assertTrue(allowed);
        assertEquals(0, denied.get());
        assertTrue(session.isProfileSavedBeforeAdmission());
        verify(storage, times(2)).saveProfileLocked(eq("TestUser"), same(profile), any());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();
        verify(storage, times(2)).saveProfileLocked(eq("TestUser"), same(profile), any());
        assertEquals(1, mgmt.ackCount);
    }

    @Test
    void preAdmissionRetryFailureDeniesAndDoesNotMarkSaved() {
        when(storage.saveQuietly(any())).thenReturn(false, false);
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        AtomicInteger denied = new AtomicInteger();

        boolean allowed = LoginProfilePersistence.saveBeforeAdmission(
                storage, logger, session, "TestUser", true, denied::incrementAndGet);

        assertFalse(allowed);
        assertEquals(1, denied.get());
        assertFalse(session.isProfileSavedBeforeAdmission());
        verify(storage, times(2)).saveProfileLocked(eq("TestUser"), same(profile), any());
    }

    @Test
    void preAdmissionCrackedBookkeepingIsNotSavedAgainAfterConnect() {
        StoredProfile profile = new StoredProfile(1, null, "TestUser", false, FloodgateState.FALSE,
                "127.0.0.1", java.time.Instant.now());
        profile.setSameNameCracked(true);
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);
        AtomicInteger denied = new AtomicInteger();

        assertTrue(LoginProfilePersistence.saveBeforeAdmission(
                storage, logger, session, "TestUser", false, denied::incrementAndGet));

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        verify(storage, times(1)).saveProfileLocked(eq("TestUser"), same(profile), any());
        assertTrue(profile.isSameNameCracked());
        assertEquals(0, denied.get());
        assertEquals(0, mgmt.ackCount);
    }

    @Test
    void successfulForceLoginSavesAndAcKs() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(true);
        when(authPlugin.forceLogin(any())).thenReturn(true);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        profile.setSameNameCracked(true);
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        // the confirmed outcome ("registered as premium") is what records consent
        assertTrue(profile.isOnlinemodePreferred());
        assertFalse(profile.isSameNameCracked(), "a passing verification refutes the observation");
        verify(storage).saveQuietly(profile);
        assertEquals(1, mgmt.ackCount);
    }

    // ---- auth-plugin premium recovery confirms ownership and converges the proxy record ----

    @Test
    void premiumOwnedAccountRecoversExplicitNoConsentAndWarns() throws Exception {
        assertPremiumRecovery(IdentityClaim.Consent.NO, true, true);
    }

    @Test
    void premiumOwnedAccountRecoversUnknownConsentAndWarns() throws Exception {
        assertPremiumRecovery(IdentityClaim.Consent.UNKNOWN, true, true);
    }

    @Test
    void alreadyAuthenticatedPremiumRecoveryStillAcknowledgesTheProxy() throws Exception {
        assertPremiumRecovery(IdentityClaim.Consent.NO, false, false);
    }

    @Test
    void vetoedAutoLoginNeverRecordsConsentEvenWhenAuthPluginAuthenticated() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PREMIUM_OWNED);
        when(authPlugin.isAuthenticated(any())).thenReturn(true);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        session.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.YES, true, false, false));

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.cancelAutoLoginEvent = true;
        mgmt.run();

        assertFalse(profile.isOnlinemodePreferred(), "a vetoed auto login must not become consent");
        assertEquals(0, mgmt.ackCount, "the proxy must not be told a vetoed login succeeded");
        verify(authPlugin, never()).forceLogin(any());
        verify(storage, never()).saveQuietly(any());
    }

    @Test
    void failedForceActionWithoutAuthenticationRecordsNoConsentAndNoAck() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PREMIUM_OWNED);
        when(authPlugin.forceLogin(any())).thenReturn(false);
        // a real failure (or a vetoed event) leaves the session unauthenticated

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        session.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.NO, true, false, false));

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        assertFalse(profile.isOnlinemodePreferred(), "a rejected login must not become consent");
        assertEquals(0, mgmt.ackCount, "the proxy must not be told a rejected login succeeded");
        verify(storage, never()).saveQuietly(any());
    }

    @Test
    void consistentPremiumOwnershipDoesNotEmitARecoveryWarning() throws Exception {
        assertPremiumRecovery(IdentityClaim.Consent.YES, true, true);
    }

    @ParameterizedTest
    @EnumSource(IdentityClaim.Consent.class)
    void policyOffDoesNotRecoverPremiumOwnerAndExplainsMissingPassword(IdentityClaim.Consent consent)
            throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PREMIUM_OWNED);
        TestLoginSession session = new TestLoginSession("TestUser", true, null);
        session.setUuid(UUID.randomUUID());
        session.setFacts(new IdentityClaim.Facts(false, false, consent, false, true, false));
        TestForceLoginManagement management = createManagement(session, true);
        management.run();
        assertNull(management.denied);
        assertFalse(management.premiumHandlingAllowed);
        assertEquals(0, management.ackCount);
        verify(authPlugin, never()).forceLogin(any());
        verify(authPlugin, never()).forceRegister(any(), anyString());
        verify(storage, never()).saveQuietly(any());
        verify(core).sendLocaleMessage("premium-policy-disabled", management.player);
        verify(core, never()).sendLocaleMessage(org.mockito.ArgumentMatchers.eq("premium-password-login"), any());
    }

    private void assertPremiumRecovery(IdentityClaim.Consent consent, boolean loginResult,
                                        boolean localProfile) throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PREMIUM_OWNED);
        when(authPlugin.forceLogin(any())).thenReturn(loginResult);
        if (!loginResult) {
            // the AuthMe 6.0 case: AsynchronousJoin already authenticated the
            // player before ForceLoginTask ran, so forceLogin reports false
            when(authPlugin.isAuthenticated(any())).thenReturn(true);
        }

        StoredProfile profile = localProfile
                ? new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1") : null;
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        session.setFacts(new IdentityClaim.Facts(false, false, consent, true, false, false));

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        assertNull(mgmt.denied);
        assertTrue(mgmt.premiumHandlingAllowed);
        verify(authPlugin).forceLogin(mgmt.player);
        if (profile != null) {
            assertTrue(profile.isOnlinemodePreferred(), "R-7 confirms premium ownership");
            assertEquals(session.getUuid(), profile.getId());
            verify(storage).saveQuietly(profile);
        } else {
            verify(storage, never()).saveQuietly(any());
        }
        assertEquals(1, mgmt.ackCount, "the backend must acknowledge the premium outcome to its proxy");
        String warning = "Recovered verified premium login for {} from the auth plugin's premium account "
                + "despite proxy consent {}; requested proxy resynchronization";
        if (consent != IdentityClaim.Consent.YES) {
            verify(logger).warn(warning, "TestUser", consent);
        } else {
            verify(logger, never()).warn(org.mockito.ArgumentMatchers.eq(warning), any(), any());
        }
    }

    // ---- a cracked join is not an identity reset ----

    @Test
    void passwordFallbackDoesNotMarkPremiumOrAcknowledgeConsent() throws Exception {
        assertPasswordFallback(IdentityClaim.Consent.NO);
    }

    @Test
    void unknownConsentPasswordFallbackAlsoExplainsHowToUpgrade() throws Exception {
        assertPasswordFallback(IdentityClaim.Consent.UNKNOWN);
    }

    @Test
    void unverifiedPasswordAccountDoesNotGetThePremiumPasswordNotice() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PASSWORD_ACCOUNT);
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID()); // an injected UUID is not verification
        session.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.UNKNOWN, true, true, false));
        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();
        assertNull(mgmt.denied);
        assertFalse(mgmt.premiumHandlingAllowed);
        assertEquals(0, mgmt.ackCount);
        verify(storage, never()).saveQuietly(any());
        verify(authPlugin, never()).forceLogin(any());
        verify(authPlugin, never()).forceRegister(any(), anyString());
        verify(core, never()).sendLocaleMessage(
                org.mockito.ArgumentMatchers.eq("premium-password-login"), any());
    }

    private void assertPasswordFallback(IdentityClaim.Consent consent) throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PASSWORD_ACCOUNT);
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());
        session.setFacts(new IdentityClaim.Facts(false, false, consent, true, false, false));
        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();
        assertNull(mgmt.denied);
        assertFalse(mgmt.premiumHandlingAllowed);
        assertFalse(profile.isOnlinemodePreferred());
        assertEquals(0, mgmt.ackCount);
        verify(storage, never()).saveQuietly(any());
        verify(authPlugin, never()).forceLogin(any());
        verify(authPlugin, never()).forceRegister(any(), anyString());
        verify(core).sendLocaleMessage("premium-password-login", mgmt.player);
    }

    @Test
    void standaloneWithoutFactsDoesNotSendProxyPasswordExplanation() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(true);
        when(authPlugin.forceLogin(any())).thenReturn(true);
        TestLoginSession session = new TestLoginSession("TestUser", true, null);
        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();
        assertFalse(session.isFactsPresent());
        verify(core, never()).sendLocaleMessage(org.mockito.ArgumentMatchers.eq("premium-password-login"), any());
        verify(authPlugin, never()).inspectAccount(anyString());
    }

    @Test
    void standaloneJavaAccountRequiresConsentForTheCurrentName() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.inspectAccount("TestUser"))
                .thenReturn(LoginMethodDecider.AccountState.PASSWORD_ACCOUNT);
        when(authPlugin.forceLogin(any())).thenReturn(true);
        StoredProfile consented = new StoredProfile(
                null, "TestUser", true, FloodgateState.FALSE, "127.0.0.1");
        TestForceLoginManagement unconsented = createManagement(
                new TestLoginSession("TestUser", true, null), true);
        TestForceLoginManagement registrationRoute = createManagement(
                new TestLoginSession("TestUser", false, consented), true);
        TestForceLoginManagement bound = createManagement(
                new TestLoginSession("TestUser", true, consented), true);
        for (TestForceLoginManagement management : Arrays.asList(unconsented, registrationRoute, bound)) {
            management.standaloneJavaDecision = true;
            management.run();
        }
        assertEquals(0, unconsented.ackCount);
        assertEquals(0, registrationRoute.ackCount);
        assertEquals(1, bound.ackCount);
        verify(authPlugin).forceLogin(any());
        verify(authPlugin, never()).forceRegister(any(), anyString());
    }

    @Test
    void unreadableAccountKeepsItsOwnExplanationInsteadOfPasswordUpgradeNotice() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(authPlugin.inspectAccount("TestUser")).thenThrow(new IllegalStateException("database unavailable"));
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("account-state-unavailable"), any()))
                .thenReturn("account-state-unavailable");
        TestLoginSession session = new TestLoginSession("TestUser", true, null);
        session.setFacts(new IdentityClaim.Facts(false, false, IdentityClaim.Consent.UNKNOWN, true, true, false));
        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();
        verify(plugin).sendMessage(mgmt.player, "account-state-unavailable");
        verify(core, never()).sendLocaleMessage(org.mockito.ArgumentMatchers.eq("premium-password-login"), any());
        verify(authPlugin, never()).forceLogin(any());
        assertEquals(0, mgmt.ackCount);
    }

    @Test
    void crackedJoinKeepsRecordObservations() {
        // The name -> premium UUID and the same-name cracked observations are
        // facts about the name; an ordinary offline join neither refutes nor
        // revokes them (only the toggles and a passing verification do).
        UUID premiumUuid = UUID.randomUUID();
        StoredProfile profile = new StoredProfile(1, premiumUuid, "TestUser", false, FloodgateState.FALSE,
                "127.0.0.1", java.time.Instant.now());
        profile.setSameNameCracked(true);
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        assertFalse(profile.isOnlinemodePreferred());
        assertEquals(premiumUuid, profile.getId(), "the premium UUID observation survives an offline join");
        assertTrue(profile.isSameNameCracked(), "the observation survives an offline join");
        verify(storage).saveQuietly(profile);
    }

    // ---- a passing verification resets the unverified-attempt streak ----

    @Test
    void verifiedLoginResetsUnverifiedAttempts() {
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(core).resetVerificationState("TestUser");
    }

    // ---- the one-time notice for a freshly confirmed observation ----

    @Test
    void crackedJoinDeliversTheOneTimeObservationNotice() {
        StoredProfile profile = new StoredProfile(1, null, "TestUser", false, FloodgateState.FALSE,
                "127.0.0.1", java.time.Instant.now());
        profile.setSameNameCracked(true);
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);
        when(core.consumeSameNameCrackedNotice("TestUser")).thenReturn(true);

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        verify(core).sendLocaleMessage("same-name-cracked-recorded", (Object) "fakePlayer");
    }

    @Test
    void crackedJoinWithoutQueuedNoticeStaysSilent() {
        StoredProfile profile = new StoredProfile(1, null, "TestUser", false, FloodgateState.FALSE,
                "127.0.0.1", java.time.Instant.now());
        profile.setSameNameCracked(true);
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);
        when(core.consumeSameNameCrackedNotice("TestUser")).thenReturn(false);

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        verify(core, never()).sendLocaleMessage(anyString(), any());
    }

    @Test
    void clearedObservationSkipsTheQueuedNotice() {
        // the record was cleared between the confirmation and this join (for
        // example an administrator ran /flp premium): the stale "recorded as
        // cracked" notice must not be shown
        StoredProfile profile = new StoredProfile(1, null, "TestUser", false, FloodgateState.FALSE,
                "127.0.0.1", java.time.Instant.now());
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);
        when(core.consumeSameNameCrackedNotice("TestUser")).thenReturn(true);

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        verify(core, never()).sendLocaleMessage(anyString(), any());
    }

    // ---- a fresh cracked join creates the plain record ----

    @Test
    void crackedSessionPersistsPremiumFalseRow() {
        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", false, profile);

        TestForceLoginManagement mgmt = createManagement(session, false);
        mgmt.run();

        assertFalse(profile.isOnlinemodePreferred());
        assertNull(profile.getId());
        verify(storage).saveQuietly(profile);
    }

    // ---- generated password message ----

    @Test
    void generatedPasswordIsAnnouncedWhenTheAuthPluginStoredIt() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(core.getPasswordGenerator()).thenReturn(new DefaultPasswordGenerator<>());
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("auto-register"), any()))
                .thenReturn("Password: %password");
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(false);
        when(authPlugin.forceRegister(any(), anyString())).thenReturn(true);
        when(authPlugin.notifyGeneratedPassword()).thenReturn(true);

        TestLoginSession session = new TestLoginSession("TestUser", true, null);
        session.setUuid(UUID.randomUUID());
        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(plugin).sendMessage(any(), message.capture());
        assertFalse(message.getValue().contains("%password"),
                "the placeholder must be replaced with the generated password");
        assertTrue(message.getValue().startsWith("Password: "));
    }

    @Test
    void generatedPasswordIsNotAnnouncedWhenTheAuthPluginDidNotStoreIt() throws Exception {
        // AuthMe 6.0's takeover pre-creates the record with an empty password hash: announcing
        // the generated password would promise one that the database does not have.
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(core.getPasswordGenerator()).thenReturn(new DefaultPasswordGenerator<>());
        when(core.getMessageFor(org.mockito.ArgumentMatchers.eq("auto-register"), any()))
                .thenReturn("Password: %password");
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(false);
        when(authPlugin.forceRegister(any(), anyString())).thenReturn(true);
        when(authPlugin.notifyGeneratedPassword()).thenReturn(false);

        TestLoginSession session = new TestLoginSession("TestUser", true, null);
        session.setUuid(UUID.randomUUID());
        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(authPlugin).forceRegister(any(), anyString());
        verify(plugin, never()).sendMessage(any(), anyString());
    }

    // ---- auto-register-unknown gates the "no local account" cell ----

    @Test
    void standaloneGuidesRegistrationWhenAutoRegisterUnknownIsOff() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(false);
        when(authPlugin.isRegistered("TestUser")).thenReturn(false);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(authPlugin, never()).forceRegister(any(), anyString());
        verify(authPlugin, never()).forceLogin(any());
        verify(storage, never()).saveQuietly(any());
        assertEquals(0, mgmt.ackCount, "guide register is not a confirmed premium outcome");
    }

    @Test
    void standaloneAutoRegistersWhenAutoRegisterUnknownIsOn() throws Exception {
        when(core.getAuthPluginHook()).thenReturn(authPlugin);
        when(core.getPasswordGenerator()).thenReturn(new DefaultPasswordGenerator<>());
        when(config.get("autoLogin")).thenReturn(true);
        when(config.get("auto-register-unknown")).thenReturn(true);
        when(authPlugin.isRegistered("TestUser")).thenReturn(false);
        when(authPlugin.forceRegister(any(), anyString())).thenReturn(true);

        StoredProfile profile = new StoredProfile(null, "TestUser", false, FloodgateState.FALSE, "127.0.0.1");
        TestLoginSession session = new TestLoginSession("TestUser", true, profile);
        session.setUuid(UUID.randomUUID());

        TestForceLoginManagement mgmt = createManagement(session, true);
        mgmt.run();

        verify(authPlugin).forceRegister(any(), anyString());
    }

    @SuppressWarnings("unchecked")
    private TestForceLoginManagement createManagement(TestLoginSession session, boolean onlineMode) {
        return new TestForceLoginManagement(core, (Object) "fakePlayer", session, onlineMode);
    }

    private static class TestLoginSession extends LoginSession {
        TestLoginSession(String username, boolean registered, StoredProfile profile) {
            super(username, registered, profile);
        }
    }

    private static class TestForceLoginManagement
            extends ForceLoginManagement<Object, Object, TestLoginSession, PlatformPlugin<Object>> {

        private final boolean onlineMode;
        private int ackCount;
        private boolean cancelAutoLoginEvent;
        private boolean standaloneJavaDecision;

        TestForceLoginManagement(FastLoginCore<Object, Object, PlatformPlugin<Object>> core,
                                 Object player, TestLoginSession session, boolean onlineMode) {
            super(core, player, session);
            this.onlineMode = onlineMode;
        }

        @Override
        public FastLoginAutoLoginEvent callFastLoginAutoLoginEvent(LoginSession session, StoredProfile profile) {
            FastLoginAutoLoginEvent event = mock(FastLoginAutoLoginEvent.class);
            when(event.isCancelled()).thenReturn(cancelAutoLoginEvent);
            return event;
        }

        @Override
        public void onForceActionSuccess(LoginSession session) {
            ackCount++;
        }

        @Override
        public String getName(Object player) {
            return "TestUser";
        }

        @Override
        public boolean isOnline(Object player) {
            return true;
        }

        @Override
        public boolean isOnlineMode() {
            return onlineMode;
        }

        @Override
        protected boolean usesStandaloneJavaDecision() {
            return standaloneJavaDecision;
        }

        @Override
        public void denyLogin(Object player, String message) {
            denied = message;
        }

        private String denied;
    }
}
