/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee;

import com.github.games647.fastlogin.core.api.FastLoginProviderRegistry;
import com.github.games647.fastlogin.core.api.FastLoginProviderRegistry.RegistrationResult;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

class ProviderRegistrationTest {

    private final FastLoginCore<ProxiedPlayer, CommandSender, FastLoginBungee> core =
            new FastLoginCore<>(mock(FastLoginBungee.class));

    @Test
    void registrationInstallsHookOnTheProxyCore() {
        AuthPlugin<ProxiedPlayer> first = mock(AuthPlugin.class);
        AuthPlugin<ProxiedPlayer> second = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(first));
        assertSame(first, core.getAuthPluginHook());
        assertEquals(RegistrationResult.ALREADY_SET, FastLoginProviderRegistry.register(second));
        assertSame(first, core.getAuthPluginHook());
    }

    @Test
    void registrationAfterStartupWindowIsTooLate() {
        FastLoginProviderRegistry.closeRegistration();
        assertEquals(RegistrationResult.TOO_LATE, FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
    }
}
