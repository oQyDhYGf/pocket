package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ItemCommandTextTest {
    @Test
    void dropsTheDefaultNamespaceFromIds() {
        assertEquals(
                "{\"sharpness\":5,\"mymod:zap\":1}",
                ItemCommandText.shortenIds("{\"minecraft:sharpness\":5,\"mymod:zap\":1}"));
        assertEquals(
                "{potion:\"swiftness\"}",
                ItemCommandText.shortenIds("{potion:\"minecraft:swiftness\"}"));
        assertEquals(
                "\"minecraft:not an id\"", ItemCommandText.shortenIds("\"minecraft:not an id\""));
    }

    @Test
    void savedEntitiesKeepTheirTextExactlyAsTyped() {
        assertEquals(
                "entity_data={id:\"minecraft:zombie\",CustomName:\"minecraft:stone\"}",
                ItemCommandText.component(
                        "entity_data", "{id:\"minecraft:zombie\",CustomName:\"minecraft:stone\"}"));
        assertEquals(
                "enchantments={\"sharpness\":5}",
                ItemCommandText.component("enchantments", "{\"minecraft:sharpness\":5}"));
        String shown =
                "[{type:\"minecraft:armor\",display:{type:\"override\",value:\"minecraft:x\"}}]";
        assertEquals(
                "attribute_modifiers=" + shown,
                ItemCommandText.component("attribute_modifiers", shown));
        assertEquals(
                "attribute_modifiers=[{type:\"armor\"}]",
                ItemCommandText.component("attribute_modifiers", "[{type:\"minecraft:armor\"}]"));
    }
}
