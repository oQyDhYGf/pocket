package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec2Argument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;

/**
 * Finds the coordinates in a command block's command and rewrites them between relative ({@code ~})
 * and absolute form. A command block runs from the center of its block, so {@code ~} is that
 * center. Coordinates after {@code execute at}, {@code positioned}, {@code align} or {@code in}
 * (which scales the position to the other dimension) are measured from somewhere else and are left
 * alone, as are local {@code ^} coordinates.
 */
public final class CommandCoordinates {
    /**
     * Integer block positions round down; decimal positions keep the exact point, and read whole
     * x/z numbers as the block center; angles are plain numbers.
     */
    public enum Kind {
        BLOCK,
        POSITION,
        ANGLE
    }

    public enum Style {
        NONE,
        RELATIVE,
        ABSOLUTE,
        MIXED
    }

    /** One coordinate argument, such as {@code ~ ~1 ~}, by character range in the command. */
    public record Span(int start, int end, Kind kind) {}

    /** Execute modifiers that move the origin for everything after them. */
    private static final Set<String> MOVES_ORIGIN = Set.of("at", "positioned", "align", "in");

    private static final BigDecimal HALF = new BigDecimal("0.5");

    private CommandCoordinates() {}

    /** Coordinate arguments measured from the command block, in command order. */
    public static <S> List<Span> find(CommandDispatcher<S> dispatcher, String command, S source) {
        List<Span> spans = new ArrayList<>();
        // Command blocks accept an optional leading slash.
        int offset = command.startsWith("/") ? 1 : 0;
        String text = command.substring(offset);
        CommandContextBuilder<S> context;
        try {
            context = dispatcher.parse(text, source).getContext();
        } catch (RuntimeException exception) {
            return spans;
        }
        boolean anchored = true;
        for (; context != null && anchored; context = context.getChild()) {
            boolean moves = false;
            for (ParsedCommandNode<S> parsed : context.getNodes()) {
                if (parsed.getNode() instanceof LiteralCommandNode<S> literal) {
                    if (MOVES_ORIGIN.contains(literal.getLiteral())) moves = true;
                    continue;
                }
                if (!(parsed.getNode() instanceof ArgumentCommandNode<S, ?> argument)) continue;
                Kind kind = kind(argument);
                // Particle spread is a size, not a place, even though it is written like one.
                if (kind == null || "delta".equals(argument.getName())) continue;
                int start = parsed.getRange().getStart(), end = parsed.getRange().getEnd();
                if (start < end && end <= text.length())
                    spans.add(new Span(start + offset, end + offset, kind));
            }
            if (moves) anchored = false;
        }
        return spans;
    }

    private static Kind kind(ArgumentCommandNode<?, ?> node) {
        return switch (node.getType()) {
            case BlockPosArgument ignored -> Kind.BLOCK;
            case ColumnPosArgument ignored -> Kind.BLOCK;
            case Vec3Argument ignored -> Kind.POSITION;
            case Vec2Argument ignored -> Kind.POSITION;
            default -> null;
        };
    }

    /** Whether the command uses relative coordinates, absolute ones, both, or neither. */
    public static Style style(String command, List<Span> spans) {
        boolean relative = false, absolute = false;
        for (Span span : spans) {
            for (String token : tokens(command, span)) {
                if (token.startsWith("~")) relative = true;
                else if (!token.startsWith("^")) absolute = true;
            }
        }
        if (relative && absolute) return Style.MIXED;
        return relative ? Style.RELATIVE : absolute ? Style.ABSOLUTE : Style.NONE;
    }

    /** Rewrites every {@code ~} coordinate as the absolute value it has at this block. */
    public static String toAbsolute(String command, List<Span> spans, int x, int y, int z) {
        return rewrite(command, spans, new int[] {x, y, z}, true);
    }

    /** Rewrites every absolute coordinate as an offset from this block. */
    public static String toRelative(String command, List<Span> spans, int x, int y, int z) {
        return rewrite(command, spans, new int[] {x, y, z}, false);
    }

    private static String rewrite(String command, List<Span> spans, int[] block, boolean absolute) {
        StringBuilder out = new StringBuilder(command);
        // Replace from the end so earlier ranges keep their positions.
        for (int i = spans.size() - 1; i >= 0; i--) {
            Span span = spans.get(i);
            String[] tokens = tokens(command, span);
            int[] axes = tokens.length == 2 ? new int[] {0, 2} : new int[] {0, 1, 2};
            if (tokens.length != axes.length) continue;
            List<String> converted = new ArrayList<>();
            for (int t = 0; t < tokens.length; t++) {
                String token = tokens[t];
                int axis = axes[t];
                BigDecimal origin = BigDecimal.valueOf(block[axis]).add(HALF);
                converted.add(
                        absolute
                                ? absolute(token, span.kind(), axis, origin)
                                : relative(token, span.kind(), axis, origin));
            }
            out.replace(span.start(), span.end(), String.join(" ", converted));
        }
        return out.toString();
    }

    private static String[] tokens(String command, Span span) {
        return command.substring(span.start(), span.end()).split(" ", -1);
    }

    /**
     * A {@code ~} coordinate on {@code axis} (0 = x, 1 = y, 2 = z) as the absolute value it has
     * from {@code origin}; anything else, or text that is no number, stays as it is.
     */
    public static String absolute(String token, Kind kind, int axis, BigDecimal origin) {
        if (!token.startsWith("~")) return token;
        try {
            BigDecimal offset =
                    token.length() == 1 ? BigDecimal.ZERO : new BigDecimal(token.substring(1));
            return write(origin.add(offset), kind, axis);
        } catch (NumberFormatException exception) {
            return token;
        }
    }

    /**
     * An absolute coordinate on {@code axis} written so Minecraft reads it back as {@code value}:
     * block positions round down, and whole x/z positions keep a decimal point.
     */
    public static String write(BigDecimal value, Kind kind, int axis) {
        if (kind == Kind.BLOCK) return value.setScale(0, RoundingMode.FLOOR).toPlainString();
        String text = plain(value);
        // Whole x/z numbers would be moved to the block center; a decimal point keeps them.
        return centersWholeNumbers(kind, axis) && !text.contains(".") ? text + ".0" : text;
    }

    /**
     * An absolute coordinate on {@code axis} as an offset from {@code origin}; relative or local
     * coordinates, and text that is no number, stay as they are.
     */
    public static String relative(String token, Kind kind, int axis, BigDecimal origin) {
        if (token.startsWith("~") || token.startsWith("^")) return token;
        try {
            BigDecimal value = new BigDecimal(token);
            BigDecimal offset;
            if (kind == Kind.BLOCK) {
                offset = value.subtract(origin.setScale(0, RoundingMode.FLOOR));
            } else {
                // Whole x/z numbers mean the block center, as Minecraft reads them.
                if (centersWholeNumbers(kind, axis) && !token.contains("."))
                    value = value.add(HALF);
                offset = value.subtract(origin);
            }
            return offset.signum() == 0 ? "~" : "~" + plain(offset);
        } catch (NumberFormatException exception) {
            return token;
        }
    }

    private static boolean centersWholeNumbers(Kind kind, int axis) {
        return kind == Kind.POSITION && axis != 1;
    }

    private static String plain(BigDecimal value) {
        String text = value.stripTrailingZeros().toPlainString();
        return text.equals("-0") ? "0" : text;
    }
}
