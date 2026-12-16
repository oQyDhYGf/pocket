package io.github.oqydhygf.pocket.client.command;

import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;
import static org.junit.jupiter.api.Assertions.*;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import io.github.oqydhygf.pocket.client.command.CommandCoordinates.Kind;
import io.github.oqydhygf.pocket.client.command.CommandCoordinates.Style;
import java.math.BigDecimal;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec2Argument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import org.junit.jupiter.api.Test;

class CommandCoordinatesTest {
    private static final Object SOURCE = new Object();
    // The command block sits at 100 64 -20, so it runs from 100.5 64.5 -19.5.
    private static final int X = 100, Y = 64, Z = -20;

    private static ArgumentType<String> word() {
        return reader -> {
            int start = reader.getCursor();
            while (reader.canRead() && reader.peek() != ' ') reader.skip();
            return reader.getString().substring(start, reader.getCursor());
        };
    }

    private static CommandDispatcher<Object> dispatcher() {
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        dispatcher.register(
                literal("setblock")
                        .then(
                                argument("pos", BlockPosArgument.blockPos())
                                        .then(argument("block", word()).executes(c -> 1))));
        dispatcher.register(
                literal("fill")
                        .then(
                                argument("from", BlockPosArgument.blockPos())
                                        .then(
                                                argument("to", BlockPosArgument.blockPos())
                                                        .then(
                                                                argument("block", word())
                                                                        .executes(c -> 1)))));
        dispatcher.register(
                literal("summon")
                        .then(
                                argument("entity", word())
                                        .then(
                                                argument("pos", Vec3Argument.vec3())
                                                        .executes(c -> 1))));
        dispatcher.register(
                literal("spreadplayers")
                        .then(argument("center", Vec2Argument.vec2()).executes(c -> 1)));
        dispatcher.register(
                literal("particle")
                        .then(
                                argument("name", word())
                                        .then(
                                                argument("pos", Vec3Argument.vec3())
                                                        .then(
                                                                argument(
                                                                                "delta",
                                                                                Vec3Argument.vec3(
                                                                                        false))
                                                                        .executes(c -> 1)))));
        var execute = dispatcher.register(literal("execute"));
        dispatcher.register(
                literal("execute")
                        .then(literal("run").redirect(dispatcher.getRoot()))
                        .then(literal("as").then(argument("targets", word()).redirect(execute)))
                        .then(literal("at").then(argument("targets", word()).redirect(execute)))
                        .then(literal("in").then(argument("dimension", word()).redirect(execute)))
                        .then(
                                literal("positioned")
                                        .then(
                                                argument("pos", Vec3Argument.vec3())
                                                        .redirect(execute))));
        return dispatcher;
    }

    private static Style style(String command) {
        return CommandCoordinates.style(
                command, CommandCoordinates.find(dispatcher(), command, SOURCE));
    }

    private static String absolute(String command) {
        return CommandCoordinates.toAbsolute(
                command, CommandCoordinates.find(dispatcher(), command, SOURCE), X, Y, Z);
    }

    private static String relative(String command) {
        return CommandCoordinates.toRelative(
                command, CommandCoordinates.find(dispatcher(), command, SOURCE), X, Y, Z);
    }

    @Test
    void detectsTheCoordinateStyle() {
        assertEquals(Style.RELATIVE, style("setblock ~ ~1 ~ stone"));
        assertEquals(Style.ABSOLUTE, style("setblock 1 2 3 stone"));
        assertEquals(Style.MIXED, style("fill ~ ~ ~ 10 70 10 stone"));
        assertEquals(Style.NONE, style("setblock ^ ^1 ^ stone"));
        assertEquals(Style.NONE, style("say ~ ~ ~"));
        assertEquals(Style.RELATIVE, style("/setblock ~ ~ ~ stone"));
    }

    @Test
    void blockPositionsUseTheCommandBlockItself() {
        assertEquals("setblock 100 65 -20 stone", absolute("setblock ~ ~1 ~ stone"));
        assertEquals("setblock ~ ~1 ~ stone", relative("setblock 100 65 -20 stone"));
        assertEquals("fill 95 64 -25 105 70 -15 air", absolute("fill ~-5 ~ ~-5 ~5 ~6 ~5 air"));
        assertEquals("fill ~-5 ~ ~-5 ~5 ~6 ~5 air", relative("fill 95 64 -25 105 70 -15 air"));
        // Fractions round down from the block center, as the game does.
        assertEquals("setblock 101 64 -20 stone", absolute("setblock ~0.6 ~ ~ stone"));
        assertEquals("/setblock 100 64 -20 stone", absolute("/setblock ~ ~ ~ stone"));
    }

    @Test
    void positionsKeepTheExactPoint() {
        assertEquals("summon zombie 100.5 65.5 -19.5", absolute("summon zombie ~ ~1 ~"));
        assertEquals("summon zombie ~ ~1 ~", relative("summon zombie 100.5 65.5 -19.5"));
        // Whole x/z numbers mean the block center, so they become the same offset.
        assertEquals("summon zombie ~ ~0.5 ~", relative("summon zombie 100 65 -20"));
        assertEquals("summon zombie 101.0 64.5 -19.0", absolute("summon zombie ~0.5 ~ ~0.5"));
        assertEquals("summon zombie ~0.5 ~ ~0.5", relative("summon zombie 101.0 64.5 -19.0"));
        assertEquals("spreadplayers 110.5 -9.5", absolute("spreadplayers ~10 ~10"));
        assertEquals("spreadplayers ~10 ~10", relative("spreadplayers 110.5 -9.5"));
    }

    @Test
    void writesPointsTheWayTheGameReadsThem() {
        // A player standing on whole x/z coordinates is not at the block center.
        assertEquals("5.0", CommandCoordinates.write(new BigDecimal("5.00"), Kind.POSITION, 0));
        assertEquals("-3.0", CommandCoordinates.write(new BigDecimal("-3"), Kind.POSITION, 2));
        assertEquals("64", CommandCoordinates.write(new BigDecimal("64.00"), Kind.POSITION, 1));
        assertEquals("5.25", CommandCoordinates.write(new BigDecimal("5.25"), Kind.POSITION, 0));
        assertEquals("-4", CommandCoordinates.write(new BigDecimal("-3.5"), Kind.BLOCK, 0));
        assertEquals("90", CommandCoordinates.write(new BigDecimal("90.0"), Kind.ANGLE, 0));
    }

    @Test
    void leavesOtherOriginsAndSizesAlone() {
        assertEquals(
                "execute as @p at @s run setblock ~ ~ ~ stone",
                absolute("execute as @p at @s run setblock ~ ~ ~ stone"));
        assertEquals(Style.NONE, style("execute at @p run setblock ~ ~ ~ stone"));
        assertEquals(
                "execute positioned 100.5 66.5 -19.5 run setblock ~ ~ ~ stone",
                absolute("execute positioned ~ ~2 ~ run setblock ~ ~ ~ stone"));
        assertEquals(
                "execute as @a run setblock 100 64 -20 stone",
                absolute("execute as @a run setblock ~ ~ ~ stone"));
        assertEquals(
                "particle flame 100.5 65.5 -19.5 0 0 0", absolute("particle flame ~ ~1 ~ 0 0 0"));
        assertEquals("setblock ^ ^1 ^ stone", absolute("setblock ^ ^1 ^ stone"));
    }

    @Test
    void executeInScalesTheOriginSoLaterCoordinatesStay() {
        // execute in moves the source into another dimension, scaling x and z by its coordinate
        // scale, so coordinates after it are no longer measured from the command block.
        assertEquals(Style.NONE, style("execute in minecraft:the_nether run setblock ~ ~ ~ stone"));
        assertEquals(
                "execute in minecraft:the_nether run summon zombie ~ ~1 ~",
                absolute("execute in minecraft:the_nether run summon zombie ~ ~1 ~"));
        assertEquals(
                "execute in minecraft:the_nether run setblock 100 64 -20 stone",
                relative("execute in minecraft:the_nether run setblock 100 64 -20 stone"));
        assertEquals(
                "execute as @a in minecraft:overworld run setblock ~ ~ ~ stone",
                absolute("execute as @a in minecraft:overworld run setblock ~ ~ ~ stone"));
        // Coordinates before it still belong to the command block.
        assertEquals(
                "execute positioned 100.5 66.5 -19.5 in minecraft:the_nether run setblock ~ ~ ~"
                        + " stone",
                absolute(
                        "execute positioned ~ ~2 ~ in minecraft:the_nether run setblock ~ ~ ~"
                                + " stone"));
    }

    @Test
    void roundTripsMixedCommands() {
        String command = "fill ~-2 60 ~ 10 ~3 -18 stone";
        String converted = absolute(command);
        assertEquals("fill 98 60 -20 10 67 -18 stone", converted);
        assertEquals("fill ~-2 ~-4 ~ ~-90 ~3 ~2 stone", relative(converted));
    }
}
