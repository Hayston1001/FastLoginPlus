/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.command;

import com.github.games647.fastlogin.bukkit.FastLoginBukkit;
import com.github.games647.fastlogin.core.message.ChangePremiumMessage;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToggleCommandTest {

    private final FastLoginBukkit plugin = mock(FastLoginBukkit.class, RETURNS_DEEP_STUBS);
    private final Player sender = mock(Player.class);

    @Test
    void selfPremiumLeavesBothPromptsToProxy() {
        forward(new PremiumCommand(plugin), "premium", "Alex", true);
        verify(plugin.getCore(), never()).sendLocaleMessage("wait-on-proxy", sender);
        verify(plugin.getCore(), never()).sendLocaleMessage("premium-warning", sender);
        verify(plugin.getCore(), never()).getPendingConfirms();
    }

    @Test
    void otherPremiumKeepsWaitHint() {
        forward(new PremiumCommand(plugin), "premium.other", "Steve", true, "Steve");
        verify(plugin.getCore()).sendLocaleMessage("wait-on-proxy", sender);
    }

    @Test
    void crackedKeepsWaitHint() {
        forward(new CrackedCommand(plugin), "cracked", "Alex", false);
        verify(plugin.getCore()).sendLocaleMessage("wait-on-proxy", sender);
    }

    private void forward(ToggleCommand command, String permission, String target, boolean activate, String... args) {
        when(plugin.getBungeeManager().isEnabled()).thenReturn(true);
        when(sender.getName()).thenReturn("Alex");
        when(sender.hasPermission("fastloginplus.bukkit.command." + permission)).thenReturn(true);
        command.onCommand(sender, mock(Command.class), "flp", args);

        ArgumentCaptor<ChangePremiumMessage> message = ArgumentCaptor.forClass(ChangePremiumMessage.class);
        verify(plugin.getBungeeManager()).sendPluginMessage(eq(sender), message.capture());
        assertEquals(target, message.getValue().getPlayerName());
        assertEquals(activate, message.getValue().shouldEnable());
        assertTrue(message.getValue().isSourceInvoker());
    }
}
