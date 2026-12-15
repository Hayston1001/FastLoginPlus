/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.permissions.Permissions;

import java.util.Locale;

final class FabricCommandArguments {
    private FabricCommandArguments() {
    }

    static ArgumentType<String> word() {
        // 26.4 requires a serializable wrapper when building the suggestion tree.
        return StringArgument.word();
    }

    static SuggestionProvider<CommandSourceStack> adminPlayerSuggestions() {
        // 26.4 rebuilds suggestions from a serializable tree with SuggestionContext as source.
        return SuggestionProviders.serverOnly((server, context, builder) -> {
            if (context.getSource().permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
                String prefix = builder.getRemainingLowerCase();
                for (String name : server.getPlayerNames()) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.startsWith(prefix) || lower.contains("_" + prefix)) {
                        builder.suggest(name);
                    }
                }
            }
            return builder.buildFuture();
        });
    }
}
