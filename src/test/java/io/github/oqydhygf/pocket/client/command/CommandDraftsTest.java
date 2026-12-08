package io.github.oqydhygf.pocket.client.command;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CommandDraftsTest {
    @Test
    void selectorsRoundTripNestedValuesAndNegation() {
        String text =
                "@e[type=!minecraft:player,distance=..10,nbt={Tags:[\"a,b\"]},scores={kills=1..},name=\"Big, Bad\",limit=1]";
        var draft = SelectorDraft.parse(text).orElseThrow();
        assertEquals("@e", draft.head());
        assertEquals(6, draft.options().size());
        assertEquals(
                new SelectorDraft.Option("type", true, "minecraft:player"), draft.options().get(0));
        assertEquals("{Tags:[\"a,b\"]}", draft.options().get(2).value());
        assertEquals("{kills=1..}", draft.options().get(3).value());
        assertEquals(text, draft.text());
    }

    @Test
    void selectorsAcceptNamesAndRejectUnbalancedText() {
        assertEquals("Steve", SelectorDraft.parse("Steve").orElseThrow().text());
        assertTrue(SelectorDraft.parse("@e[type=zombie").isEmpty());
        assertTrue(SelectorDraft.parse("@e[limit]").isEmpty());
        assertTrue(SelectorDraft.parse("@e[limit=1] extra").isEmpty());
        assertTrue(SelectorDraft.parse("@").isEmpty());
        assertEquals("@a", SelectorDraft.parse(" @a[] ").orElseThrow().text());
    }

    @Test
    void selectorEditsKeepOtherOptions() {
        var draft = SelectorDraft.parse("@e[tag=boss,sort=furthest]").orElseThrow();
        draft.put("sort", "nearest");
        draft.put("limit", "1");
        draft.setHead("@n");
        assertEquals("@n[tag=boss,sort=nearest,limit=1]", draft.text());
        assertEquals("@n[limit=1]", draft.without(Set.of("tag", "sort")).text());
        draft.remove(0);
        assertEquals("@n[sort=nearest,limit=1]", draft.text());
        assertTrue(draft.has("limit"));
    }

    @Test
    void textHelpersQuoteAndSplitLikeBrigadier() {
        assertEquals("Steve", CommandText.quoteIfNeeded("Steve"));
        assertEquals("\"Big \\\"Bad\\\" Wolf\"", CommandText.quoteIfNeeded("Big \"Bad\" Wolf"));
        assertEquals("Big \"Bad\" Wolf", CommandText.unquote("\"Big \\\"Bad\\\" Wolf\""));
        assertEquals("it's", CommandText.unquote("'it\\'s'"));
        assertEquals("..10", CommandText.range("", "10"));
        assertEquals("5", CommandText.range("5", "5"));
        assertEquals("5..", CommandText.range("5", " "));
        assertArrayEquals(new String[] {"", "10"}, CommandText.splitRange("..10"));
        assertArrayEquals(new String[] {"3", "3"}, CommandText.splitRange("3"));
        assertEquals(
                List.of("a", "{b,c}", "'d,e'"), CommandText.splitTopLevel("a,{b,c},'d,e'", ','));
        assertNull(CommandText.splitTopLevel("a,{b", ','));
        assertEquals(6, CommandText.closing("[a,[b]]x", 0));
        assertEquals(-1, CommandText.closing("[a,\"]\"", 0));
    }
}
