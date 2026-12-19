/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.api;

import com.github.games647.fastlogin.core.api.FastLoginProviderRegistry.RegistrationResult;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.PlatformPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FastLoginProviderRegistryTest {

    private final PlatformPlugin<Object> plugin = mock(PlatformPlugin.class);

    @BeforeEach
    void openRegistry() {
        FastLoginProviderRegistry.resetForTesting();
    }

    @AfterEach
    void cleanUpRegistry() {
        FastLoginProviderRegistry.resetForTesting();
    }

    @Test
    void closeReleasesOnlyTheCurrentCoreAndRejectsLateRegistrations() throws Exception {
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        FastLoginCore<Object, Object, PlatformPlugin<Object>> first = newCore();
        FastLoginCore<Object, Object, PlatformPlugin<Object>> second = newCore();
        first.close();
        AuthPlugin<Object> hook = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(hook));
        assertSame(hook, second.getAuthPluginHook());
        second.close();
        java.lang.reflect.Field current = FastLoginProviderRegistry.class.getDeclaredField("current");
        current.setAccessible(true);
        assertNull(current.get(null));
        assertEquals(RegistrationResult.TOO_LATE, FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertNull(newCore().getAuthPluginHook());
    }

    @Test
    void nullHookIsInvalid() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        assertEquals(RegistrationResult.INVALID, FastLoginProviderRegistry.register(null));
        assertNull(core.getAuthPluginHook());
    }

    @Test
    void firstRegistrationIsAcceptedAndInstalled() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        AuthPlugin<Object> hook = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(hook));
        assertSame(hook, core.getAuthPluginHook());
    }

    @Test
    void duplicateRegistrationKeepsFirst() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        AuthPlugin<Object> first = mock(AuthPlugin.class);
        AuthPlugin<Object> second = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(first));
        assertEquals(RegistrationResult.ALREADY_SET, FastLoginProviderRegistry.register(second));
        assertSame(first, core.getAuthPluginHook());
    }

    @Test
    void registrationAfterCloseIsTooLateAndKeepsSelectedHook() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        AuthPlugin<Object> first = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(first));
        FastLoginProviderRegistry.closeRegistration();
        assertEquals(RegistrationResult.TOO_LATE, FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertSame(first, core.getAuthPluginHook());
    }

    @Test
    void registrationBeforeCoreIsAppliedOnAttach() {
        AuthPlugin<Object> hook = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(hook));
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        assertSame(hook, core.getAuthPluginHook());
    }

    @Test
    void duplicateRegistrationBeforeCoreIsRejected() {
        AuthPlugin<Object> first = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(first));
        assertEquals(RegistrationResult.ALREADY_SET, FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        assertSame(first, core.getAuthPluginHook());
    }

    @Test
    void newCoreCycleReopensRegistration() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> first = newCore();
        FastLoginProviderRegistry.closeRegistration();
        assertEquals(RegistrationResult.TOO_LATE, FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertNull(first.getAuthPluginHook());
        FastLoginCore<Object, Object, PlatformPlugin<Object>> second = newCore();
        AuthPlugin<Object> hook = mock(AuthPlugin.class);
        assertEquals(RegistrationResult.ACCEPTED, FastLoginProviderRegistry.register(hook));
        assertSame(hook, second.getAuthPluginHook());
    }

    @Test
    @SuppressWarnings("deprecation")
    void legacySetterSharesTheSameSlot() {
        FastLoginCore<Object, Object, PlatformPlugin<Object>> core = newCore();
        AuthPlugin<Object> legacy = mock(AuthPlugin.class);
        core.setAuthPluginHook(legacy);
        assertEquals(RegistrationResult.ALREADY_SET, FastLoginProviderRegistry.register(mock(AuthPlugin.class)));
        assertSame(legacy, core.getAuthPluginHook());
    }

    @Test
    void concurrentRegistrationsAcceptExactlyOne() throws InterruptedException {
        newCore();
        int threadCount = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threadCount);
        List<RegistrationResult> results = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < threadCount; i++) {
            AuthPlugin<Object> hook = mock(AuthPlugin.class);
            new Thread(() -> {
                try {
                    start.await();
                    results.add(FastLoginProviderRegistry.register(hook));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }).start();
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(1, results.stream().filter(result -> result == RegistrationResult.ACCEPTED).count());
        assertEquals(threadCount - 1,
                results.stream().filter(result -> result == RegistrationResult.ALREADY_SET).count());
    }

    private FastLoginCore<Object, Object, PlatformPlugin<Object>> newCore() {
        return new FastLoginCore<>(plugin);
    }
}
