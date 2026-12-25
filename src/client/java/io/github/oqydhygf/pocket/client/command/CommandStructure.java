package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A command split into the literals and arguments Brigadier recognized, with what may follow.
 * Positions refer to the command without its leading slash, so every edit is a text replacement.
 */
public final class CommandStructure<S> {
    /** A recognized literal or argument; {@code parent} lists the alternatives at this point. */
    public record Part<S>(
            int index,
            CommandNode<S> node,
            CommandNode<S> parent,
            int start,
            int end,
            String text) {
        public boolean literal() {
            return node instanceof LiteralCommandNode;
        }

        public String name() {
            return node.getName();
        }

        /** Stable across edits that keep the same command shape. */
        public String key() {
            return index + ":" + node.getName();
        }
    }

    private final String command;
    private final List<Part<S>> parts;
    private final int parsedEnd;
    private final CommandSyntaxException error;
    private final boolean executable;
    private final CommandNode<S> continuation;

    private CommandStructure(CommandDispatcher<S> dispatcher, String command, S source) {
        this.command = command;
        String trimmed = command.stripTrailing();
        ParseResults<S> parse = dispatcher.parse(new StringReader(trimmed), source);
        List<Part<S>> found = new ArrayList<>();
        CommandContextBuilder<S> context = parse.getContext();
        CommandContextBuilder<S> last = context;
        while (context != null) {
            CommandNode<S> parent = context.getRootNode();
            for (ParsedCommandNode<S> node : context.getNodes()) {
                var range = node.getRange();
                found.add(
                        new Part<>(
                                found.size(),
                                node.getNode(),
                                parent,
                                range.getStart(),
                                range.getEnd(),
                                range.get(trimmed)));
                parent = node.getNode();
            }
            last = context;
            context = context.getChild();
        }
        parts = List.copyOf(found);
        parsedEnd = parse.getReader().getCursor();
        boolean complete = !parse.getReader().canRead();
        error = complete ? null : parseError(parse);
        executable = complete && last.getCommand() != null;
        if (!complete) continuation = null;
        else if (parts.isEmpty()) continuation = last.getRootNode();
        else {
            CommandNode<S> node = parts.getLast().node();
            continuation = node.getRedirect() != null ? node.getRedirect() : node;
        }
    }

    public static <S> CommandStructure<S> parse(
            CommandDispatcher<S> dispatcher, String command, S source) {
        return new CommandStructure<>(dispatcher, command, source);
    }

    /** Mirrors vanilla's chat error selection for unparsed input. */
    private static <S> CommandSyntaxException parseError(ParseResults<S> parse) {
        if (parse.getExceptions().size() == 1)
            return parse.getExceptions().values().iterator().next();
        return parse.getContext().getRange().isEmpty()
                ? CommandSyntaxException.BUILT_IN_EXCEPTIONS
                        .dispatcherUnknownCommand()
                        .createWithContext(parse.getReader())
                : CommandSyntaxException.BUILT_IN_EXCEPTIONS
                        .dispatcherUnknownArgument()
                        .createWithContext(parse.getReader());
    }

    public List<Part<S>> parts() {
        return parts;
    }

    public Part<S> part(String key) {
        return parts.stream().filter(part -> part.key().equals(key)).findFirst().orElse(null);
    }

    /** Text Brigadier could not read, starting at the first unrecognized character. */
    public String remainder() {
        return command.stripTrailing().substring(parsedEnd).strip();
    }

    public int remainderStart() {
        String trimmed = command.stripTrailing();
        int start = parsedEnd;
        while (start < trimmed.length() && trimmed.charAt(start) == ' ') start++;
        return start;
    }

    /** The syntax error for unread text; null when everything was recognized. */
    public CommandSyntaxException error() {
        return error;
    }

    public boolean empty() {
        return command.isBlank();
    }

    /** Everything was recognized and the last node can run. */
    public boolean executable() {
        return executable;
    }

    /** What may come next; empty when the text contains an error. */
    public List<CommandNode<S>> next(S source) {
        if (continuation == null) return List.of();
        return continuation.getChildren().stream().filter(node -> node.canUse(source)).toList();
    }

    /** Usage of each child after the last recognized part, such as {@code <targets> <item>}. */
    public Map<CommandNode<S>, String> usage(CommandDispatcher<S> dispatcher, S source) {
        return continuation == null ? Map.of() : dispatcher.getSmartUsage(continuation, source);
    }

    /** Literal alternatives for a part, such as other subcommands at the same position. */
    public static <S> List<String> literalSiblings(Part<S> part, S source) {
        return part.parent().getChildren().stream()
                .filter(LiteralCommandNode.class::isInstance)
                .filter(node -> node.canUse(source))
                .map(CommandNode::getName)
                .toList();
    }

    /** Appends a value with exactly one separating space. */
    public static String append(String command, String value) {
        String trimmed = command.stripTrailing();
        return trimmed.isEmpty() ? value : trimmed + " " + value;
    }

    /** Removes a leading slash and surrounding blank space from pasted or typed text. */
    public static String normalize(CommandDispatcher<?> dispatcher, String text) {
        text = text.strip();
        return text.substring(leadingSlashes(dispatcher, text))
                .stripLeading()
                .replace('\n', ' ')
                .replace('\r', ' ');
    }

    /**
     * How many slashes at the start of the text are not part of a command's name. Some servers have
     * names with a slash of their own, such as WorldEdit's {@code /set}, typed as {@code //set}.
     */
    public static int leadingSlashes(CommandDispatcher<?> dispatcher, String text) {
        int slashes = 0;
        while (text.startsWith("/", slashes)) {
            int end = text.indexOf(' ', slashes);
            String name = text.substring(slashes, end < 0 ? text.length() : end);
            if (dispatcher.getRoot().getChildren().stream()
                    .anyMatch(node -> node.getName().startsWith(name))) break;
            slashes++;
        }
        return slashes;
    }
}
