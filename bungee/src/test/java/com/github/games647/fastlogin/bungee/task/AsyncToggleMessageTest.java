/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.task;

import com.github.games647.craftapi.resolver.MojangResolver;
import com.github.games647.fastlogin.bungee.FastLoginBungee;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Reason;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.State;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class AsyncToggleMessageTest {

    @Test
    void saveFailureReportsDatabaseErrorInsteadOfClaimingPremium() throws Exception {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginBungee plugin = mock(FastLoginBungee.class);
        SQLStorage storage = mock(SQLStorage.class);
        MojangResolver resolver = mock(MojangResolver.class);
        ProxiedPlayer sender = mock(ProxiedPlayer.class);
        StoredProfile profile = mock(StoredProfile.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.getResolver()).thenReturn(resolver);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("database-error", sender)).thenReturn("database error");
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(sender.getName()).thenReturn("TestUser");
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
        ArgumentCaptor<BaseComponent[]> message = ArgumentCaptor.forClass(BaseComponent[].class);
        verify(sender).sendMessage(message.capture());
        assertEquals("database error", BaseComponent.toPlainText(message.getValue()));
        verify(core, never()).getMessage("add-premium");
        verify(core, never()).getConfig();
        verify(plugin, never()).getProxy();
        verify(plugin, never()).getScheduler();
    }

    @Test
    void disableSaveFailureReportsDatabaseErrorWithoutKickOrEvent() throws Exception {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginBungee plugin = mock(FastLoginBungee.class);
        SQLStorage storage = mock(SQLStorage.class);
        ProxiedPlayer sender = mock(ProxiedPlayer.class);
        StoredProfile profile = mock(StoredProfile.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("database-error", sender)).thenReturn("database error");
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(sender.getName()).thenReturn("TestUser");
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
        ArgumentCaptor<BaseComponent[]> message = ArgumentCaptor.forClass(BaseComponent[].class);
        verify(sender).sendMessage(message.capture());
        assertEquals("database error", BaseComponent.toPlainText(message.getValue()));
        verify(core, never()).getMessage("remove-premium");
        verify(core, never()).getConfig();
        verify(plugin, never()).getProxy();
        verify(plugin, never()).getScheduler();
    }

    @Test
    void adminOtherResultIsAlsoSentToTheCarrier() {
        FastLoginCore core = mock(FastLoginCore.class);
        FastLoginBungee plugin = mock(FastLoginBungee.class);
        SQLStorage storage = mock(SQLStorage.class);
        ProxiedPlayer carrier = mock(ProxiedPlayer.class);
        StoredProfile profile = mock(StoredProfile.class);
        CommandSender console = mock(CommandSender.class);
        ProxyServer proxy = mock(ProxyServer.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("already-exists-other", carrier)).thenReturn("localized");
        when(core.getMessage("already-exists-other")).thenReturn("already premium");
        when(carrier.getName()).thenReturn("Admin");
        when(storage.findProfileByName("Target")).thenReturn(profile);
        when(profile.isOnlinemodePreferred()).thenReturn(true);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(storage).withNameLock(eq("Target"), any(Runnable.class));

        try (MockedStatic<ProxyServer> globals = mockStatic(ProxyServer.class)) {
            globals.when(ProxyServer::getInstance).thenReturn(proxy);
            when(proxy.getConsole()).thenReturn(console);

            new AsyncToggleMessage(core, carrier, "Target", true, false).run();

            ArgumentCaptor<BaseComponent[]> consoleMessage = ArgumentCaptor.forClass(BaseComponent[].class);
            verify(console).sendMessage(consoleMessage.capture());
            assertEquals("already premium", BaseComponent.toPlainText(consoleMessage.getValue()));

            ArgumentCaptor<BaseComponent[]> carrierMessage = ArgumentCaptor.forClass(BaseComponent[].class);
            verify(carrier).sendMessage(carrierMessage.capture());
            assertEquals("localized", BaseComponent.toPlainText(carrierMessage.getValue()));
        }
    }

    @Test
    void missingProfileIsNotFoundAndNotRecreated() {
        checkMissingProfile(true);
        checkMissingProfile(false);
    }

    private void checkMissingProfile(boolean self) {
        for (boolean toPremium : new boolean[]{true, false}) {
            FastLoginCore core = mock(FastLoginCore.class);
            FastLoginBungee plugin = mock(FastLoginBungee.class);
            SQLStorage storage = mock(SQLStorage.class);
            ProxiedPlayer sender = mock(ProxiedPlayer.class);

            when(core.getStorage()).thenReturn(storage);
            when(core.getPlugin()).thenReturn(plugin);
            when(core.isDebug()).thenReturn(false);
            when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
            when(sender.getName()).thenReturn(self ? "ghost" : "Admin");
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
            ArgumentCaptor<BaseComponent[]> message = ArgumentCaptor.forClass(BaseComponent[].class);
            verify(sender).sendMessage(message.capture());
            assertEquals(key, BaseComponent.toPlainText(message.getValue()));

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
        FastLoginBungee plugin = mock(FastLoginBungee.class);
        SQLStorage storage = mock(SQLStorage.class);
        ProxiedPlayer sender = mock(ProxiedPlayer.class);

        when(core.getStorage()).thenReturn(storage);
        when(core.getPlugin()).thenReturn(plugin);
        when(core.isDebug()).thenReturn(false);
        when(core.getMessageFor("database-error", sender)).thenReturn("database error");
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(sender.getName()).thenReturn("Ghost");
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
        ArgumentCaptor<BaseComponent[]> message = ArgumentCaptor.forClass(BaseComponent[].class);
        verify(sender).sendMessage(message.capture());
        assertEquals("database error", BaseComponent.toPlainText(message.getValue()));
        verify(storage, never()).saveQuietly(any(StoredProfile.class));
        verify(core, never()).getConfig();
        verify(plugin, never()).getProxy();
        verify(plugin, never()).getScheduler();
    }
}
