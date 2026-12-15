/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionContext;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class CommandTestSupport {
    private CommandTestSupport() {
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static List<String> suggestions(CommandDispatcher<CommandSourceStack> dispatcher,
                                    String command, String input, CommandSourceStack source) throws Exception {
        ArgumentCommandNode<?, ?> player = (ArgumentCommandNode<?, ?>) dispatcher.getRoot()
                .getChild("flp").getChild(command).getChild("player");
        var permissions = source.permissions();
        var server = source.getServer();
        SuggestionContext suggestionContext = mock(SuggestionContext.class);
        when(suggestionContext.permissions()).thenReturn(permissions);
        when(suggestionContext.server()).thenReturn(server);
        CommandContext<SuggestionContext> context = mock(CommandContext.class);
        when(context.getSource()).thenReturn(suggestionContext);
        SuggestionsBuilder builder = new SuggestionsBuilder(input, input.lastIndexOf(' ') + 1);
        SuggestionProvider<SuggestionContext> provider =
                (SuggestionProvider<SuggestionContext>) player.getCustomSuggestions();
        return provider.getSuggestions(context, builder).get().getList().stream()
                .map(suggestion -> suggestion.getText()).toList();
    }
}
