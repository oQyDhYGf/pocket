package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;

/**
 * One argument being edited inside a full command. Values are always checked in place, so errors
 * match what chat reports, including constraints such as "only one entity".
 */
public final class CommandSlot {
    private final CommandDispatcher<ClientSuggestionProvider> dispatcher;
    private final ClientSuggestionProvider source;
    private final String before;
    private final String after;
    private final String name;
    private final String value;
    private final ArgumentType<?> type;

    private CommandSlot(
            CommandDispatcher<ClientSuggestionProvider> dispatcher,
            ClientSuggestionProvider source,
            String before,
            String after,
            String name,
            String value,
            ArgumentType<?> type) {
        this.dispatcher = dispatcher;
        this.source = source;
        this.before = before;
        this.after = after;
        this.name = name;
        this.value = value;
        this.type = type;
    }

    /** Edits an argument that is already in the command. */
    public static CommandSlot existing(
            CommandDispatcher<ClientSuggestionProvider> dispatcher,
            ClientSuggestionProvider source,
            String command,
            CommandStructure.Part<ClientSuggestionProvider> part) {
        ArgumentType<?> type =
                part.node() instanceof ArgumentCommandNode<?, ?> argument
                        ? argument.getType()
                        : null;
        return new CommandSlot(
                dispatcher,
                source,
                command.substring(0, part.start()),
                command.substring(part.end()),
                part.name(),
                part.text(),
                type);
    }

    /** Adds the next argument at the end of the command. */
    public static CommandSlot appended(
            CommandDispatcher<ClientSuggestionProvider> dispatcher,
            ClientSuggestionProvider source,
            String command,
            ArgumentCommandNode<ClientSuggestionProvider, ?> node) {
        String trimmed = command.stripTrailing();
        return new CommandSlot(
                dispatcher,
                source,
                trimmed.isEmpty() ? "" : trimmed + " ",
                "",
                node.getName(),
                "",
                node.getType());
    }

    public String name() {
        return name;
    }

    /** The value currently in the command, or empty when it is being added. */
    public String value() {
        return value;
    }

    public ArgumentType<?> type() {
        return type;
    }

    public String apply(String replacement) {
        return before + replacement + after;
    }

    /** Null when the value is accepted at this position, otherwise the reason it is not. */
    public Component check(String candidate) {
        if (candidate.isBlank()) return UiText.component("Enter a value for %s.", name);
        var structure = CommandStructure.parse(dispatcher, apply(candidate), source);
        int start = before.length(), end = start + candidate.length();
        for (var part : structure.parts())
            if (!part.literal() && part.start() == start && part.end() == end) return null;
        CommandSyntaxException error = structure.error();
        // Positions refer to the whole command, which the value editors do not show.
        if (error != null && structure.remainderStart() <= end)
            return ComponentUtils.fromMessage(error.getRawMessage());
        return UiText.component("This is not a complete value for %s.", name);
    }

    /** Suggestions Minecraft offers for this argument, including ones the server provides. */
    public CompletableFuture<Suggestions> suggestions() {
        return dispatcher.getCompletionSuggestions(
                dispatcher.parse(before, source), before.length());
    }

    /** The message vanilla chat shows for a syntax error. */
    public static Component describe(CommandSyntaxException exception) {
        Component message = ComponentUtils.fromMessage(exception.getRawMessage());
        String context = exception.getContext();
        return context == null
                ? message
                : Component.translatable(
                        "command.context.parse_error", message, exception.getCursor(), context);
    }
}
