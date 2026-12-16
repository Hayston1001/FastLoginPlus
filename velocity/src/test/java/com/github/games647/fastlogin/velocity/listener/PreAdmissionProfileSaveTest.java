/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity.listener;

import com.github.games647.fastlogin.core.scheduler.AsyncScheduler;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.github.games647.fastlogin.velocity.FastLoginVelocity;
import com.github.games647.fastlogin.velocity.VelocityLoginSession;
import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.md_5.bungee.config.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class PreAdmissionProfileSaveTest {

    private static final String NAME = "TestUser";
    private static final String FAIL_MESSAGE = "Your login state could not be saved.";

    private FastLoginVelocity plugin;
    private FastLoginCore core;
    private SQLStorage storage;
    private AsyncScheduler scheduler;
    private Logger logger;
    private Player player;
    private RegisteredServer server;
    private VelocityLoginSession session;
    private StoredProfile profile;
    private final Queue<Runnable> asyncTasks = new ArrayDeque<>();
    private final AtomicInteger saveAttempts = new AtomicInteger();
    private boolean[] saveResults = {true};

    @BeforeEach
    void setUp() {
        plugin = mock(FastLoginVelocity.class);
        core = mock(FastLoginCore.class);
        storage = mock(SQLStorage.class);
        scheduler = mock(AsyncScheduler.class);
        logger = mock(Logger.class);
        doReturn(plugin).when(core).getPlugin();
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getLog()).thenReturn(logger);
        when(plugin.getScheduler()).thenReturn(scheduler);
        when(plugin.getProxyId()).thenReturn(UUID.randomUUID());
        when(core.getStorage()).thenReturn(storage);
        when(core.getMessage("profile-save-failed")).thenReturn(FAIL_MESSAGE);
        Configuration config = new Configuration();
        config.set("autoLogin", true);
        config.set("auto-register-unknown", true);
        config.set("offline-whitelist", false);
        config.set("secondAttemptCracked", false);
        when(core.getConfig()).thenReturn(config);

        player = mock(Player.class);
        UUID uuid = UUID.randomUUID();
        when(player.getUsername()).thenReturn(NAME);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.isActive()).thenReturn(true);
        when(player.isOnlineMode()).thenReturn(true);
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 12345);
        when(player.getRemoteAddress()).thenReturn(address);

        profile = new StoredProfile(null, NAME, false, FloodgateState.FALSE, "127.0.0.1");
        session = new VelocityLoginSession(NAME, true, profile);
        session.setUuid(uuid);
        session.setIdentityDecision(IdentityClaim.Decision.PREMIUM_VERIFIED);
        ConcurrentHashMap<InetSocketAddress, VelocityLoginSession> sessions = new ConcurrentHashMap<>();
        sessions.put(address, session);
        when(plugin.getSession()).thenReturn(sessions);

        server = mock(RegisteredServer.class);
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
        when(scheduler.runAsyncDelayed(any(Runnable.class), any(Duration.class))).thenAnswer(invocation -> {
            asyncTasks.add(invocation.getArgument(0));
            return new CompletableFuture<Void>();
        });
    }

    @Test
    void allowsEntryOnlyAfterSaveSucceedsAndDoesNotSaveOrConfirmTwice() {
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, server, null);
        Continuation continuation = mock(Continuation.class);
        EventTask task = new ConnectListener(plugin, null).onServerPreConnect(event);
        assertNotNull(task);
        assertTrue(event.getResult().isAllowed());

        task.execute(continuation);
        verify(continuation, never()).resume();
        assertTrue(event.getResult().isAllowed());
        assertEquals(0, saveAttempts.get());

        asyncTasks.poll().run();
        verify(continuation).resume();
        assertTrue(event.getResult().isAllowed());
        verify(player, never()).disconnect(any(Component.class));
        verify(storage, times(1)).saveProfileLocked(eq(NAME), same(profile), any());
        assertTrue(session.isProfileSavedBeforeAdmission());

        ServerConnectedEvent connected = mock(ServerConnectedEvent.class);
        when(connected.getPlayer()).thenReturn(player);
        when(connected.getServer()).thenReturn(server);
        new ConnectListener(plugin, null).onServerConnected(connected);
        asyncTasks.poll().run();

        verify(plugin, times(1)).sendPluginMessage(eq(server), any());
        verify(storage, times(1)).saveProfileLocked(eq(NAME), same(profile), any());
        assertFalse(session.isProfileSavedBeforeAdmission());
    }

    @Test
    void firstSaveFailureRetriesOnceThenAllowsEntry() {
        saveResults = new boolean[]{false, true};
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, server, null);
        Continuation continuation = mock(Continuation.class);
        EventTask task = new ConnectListener(plugin, null).onServerPreConnect(event);
        task.execute(continuation);

        asyncTasks.poll().run();

        verify(continuation).resume();
        assertTrue(event.getResult().isAllowed());
        verify(player, never()).disconnect(any(Component.class));
        verify(storage, times(2)).saveProfileLocked(eq(NAME), same(profile), any());
        assertEquals(2, saveAttempts.get());
        assertTrue(session.isProfileSavedBeforeAdmission());
    }

    @Test
    void failedRetryDeniesAndDisconnectsBeforeEntry() {
        saveResults = new boolean[]{false, false};
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, server, null);
        Continuation continuation = mock(Continuation.class);
        EventTask task = new ConnectListener(plugin, null).onServerPreConnect(event);
        task.execute(continuation);

        asyncTasks.poll().run();

        verify(continuation, times(1)).resume();
        assertFalse(event.getResult().isAllowed());
        ArgumentCaptor<Component> message = ArgumentCaptor.forClass(Component.class);
        verify(player).disconnect(message.capture());
        assertEquals(LegacyComponentSerializer.legacyAmpersand().deserialize(FAIL_MESSAGE),
                message.getValue());
        verify(storage, times(2)).saveProfileLocked(eq(NAME), same(profile), any());
        assertFalse(session.isProfileSavedBeforeAdmission());
    }

    @Test
    void missingScheduledTaskDeniesAndResumesWithoutHanging() {
        when(scheduler.runAsync(any(Runnable.class))).thenReturn(CompletableFuture.completedFuture(null));
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, server, null);
        Continuation continuation = mock(Continuation.class);
        EventTask task = new ConnectListener(plugin, null).onServerPreConnect(event);

        task.execute(continuation);

        verify(continuation, times(1)).resume();
        assertFalse(event.getResult().isAllowed());
        verify(player).disconnect(any(Component.class));
        verify(storage, never()).saveProfileLocked(anyString(), any(StoredProfile.class), any());
    }
}
