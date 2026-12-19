/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.api;

import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.shared.FastLoginCore;

/**
 * Explicit registration entry for third-party authentication plugins.
 *
 * <p>Registration is only accepted until FastLoginPlus finishes selecting its
 * authentication provider: on classic backends that is the built-in provider
 * selection shortly after startup, on proxies the end of the startup window.
 * The first accepted registration wins; later calls report
 * {@link RegistrationResult#ALREADY_SET} and never replace an installed hook.
 * Hooks registered before FastLoginPlus is enabled are held and applied as soon
 * as its core exists.</p>
 *
 * <p>Compatibility of this entry follows the additive-only rule for extension
 * interfaces: method signatures and existing semantics never change, and
 * {@link RegistrationResult} values are only added, never renamed.</p>
 */
public final class FastLoginProviderRegistry {

    /**
     * Outcome of {@link #register(AuthPlugin)}.
     */
    public enum RegistrationResult {
        /** The hook was accepted and becomes the selected auth provider. */
        ACCEPTED,
        /** A hook is already registered or selected; the existing one is kept. */
        ALREADY_SET,
        /** Provider selection already finished; the hook is ignored. */
        TOO_LATE,
        /** The given hook is null. */
        INVALID
    }

    private static volatile FastLoginCore<?, ?, ?> current;
    private static volatile boolean closed;
    private static AuthPlugin<?> pending;

    private FastLoginProviderRegistry() {
    }

    /**
     * Registers an external authentication hook. Only the first registration is
     * accepted; failures are reported through the result and never thrown.
     *
     * @param hook the authentication hook to install, usually created by the
     *             calling authentication plugin
     * @return the registration outcome
     */
    public static RegistrationResult register(AuthPlugin<?> hook) {
        if (hook == null) {
            return RegistrationResult.INVALID;
        }
        FastLoginCore<?, ?, ?> target = current;
        if (target == null) {
            synchronized (FastLoginProviderRegistry.class) {
                target = current;
                if (target == null) {
                    if (closed) {
                        return RegistrationResult.TOO_LATE;
                    }
                    if (pending != null) {
                        return RegistrationResult.ALREADY_SET;
                    }
                    pending = hook;
                    return RegistrationResult.ACCEPTED;
                }
            }
        }
        synchronized (target) {
            if (closed || current != target) {
                return RegistrationResult.TOO_LATE;
            }
            if (target.getAuthPluginHook() != null) {
                return RegistrationResult.ALREADY_SET;
            }
            write(target, hook);
            return RegistrationResult.ACCEPTED;
        }
    }

    /**
     * Closes the registration window. Only FastLoginPlus calls this after
     * provider selection finished. A misdirected call only blocks later
     * registrations in the current startup; it grants no permissions and
     * touches no data.
     */
    public static void closeRegistration() {
        closed = true;
    }

    /**
     * Attaches a freshly created core as the registration target and applies a
     * hook registered before FastLoginPlus was enabled. Only FastLoginPlus
     * calls this, right before the core is published to its platform.
     *
     * @param core the core under construction
     */
    public static void attach(FastLoginCore<?, ?, ?> core) {
        synchronized (FastLoginProviderRegistry.class) {
            if (current != core) {
                closed = false;
                current = core;
            }
            if (pending != null) {
                AuthPlugin<?> hook = pending;
                pending = null;
                synchronized (core) {
                    if (core.getAuthPluginHook() == null) {
                        write(core, hook);
                    }
                }
            }
        }
    }

    /**
     * Releases only the disabling instance, even if a replacement has already started.
     *
     * @param core the core being disabled
     */
    public static synchronized void detach(FastLoginCore<?, ?, ?> core) {
        if (core != null && current == core) {
            synchronized (core) {
                closed = true;
                current = null;
            }
        }
    }

    @SuppressWarnings({"deprecation", "unchecked"})
    private static void write(FastLoginCore<?, ?, ?> target, AuthPlugin<?> hook) {
        FastLoginCore rawCore = target;
        rawCore.setAuthPluginHook(hook);
    }

    /** Clears all registration state. Visible for tests only. */
    static void resetForTesting() {
        synchronized (FastLoginProviderRegistry.class) {
            current = null;
            closed = false;
            pending = null;
        }
    }
}
