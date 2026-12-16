/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.listener;

import com.github.games647.fastlogin.bungee.BungeeLoginSession;
import com.github.games647.fastlogin.bungee.FastLoginBungee;
import com.github.games647.fastlogin.core.scheduler.AsyncScheduler;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import net.md_5.bungee.api.connection.PendingConnection;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.config.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class PreAdmissionProfileSaveTest {

    private static final String NAME = "TestUser";
    private static final String FAIL_MESSAGE = "Your login state could not be saved.";

    private FastLoginBungee plugin;
    private FastLoginCore core;
    private SQLStorage storage;
    private AsyncScheduler scheduler;
    private Logger logger;
    private PendingConnection connection;
    private BungeeLoginSession session;
    private StoredProfile profile;
    private final Queue<Runnable> asyncTasks = new ArrayDeque<>();
    private final AtomicInteger saveAttempts = new AtomicInteger();
    private boolean[] saveResults = {true};

    @BeforeEach
    void setUp() {
        plugin = mock(FastLoginBungee.class);
        core = mock(FastLoginCore.class);
        storage = mock(SQLStorage.class);
        scheduler = mock(AsyncScheduler.class);
        logger = mock(Logger.class);
        doReturn(plugin).when(core).getPlugin();
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getLog()).thenReturn(logger);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(core.getStorage()).thenReturn(storage);
        when(core.getMessage("profile-save-failed")).thenReturn(FAIL_MESSAGE);
        when(core.getConfig()).thenReturn(new Configuration());

        connection = mock(PendingConnection.class);
        UUID uuid = UUID.randomUUID();
        when(connection.getName()).thenReturn(NAME);
        when(connection.getUniqueId()).thenReturn(uuid);
        when(connection.isOnlineMode()).thenReturn(true);

        profile = new StoredProfile(null, NAME, false, FloodgateState.FALSE, "127.0.0.1");
        session = new BungeeLoginSession(NAME, true, profile);
        ConcurrentHashMap<PendingConnection, BungeeLoginSession> sessions = new ConcurrentHashMap<>();
        sessions.put(connection, session);
        when(plugin.getSession()).thenReturn(sessions);

        when(storage.saveProfileLocked(eq(NAME), same(profile), any())).thenAnswer(invocation -> {
            int attempt = saveAttempts.getAndIncrement();
            boolean succeeds = attempt < saveResults.length && saveResults[attempt];
            if (!succeeds) {
                return null;
            }
            java.util.function.Consumer<StoredProfile> changes = invocation.getArgument(2);
            changes.accept(profile);
            return profile;
        });
        when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
            asyncTasks.add(invocation.getArgument(0));
            return new CompletableFuture<Void>();
        });
    }

    @Test
    void allowsLoginOnlyAfterSaveSucceedsAndDoesNotSaveTwice() {
        AtomicBoolean done = new AtomicBoolean();
        LoginEvent event = new LoginEvent(connection, (result, error) -> done.set(true));

        new ConnectListener(plugin, null).onLogin(event);
        event.postCall();

        assertFalse(done.get(), "the login must stay paused until the profile save finishes");
        assertFalse(event.isCancelled());
        Runnable task = asyncTasks.poll();
        task.run();

        assertTrue(done.get());
        assertFalse(event.isCancelled());
        verify(storage, times(1)).saveProfileLocked(eq(NAME), same(profile), any());
        assertTrue(session.isProfileSavedBeforeAdmission());

        new ConnectListener(plugin, null).onLogin(event);
        verify(storage, times(1)).saveProfileLocked(eq(NAME), same(profile), any());
    }

    @Test
    void firstSaveFailureRetriesOnceThenAllowsLogin() {
        saveResults = new boolean[]{false, true};
        AtomicBoolean done = new AtomicBoolean();
        LoginEvent event = new LoginEvent(connection, (result, error) -> done.set(true));

        new ConnectListener(plugin, null).onLogin(event);
        event.postCall();
        asyncTasks.poll().run();

        assertTrue(done.get());
        assertFalse(event.isCancelled());
        verify(storage, times(2)).saveProfileLocked(eq(NAME), same(profile), any());
        assertTrue(session.isProfileSavedBeforeAdmission());
    }

    @Test
    void failedRetryCancelsLoginWithMessage() {
        saveResults = new boolean[]{false, false};
        AtomicBoolean done = new AtomicBoolean();
        LoginEvent event = new LoginEvent(connection, (result, error) -> done.set(true));

        new ConnectListener(plugin, null).onLogin(event);
        event.postCall();
        asyncTasks.poll().run();

        assertTrue(done.get());
        assertTrue(event.isCancelled());
        assertEquals(FAIL_MESSAGE, event.getReason().toPlainText());
        verify(storage, times(2)).saveProfileLocked(eq(NAME), same(profile), any());
        assertFalse(session.isProfileSavedBeforeAdmission());
    }

    @Test
    void missingScheduledTaskCancelsLoginAndCompletesIntent() {
        when(scheduler.runAsync(any(Runnable.class))).thenReturn(CompletableFuture.completedFuture(null));
        AtomicBoolean done = new AtomicBoolean();
        LoginEvent event = new LoginEvent(connection, (result, error) -> done.set(true));

        new ConnectListener(plugin, null).onLogin(event);
        event.postCall();

        assertTrue(done.get());
        assertTrue(event.isCancelled());
        assertEquals(FAIL_MESSAGE, event.getReason().toPlainText());
        assertFalse(session.isProfileSavedBeforeAdmission());
    }
}
