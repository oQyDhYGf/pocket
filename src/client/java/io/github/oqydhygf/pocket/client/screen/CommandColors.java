package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.github.oqydhygf.pocket.client.command.CommandStructure;
import java.util.Arrays;
import net.minecraft.client.Minecraft;

/** Chat's argument colors for a command: each argument in turn, and red past the first error. */
final class CommandColors {
    static final int[] ARGUMENTS = {0xFF55FFFF, 0xFFFFFF55, 0xFF55FF55, 0xFFFF55FF, 0xFFFFAA00};
    static final int LITERAL = 0xFFE0E0E0;
    static final int UNPARSED = 0xFFFF5555;

    private CommandColors() {}

    static <S> int[] colors(CommandDispatcher<S> dispatcher, S source, String text) {
        int[] colors = new int[text.length()];
        Arrays.fill(colors, UNPARSED);
        if (text.isEmpty()) return colors;
        int offset = CommandStructure.leadingSlashes(dispatcher, text);
        String command = text.substring(offset);
        var parse = dispatcher.parse(command, source);
        int argument = 0;
        int parsedEnd = 0;
        for (CommandContextBuilder<S> context = parse.getContext();
                context != null;
                context = context.getChild()) {
            for (ParsedCommandNode<S> node : context.getNodes()) {
                int start = node.getRange().getStart() + offset;
                int end = Math.min(text.length(), node.getRange().getEnd() + offset);
                int color =
                        node.getNode() instanceof LiteralCommandNode
                                ? LITERAL
                                : ARGUMENTS[argument++ % ARGUMENTS.length];
                Arrays.fill(colors, Math.max(0, start), Math.max(start, end), color);
                parsedEnd = Math.max(parsedEnd, end);
            }
        }
        // Separating spaces between parsed parts are not errors.
        for (int i = 0; i < parsedEnd; i++) if (text.charAt(i) == ' ') colors[i] = LITERAL;
        Arrays.fill(colors, 0, offset, LITERAL);
        // Trailing spaces while typing the next part are not errors either.
        if (parse.getReader().getRemaining().isBlank())
            for (int i = parsedEnd; i < text.length(); i++) colors[i] = LITERAL;
        return colors;
    }

    /** Colors using the player's command tree, or plain text outside a world. */
    static int[] forClient(String text) {
        var player = Minecraft.getInstance().player;
        if (player == null) {
            int[] colors = new int[text.length()];
            Arrays.fill(colors, LITERAL);
            return colors;
        }
        return colors(
                player.connection.getCommands(), player.connection.getSuggestionsProvider(), text);
    }
}
