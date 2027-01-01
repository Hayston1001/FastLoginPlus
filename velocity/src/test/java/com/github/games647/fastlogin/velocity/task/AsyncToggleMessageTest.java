/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity.task;

import com.github.games647.craftapi.resolver.MojangResolver;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Reason;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.State;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;
import com.github.games647.fastlogin.velocity.FastLoginVelocity;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class AsyncToggleMessageTest {

    @Test
    void saveFailureReportsDatabaseErrorInsteadOfClaimingPremium() throws Exception {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginVelocity plugin = mock(FastLoginVelocity.class);
        SQLStorage storage = mock(SQLStorage.class);
        MojangResolver resolver = mock(MojangResolver.class);
        Player sender = mock(Player.class);
        StoredProfile profile = mock(StoredProfile.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.getResolver()).thenReturn(resolver);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("database-error", sender)).thenReturn("database error");
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(sender.getUsername()).thenReturn("TestUser");
        when(storage.findProfileByName("TestUser")).thenReturn(profile);
        when(profile.isOnlinemodePreferred()).thenReturn(false);
        when(resolver.findProfile("TestUser")).thenReturn(Optional.empty());
        when(storage.saveQuietly(profile)).thenReturn(false);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(storage).withNameLock(eq("TestUser"), any(Runnable.class));

        new AsyncToggleMessage(core, sender, "TestUser", true, true).run();

        verify(storage).saveQuietly(profile);
        verify(sender).sendMessage(argThat(component -> "database error".equals(
                LegacyComponentSerializer.legacyAmpersand().serialize(component))));
        verify(core, never()).getMessage("add-premium");
        verify(core, never()).getConfig();
        verify(plugin, never()).getProxy();
        verify(plugin, never()).getScheduler();
    }

    @Test
    void disableSaveFailureReportsDatabaseErrorWithoutKickOrEvent() throws Exception {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginVelocity plugin = mock(FastLoginVelocity.class);
        SQLStorage storage = mock(SQLStorage.class);
        Player sender = mock(Player.class);
        StoredProfile profile = mock(StoredProfile.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("database-error", sender)).thenReturn("database error");
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(sender.getUsername()).thenReturn("TestUser");
        when(storage.findProfileByName("TestUser")).thenReturn(profile);
        when(profile.isExistingPlayer()).thenReturn(true);
        when(profile.isOnlinemodePreferred()).thenReturn(false);
        when(profile.isSameNameCracked()).thenReturn(true);
        when(storage.saveQuietly(profile)).thenReturn(false);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(storage).withNameLock(eq("TestUser"), any(Runnable.class));

        new AsyncToggleMessage(core, sender, "TestUser", false, true).run();

        verify(storage).saveQuietly(profile);
        verify(sender).sendMessage(argThat(component -> "database error".equals(
                LegacyComponentSerializer.legacyAmpersand().serialize(component))));
        verify(core, never()).getMessage("remove-premium");
        verify(core, never()).getConfig();
        verify(plugin, never()).getProxy();
        verify(plugin, never()).getScheduler();
    }

    @Test
    void adminOtherResultIsAlsoSentToTheCarrier() {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginVelocity plugin = mock(FastLoginVelocity.class);
        ProxyServer proxy = mock(ProxyServer.class);
        ConsoleCommandSource console = mock(ConsoleCommandSource.class);
        SQLStorage storage = mock(SQLStorage.class);
        Player carrier = mock(Player.class);
        StoredProfile profile = mock(StoredProfile.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(plugin.getProxy()).thenReturn(proxy);
        when(proxy.getConsoleCommandSource()).thenReturn(console);
        when(core.isDebug()).thenReturn(false);
        when(core.usesClientLanguage()).thenReturn(true);
        when(core.getMessageFor("already-exists-other", carrier)).thenReturn("§alocalized");
        when(core.getMessage("already-exists-other")).thenReturn("already premium");
        when(carrier.getUsername()).thenReturn("Admin");
        when(carrier.getCurrentServer()).thenReturn(Optional.empty());
        when(storage.findProfileByName("Target")).thenReturn(profile);
        when(profile.isOnlinemodePreferred()).thenReturn(true);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(storage).withNameLock(eq("Target"), any(Runnable.class));

        new AsyncToggleMessage(core, carrier, "Target", true, false).run();

        verify(console).sendMessage(argThat(component -> "already premium".equals(
                LegacyComponentSerializer.legacyAmpersand().serialize(component))));
        verify(carrier).sendMessage(argThat(component -> "&alocalized".equals(
                LegacyComponentSerializer.legacyAmpersand().serialize(component))));
    }

    @Test
    void missingProfileIsNotFoundAndNotRecreated() {
        checkMissingProfile(true);
        checkMissingProfile(false);
    }

    private void checkMissingProfile(boolean self) {
        for (boolean toPremium : new boolean[]{true, false}) {
            FastLoginCore core = mock(FastLoginCore.class);
            FastLoginVelocity plugin = mock(FastLoginVelocity.class);
            SQLStorage storage = mock(SQLStorage.class);
            Player sender = mock(Player.class);

            when(core.getStorage()).thenReturn(storage);
            when(core.getPlugin()).thenReturn(plugin);
            when(core.isDebug()).thenReturn(false);
            when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
            when(sender.getUsername()).thenReturn(self ? "ghost" : "Admin");
            String key = self ? "not-premium" : "not-premium-other";
            when(core.getMessageFor(key, sender)).thenReturn(key);
            when(storage.findProfileByName("Ghost")).thenReturn(null);
            doAnswer(invocation -> {
                ((Runnable) invocation.getArgument(1)).run();
                return null;
            }).when(storage).withNameLock(eq("Ghost"), any(Runnable.class));

            AsyncToggleMessage task = new AsyncToggleMessage(core, sender, "Ghost", toPremium, true);
            Runnable completed = mock(Runnable.class);
            task.getResult().thenRun(completed);
            task.run();

            verify(completed).run();
            verify(plugin.getLog()).warn("Cannot toggle premium state for {}: player not found", "Ghost");
            verify(sender).sendMessage(argThat(component -> key.equals(
                    LegacyComponentSerializer.legacyAmpersand().serialize(component))));

            PremiumToggleResult result = task.getResult().join();
            assertEquals(State.FAILED, result.getState());
            assertEquals(Reason.NOT_FOUND, result.getReason());
            verify(storage, never()).saveQuietly(any(StoredProfile.class));
            verify(core, never()).getConfig();
            verify(plugin, never()).getProxy();
            verify(plugin, never()).getScheduler();
        }
    }

    @Test
    void databaseQueryFailureReportsStorageUnavailableWithoutSaving() {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginVelocity plugin = mock(FastLoginVelocity.class);
        SQLStorage storage = mock(SQLStorage.class);
        Player sender = mock(Player.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("database-error", sender)).thenReturn("database error");
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(sender.getUsername()).thenReturn("Ghost");
        when(storage.findProfileByName("Ghost"))
                .thenThrow(new StorageUnavailableException("down", null));
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(storage).withNameLock(eq("Ghost"), any(Runnable.class));

        AsyncToggleMessage task = new AsyncToggleMessage(core, sender, "Ghost", true, true);
        task.run();

        PremiumToggleResult result = task.getResult().join();
        assertEquals(State.FAILED, result.getState());
        assertEquals(Reason.STORAGE_UNAVAILABLE, result.getReason());
        verify(sender).sendMessage(argThat(component -> "database error".equals(
                LegacyComponentSerializer.legacyAmpersand().serialize(component))));
        verify(storage, never()).saveQuietly(any(StoredProfile.class));
        verify(core, never()).getConfig();
        verify(plugin, never()).getProxy();
        verify(plugin, never()).getScheduler();
    }
}
