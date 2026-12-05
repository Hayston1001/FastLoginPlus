/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import java.util.Locale;

/**
 * Outcome of a premium/cracked toggle requested through the web panel.
 *
 * <p>The platform side performs the toggle asynchronously and completes this
 * result exactly once. It distinguishes a confirmed write ({@link State#SUCCESS}),
 * an already-satisfied request ({@link State#NOOP}), a request that was handed
 * to an asynchronous or relay path but could not be confirmed in the wait
 * window ({@link State#PENDING}) and a definite failure ({@link State#FAILED}).
 * A queued request must never be reported as success.</p>
 */
public final class PremiumToggleResult {

    /**
     * High-level toggle state.
     */
    public enum State {
        SUCCESS,
        NOOP,
        PENDING,
        FAILED
    }

    /**
     * Result of the kick step that follows a successful database write.
     */
    public enum Kick {
        NOT_APPLICABLE,
        DISABLED,
        SCHEDULED,
        NOT_ONLINE,
        FAILED,
        UNKNOWN
    }

    /**
     * Failure or pending reason.
     */
    public enum Reason {
        NONE,
        NOT_FOUND,
        NO_STORAGE,
        STORAGE_UNAVAILABLE,
        SAVE_FAILED,
        RELAY_QUEUED,
        RELAY_UNCONFIRMED,
        TIMEOUT,
        INTERNAL
    }

    private final State state;
    private final Kick kick;
    private final Reason reason;

    private PremiumToggleResult(State state, Kick kick, Reason reason) {
        this.state = state;
        this.kick = kick;
        this.reason = reason;
    }

    /**
     * Creates a confirmed success.
     *
     * @param kick the outcome of the kick step
     * @return the result
     */
    public static PremiumToggleResult success(Kick kick) {
        return new PremiumToggleResult(State.SUCCESS, kick, Reason.NONE);
    }

    /**
     * Creates a no-op result: the requested state already applied.
     *
     * @return the result
     */
    public static PremiumToggleResult noop() {
        return new PremiumToggleResult(State.NOOP, Kick.NOT_APPLICABLE, Reason.NONE);
    }

    /**
     * Creates a pending result for a request that could not be confirmed yet.
     *
     * @param reason why the request is pending
     * @return the result
     */
    public static PremiumToggleResult pending(Reason reason) {
        return new PremiumToggleResult(State.PENDING, Kick.UNKNOWN, reason);
    }

    /**
     * Creates a definite failure.
     *
     * @param reason the failure category
     * @return the result
     */
    public static PremiumToggleResult failed(Reason reason) {
        return new PremiumToggleResult(State.FAILED, Kick.NOT_APPLICABLE, reason);
    }

    /**
     * @return the high-level state
     */
    public State getState() {
        return state;
    }

    /**
     * @return the kick outcome
     */
    public Kick getKick() {
        return kick;
    }

    /**
     * @return the failure or pending reason
     */
    public Reason getReason() {
        return reason;
    }

    /**
     * Serializes the kick value for the HTTP response.
     *
     * @return lower-case, dash-separated kick value
     */
    public String getKickValue() {
        return kick.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * Serializes the reason for the HTTP response.
     *
     * <p>{@link Reason#TIMEOUT} is reported as
     * {@code confirmation-timeout}, matching the API contract.</p>
     *
     * @return lower-case, dash-separated reason value
     */
    public String getReasonValue() {
        if (reason == Reason.TIMEOUT) {
            return "confirmation-timeout";
        }
        return reason.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    @Override
    public String toString() {
        return "PremiumToggleResult{" + state + ", kick=" + kick + ", reason=" + reason + '}';
    }
}
