/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.tree.ArgumentCommandNode;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.suggestions.CustomSuggestion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommandTreeTest {
    @Test
    void adminNamesAreSerializableSingleWords() throws Exception {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        FastLoginFabric.registerCommands(dispatcher, null);
        var root = dispatcher.getRoot().getChild("flp");
        for (String command : new String[]{"premium", "cracked", "delete"}) {
            var player = (ArgumentCommandNode<?, ?>) root.getChild(command).getChild("player");
            SerializableArgument.castOrThrow(player.getType());
            CustomSuggestion.castOrThrow(player.getCustomSuggestions());
            var input = new StringReader("Offline_Name extra");
            assertEquals("Offline_Name", player.getType().parse(input));
            assertEquals(" extra", input.getRemaining());
        }
    }
}
