/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity;

import com.github.games647.fastlogin.core.shared.LoginSession;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.IdentityClaim;

public class VelocityLoginSession extends LoginSession {
    private boolean alreadySaved;
    private boolean alreadyLogged;
    private volatile IdentityClaim forwardingIdentity;

    public VelocityLoginSession(String requestUsername, boolean registered, StoredProfile profile) {
        super(requestUsername, registered, profile);
    }

    public synchronized void setRegistered(boolean registered) {
        this.registered = registered;
    }

    public void setForwardingIdentity(IdentityClaim identity) {
        forwardingIdentity = identity;
    }

    public IdentityClaim getForwardingIdentity() {
        return forwardingIdentity;
    }

    public synchronized boolean isAlreadySaved() {
        return alreadySaved;
    }

    public synchronized void setAlreadySaved(boolean alreadySaved) {
        this.alreadySaved = alreadySaved;
    }

    public synchronized boolean isAlreadyLogged() {
        return alreadyLogged;
    }

    public synchronized void setAlreadyLogged(boolean alreadyLogged) {
        this.alreadyLogged = alreadyLogged;
    }

    @Override
    public synchronized String toString() {
        return this.getClass().getSimpleName() + '{'
            + "alreadySaved=" + alreadySaved
            + ", alreadyLogged=" + alreadyLogged
            + ", registered=" + registered
            + "} " + super.toString();
    }
}
