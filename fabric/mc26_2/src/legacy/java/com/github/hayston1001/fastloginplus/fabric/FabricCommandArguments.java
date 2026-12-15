/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.permissions.Permissions;

import java.util.Locale;

final class FabricCommandArguments {
    private FabricCommandArguments() {
    }

    static ArgumentType<String> word() {
        return StringArgumentType.word();
    }

    static SuggestionProvider<CommandSourceStack> adminPlayerSuggestions() {
        return (context, builder) -> {
            var source = context.getSource();
            if (source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
                String prefix = builder.getRemainingLowerCase();
                for (String name : source.getServer().getPlayerNames()) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.startsWith(prefix) || lower.contains("_" + prefix)) {
                        builder.suggest(name);
                    }
                }
            }
            return builder.buildFuture();
        };
    }
}
