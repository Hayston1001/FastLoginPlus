/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.mojang.brigadier.CommandDispatcher;

import net.minecraft.commands.CommandSourceStack;

import java.util.List;

final class CommandTestSupport {
    private CommandTestSupport() {
    }

    static List<String> suggestions(CommandDispatcher<CommandSourceStack> dispatcher,
                                    String command, String input, CommandSourceStack source) throws Exception {
        return dispatcher.getCompletionSuggestions(dispatcher.parse(input, source)).get().getList().stream()
                .map(suggestion -> suggestion.getText())
                .toList();
    }
}
