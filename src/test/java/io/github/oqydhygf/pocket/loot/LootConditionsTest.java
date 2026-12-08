package io.github.oqydhygf.pocket.loot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition;
import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class LootConditionsTest {
    private static List<Kind> kinds(String json) {
        JsonObject condition = JsonParser.parseString(json).getAsJsonObject();
        return LootConditions.describe(condition).stream().map(LootCondition::kind).toList();
    }

    private static String weapon(String enchantments) {
        return """
                {"condition": "minecraft:entity_properties", "entity": "direct_attacker",
                 "predicate": {"minecraft:equipment": {"mainhand": {"predicates":
                   {"minecraft:enchantments": [{"enchantments": %s}]}}}}}"""
                .formatted(enchantments);
    }

    @Test
    void fireAspectIsReadFromTheVanillaShapeOnly() {
        assertEquals(List.of(Kind.FIRE_WEAPON), kinds(weapon("\"#minecraft:smelts_loot\"")));
        assertEquals(List.of(Kind.OTHER), kinds(weapon("\"#minecraft:smelts_loot_extra\"")));
    }

    @Test
    void severalKillerTypesAreNotNarrowedToTheFirst() {
        String one =
                """
                {"condition": "minecraft:entity_properties", "entity": "attacker",
                 "predicate": {"minecraft:entity_type": %s}}""";
        assertEquals(List.of(Kind.KILLED_BY), kinds(one.formatted("[\"minecraft:frog\"]")));
        assertEquals(
                "minecraft:frog",
                LootConditions.describe(
                                JsonParser.parseString(one.formatted("\"minecraft:frog\""))
                                        .getAsJsonObject())
                        .getFirst()
                        .value());
        assertEquals(
                List.of(Kind.OTHER),
                kinds(one.formatted("[\"minecraft:frog\", \"minecraft:wolf\"]")));
    }

    @Test
    void anEmptyPredicateIsStillACondition() {
        assertEquals(
                List.of(Kind.OTHER),
                kinds(
                        """
                        {"condition": "minecraft:entity_properties", "entity": "this",
                         "predicate": {}}"""));
    }
}
