package io.github.oqydhygf.pocket.client.command;

import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;
import static org.junit.jupiter.api.Assertions.*;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.CommandNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class CommandStructureTest {
    private static final Object SOURCE = new Object();

    /** Reads up to the next space, like selectors and resource IDs do in real commands. */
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
                literal("give")
                        .then(
                                argument("targets", word())
                                        .then(
                                                argument("item", word())
                                                        .executes(context -> 1)
                                                        .then(
                                                                argument("count", integer(1))
                                                                        .executes(context -> 1)))));
        dispatcher.register(
                literal("effect")
                        .then(literal("clear").executes(context -> 1))
                        .then(
                                literal("give")
                                        .then(
                                                argument("targets", word())
                                                        .then(
                                                                argument("effect", word())
                                                                        .executes(context -> 1)))));
        dispatcher.register(
                literal("say").then(argument("message", greedyString()).executes(c -> 1)));
        var execute = dispatcher.register(literal("execute"));
        dispatcher.register(
                literal("execute")
                        .then(literal("run").redirect(dispatcher.getRoot()))
                        .then(literal("as").then(argument("targets", word()).redirect(execute))));
        return dispatcher;
    }

    private static List<String> names(List<CommandNode<Object>> nodes) {
        return nodes.stream().map(CommandNode::getName).toList();
    }

    @Test
    void recognizedPartsKeepTheirExactRanges() {
        var structure = CommandStructure.parse(dispatcher(), "give @p diamond_sword 3", SOURCE);
        var parts = structure.parts();
        assertEquals(
                List.of("give", "targets", "item", "count"),
                parts.stream().map(CommandStructure.Part::name).toList());
        assertEquals("@p", parts.get(1).text());
        assertEquals(8, parts.get(2).start());
        assertEquals(21, parts.get(2).end());
        assertTrue(parts.getFirst().literal());
        assertFalse(parts.get(1).literal());
        assertTrue(structure.executable());
        assertNull(structure.error());
        assertTrue(structure.next(SOURCE).isEmpty());
    }

    @Test
    void incompleteCommandsOfferTheNextArgument() {
        var structure = CommandStructure.parse(dispatcher(), "give @p ", SOURCE);
        assertFalse(structure.executable());
        assertNull(structure.error(), "Trailing spaces are not errors");
        assertEquals(List.of("item"), names(structure.next(SOURCE)));
        assertEquals("give @p diamond", CommandStructure.append("give @p ", "diamond"));
        assertEquals(
                "<item> [<count>]",
                structure.usage(dispatcher(), SOURCE).values().iterator().next());
    }

    @Test
    void optionalArgumentsFollowAnExecutableCommand() {
        var structure = CommandStructure.parse(dispatcher(), "give @p stone", SOURCE);
        assertTrue(structure.executable());
        assertEquals(List.of("count"), names(structure.next(SOURCE)));
    }

    @Test
    void emptyCommandsListEveryRootCommand() {
        var structure = CommandStructure.parse(dispatcher(), "", SOURCE);
        assertTrue(structure.empty());
        assertEquals(List.of("give", "effect", "say", "execute"), names(structure.next(SOURCE)));
    }

    @Test
    void errorsKeepTheRecognizedPrefixAndTheUnreadText() {
        var structure = CommandStructure.parse(dispatcher(), "give @p stone many", SOURCE);
        assertEquals(3, structure.parts().size());
        assertEquals("many", structure.remainder());
        assertEquals(14, structure.remainderStart());
        assertNotNull(structure.error());
        assertTrue(structure.next(SOURCE).isEmpty());
        var unknown = CommandStructure.parse(dispatcher(), "gve @p", SOURCE);
        assertTrue(unknown.parts().isEmpty());
        assertEquals("gve @p", unknown.remainder());
        assertNotNull(unknown.error());
    }

    @Test
    void literalAlternativesComeFromTheParentNode() {
        var structure = CommandStructure.parse(dispatcher(), "effect give @s speed", SOURCE);
        var part = structure.parts().get(1);
        assertEquals("give", part.name());
        assertEquals(List.of("clear", "give"), CommandStructure.literalSiblings(part, SOURCE));
        assertEquals(
                List.of("give", "effect", "say", "execute"),
                CommandStructure.literalSiblings(structure.parts().getFirst(), SOURCE));
    }

    @Test
    void redirectsContinueThroughNestedCommands() {
        var structure =
                CommandStructure.parse(dispatcher(), "execute as @e run give @p stone", SOURCE);
        assertEquals(
                List.of("execute", "as", "targets", "run", "give", "targets", "item"),
                structure.parts().stream().map(CommandStructure.Part::name).toList());
        assertEquals("execute", structure.parts().get(3).parent().getName());
        assertTrue(structure.executable());
        assertEquals("@p", structure.parts().get(5).text());

        var redirected = CommandStructure.parse(dispatcher(), "execute as @e", SOURCE);
        assertFalse(redirected.executable());
        assertEquals(List.of("run", "as"), names(redirected.next(SOURCE)));
    }

    @Test
    void greedyArgumentsAndKeysAreStable() {
        var structure = CommandStructure.parse(dispatcher(), "say hello there", SOURCE);
        assertEquals("hello there", structure.parts().get(1).text());
        assertEquals("1:message", structure.parts().get(1).key());
        assertSame(structure.parts().get(1), structure.part("1:message"));
    }

    @Test
    void normalizationRemovesSlashesAndLineBreaks() {
        var dispatcher = dispatcher();
        assertEquals("give @p stone", CommandStructure.normalize(dispatcher, "  /give @p stone\n"));
        assertEquals("say a b", CommandStructure.normalize(dispatcher, "//say a\nb"));
        assertEquals("give @p stone", CommandStructure.normalize(dispatcher, "/ give @p stone"));
    }

    @Test
    void slashesThatBelongToACommandsNameStay() {
        var dispatcher = dispatcher();
        dispatcher.register(literal("/set"));
        assertEquals("/set stone", CommandStructure.normalize(dispatcher, "//set stone"));
        assertEquals("/set stone", CommandStructure.normalize(dispatcher, "/set stone"));
        assertEquals("give @p stone", CommandStructure.normalize(dispatcher, "/give @p stone"));
        assertEquals(0, CommandStructure.leadingSlashes(dispatcher, "/s"));
    }
}
