/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.github.games647.fastlogin.protocol.IdentityClaim.Consent;
import com.github.games647.fastlogin.protocol.IdentityClaim.Decision;

import java.util.StringJoiner;
import java.util.UUID;

public abstract class LoginSession {

    private final StoredProfile profile;

    private final String requestUsername;
    private String username;
    private UUID uuid;
    private Decision identityDecision = Decision.UNDECIDED;

    private IdentityClaim.Facts facts = IdentityClaim.Facts.defaults();
    private boolean factsPresent;
    private boolean bedrockVerified;
    private StoredProfile profileSavedBeforeAdmission;

    protected boolean registered;

    public LoginSession(String requestUsername, boolean registered, StoredProfile profile) {
        this.requestUsername = requestUsername;
        this.username = requestUsername;

        this.registered = registered;
        this.profile = profile;
    }

    public String getRequestUsername() {
        return requestUsername;
    }

    public synchronized String getUsername() {
        return username;
    }

    public synchronized void setVerifiedUsername(String username) {
        this.username = username;
    }

    /**
     * Check if user needs registration once login is successful
     * @return This value is always false if we authenticate the player with a cracked authentication
     */
    public synchronized boolean needsRegistration() {
        return !registered;
    }

    /**
     * Sets whether the player is already registered in the auth plugin.
     * Used by the AuthMe 6.0 compat layer to mark a session as registered
     * after pre-creating the AuthMe DB record during the LOGIN phase,
     * so that ForceLoginTask calls forceLogin instead of forceRegister.
     *
     * @param registered true if the player has an auth plugin record
     */
    public synchronized void setRegistered(boolean registered) {
        this.registered = registered;
    }

    public StoredProfile getProfile() {
        return profile;
    }

    /**
     * Records that the proxy persisted this login's profile before admitting
     * the connection to a backend. The connected event uses the saved row
     * without writing it a second time.
     *
     * @param persisted the row returned by the pre-admission save
     */
    public synchronized void markProfileSavedBeforeAdmission(StoredProfile persisted) {
        this.profileSavedBeforeAdmission = java.util.Objects.requireNonNull(persisted, "persisted");
    }

    /**
     * Whether a pre-admission save already completed for this session.
     *
     * @return true when the profile was saved before backend admission
     */
    public synchronized boolean isProfileSavedBeforeAdmission() {
        return profileSavedBeforeAdmission != null;
    }

    /**
     * Consumes the profile saved before admission so a later connected task
     * knows not to save it again.
     *
     * @return the pre-admission row, or null when none was saved
     */
    public synchronized StoredProfile takeProfileSavedBeforeAdmission() {
        StoredProfile saved = profileSavedBeforeAdmission;
        profileSavedBeforeAdmission = null;
        return saved;
    }

    /**
     * Get the premium UUID of this player
     *
     * @return the premium UUID or null if not fetched
     */
    public synchronized UUID getUuid() {
        return uuid;
    }

    /**
     * Set the online UUID if it's fetched
     *
     * @param uuid premium UUID
     */
    public synchronized void setUuid(UUID uuid) {
        this.uuid = uuid;
    }

    public synchronized Decision getIdentityDecision() {
        return identityDecision;
    }

    /**
     * Whether this connection was verified through Floodgate. A Bedrock identity
     * is authenticated by Xbox Live even though it has no Mojang premium UUID.
     *
     * @return true for a Floodgate-verified Bedrock connection
     */
    public synchronized boolean isBedrockVerified() {
        return bedrockVerified;
    }

    public synchronized void setBedrockVerified(boolean bedrockVerified) {
        this.bedrockVerified = bedrockVerified;
    }

    public synchronized void setIdentityDecision(Decision identityDecision) {
        this.identityDecision = java.util.Objects.requireNonNull(identityDecision, "identityDecision");
    }

    /**
     * Computes the observation facts and the upgrade consent this connection
     * declares to the backend. Everything here is a snapshot of the proxy's own
     * record at login time: the record's existence, the recorded consent, the
     * premium UUID observation and the same-name cracked observation.
     *
     * @param core the proxy core, for the policy keys
     */
    public synchronized void computeFacts(FastLoginCore<?, ?, ?> core) {
        StoredProfile stored = profile;
        boolean newPlayer = stored == null || !stored.isExistingPlayer();
        Consent consent = stored != null && stored.isOnlinemodePreferred() ? Consent.YES : Consent.NO;
        // reading the same-name cracked observation follows the configured
        // fallback semantics: with secondAttemptCracked off the mark is
        // dormant and the name is reported as never observed
        boolean premiumName = stored != null
                && (stored.getId() != null
                || (stored.isSameNameCracked() && core.getConfig().getBoolean("secondAttemptCracked")));
        // policy keys live on the proxy and travel with the facts
        this.facts = new IdentityClaim.Facts(newPlayer, premiumName && uuid == null, consent,
                core.getConfig().getBoolean("autoLogin"),
                core.getConfig().getBoolean("auto-register-unknown"),
                core.getConfig().getBoolean("offline-whitelist"));
    }

    /**
     * The declared facts and policy of this connection.
     *
     * @return the proxy's fact bundle for this connection
     */
    public synchronized IdentityClaim.Facts getFacts() {
        return facts;
    }

    /**
     * Applies the identity facts and policy received with a login message
     * (backend side). Marking the facts as present distinguishes "a proxy
     * declared these" (possibly the conservative shape of an older proxy) from
     * "no proxy at all" (standalone deployments read their own keys).
     *
     * @param facts the proxy's fact bundle for this connection
     */
    public synchronized void setFacts(IdentityClaim.Facts facts) {
        this.facts = java.util.Objects.requireNonNull(facts, "facts");
        this.factsPresent = true;
    }

    /**
     * Whether a proxy declared identity facts for this connection.
     *
     * @return true on the message path, false in standalone deployments
     */
    public synchronized boolean isFactsPresent() {
        return factsPresent;
    }

    /**
     * Whether the proxy has no record for this name.
     *
     * @return true when the name is new to FastLoginPlus
     */
    public synchronized boolean isNewPlayer() {
        return facts.newPlayer();
    }

    /**
     * Whether a premium name was observed without a passing verification.
     *
     * @return true for the same-name cracked observation
     */
    public synchronized boolean isSameNameCracked() {
        return facts.sameNameCracked();
    }

    /**
     * The name's upgrade consent as recorded on the proxy.
     *
     * @return consent state, unknown when nothing was declared
     */
    public synchronized Consent getConsent() {
        return facts.consent();
    }

    /**
     * Whether auto-login for verified premium identities is enabled.
     *
     * @return the proxy's autoLogin value
     */
    public synchronized boolean isAutoLogin() {
        return facts.autoLogin();
    }

    /**
     * Whether verified identities without a local account are auto-registered.
     *
     * <p>Scope (the key name misleads — "unknown" is not "strangers/offline
     * players"): the repair case only, for a connection Mojang has verified
     * whose name has no account in the auth plugin (the account was deleted, or
     * the databases drifted apart). Offline/cracked connections are never
     * covered — they carry no identity proof and always go through the register
     * dialog with a password the player chooses. Off = such a verified player
     * gets the register dialog instead of an automatic account.</p>
     *
     * @return the policy value as declared by the proxy
     */
    public synchronized boolean isAutoRegisterUnknown() {
        return facts.autoRegisterUnknown();
    }

    /**
     * Whether unregistered new players are rejected.
     *
     * @return the proxy's offline-whitelist value
     */
    public synchronized boolean isOfflineWhitelist() {
        return facts.offlineWhitelist();
    }

    @Override
    public String toString() {
        return new StringJoiner(", ", LoginSession.class.getSimpleName() + '[', "]")
                .add("profile=" + profile)
                .add("requestUsername='" + requestUsername + '\'')
                .add("username='" + username + '\'')
                .add("uuid=" + uuid)
                .add("registered=" + registered)
                .add("identityDecision=" + identityDecision)
                .add("facts=" + facts)
                .toString();
    }
}
