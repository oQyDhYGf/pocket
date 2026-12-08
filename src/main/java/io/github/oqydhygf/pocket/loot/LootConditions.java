package io.github.oqydhygf.pocket.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition;
import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Describes one loot condition, in its data-pack form, as parts a reader can follow. Shapes the
 * vanilla entity tables use get specific parts; anything else becomes {@link Kind#OTHER}.
 */
final class LootConditions {
    private LootConditions() {}

    static List<LootCondition> describe(JsonObject condition) {
        var parts = new ArrayList<LootCondition>();
        String type = string(condition.get("condition"));
        switch (type) {
            case "minecraft:killed_by_player" -> parts.add(LootCondition.of(Kind.PLAYER_KILL));
            case "minecraft:entity_properties" ->
                    entity(
                            parts,
                            string(condition.get("entity")),
                            object(condition.get("predicate")));
            case "minecraft:damage_source_properties" ->
                    damage(parts, object(condition.get("predicate")));
            default -> parts.add(other(type));
        }
        // An empty predicate still is a condition the drop needs.
        if (parts.isEmpty()) parts.add(other(type));
        return List.copyOf(parts.stream().distinct().toList());
    }

    /** A predicate about the dying entity ("this") or whoever killed it. */
    private static void entity(List<LootCondition> parts, String target, JsonObject predicate) {
        boolean self = target.equals("this");
        boolean killer =
                target.equals("attacker")
                        || target.equals("direct_attacker")
                        || target.equals("attacking_player");
        for (Map.Entry<String, JsonElement> test : predicate.entrySet()) {
            JsonElement value = test.getValue();
            switch (test.getKey()) {
                case "minecraft:entity_type" -> {
                    String entityType = entityType(value);
                    if (killer && entityType != null)
                        parts.add(new LootCondition(Kind.KILLED_BY, entityType, ""));
                    else parts.add(other(test.getKey()));
                }
                case "minecraft:flags" -> {
                    for (var flag : object(value).entrySet()) {
                        boolean expected = flag.getValue().getAsBoolean();
                        if (self && expected && flag.getKey().equals("is_on_fire"))
                            parts.add(LootCondition.of(Kind.ON_FIRE));
                        else if (self && expected && flag.getKey().equals("is_baby"))
                            parts.add(LootCondition.of(Kind.BABY));
                        else parts.add(other(flag.getKey()));
                    }
                }
                case "minecraft:vehicle" -> {
                    JsonElement vehicle = object(value).get("minecraft:entity_type");
                    String vehicleType = vehicle == null ? null : entityType(vehicle);
                    parts.add(
                            self && vehicleType != null && object(value).size() == 1
                                    ? new LootCondition(Kind.RIDING, vehicleType, "")
                                    : other(test.getKey()));
                }
                case "minecraft:type_specific/cube_mob" -> {
                    JsonElement size = object(value).get("size");
                    parts.add(
                            self && size != null
                                    ? new LootCondition(Kind.SIZE, range(size), "")
                                    : other(test.getKey()));
                }
                case "minecraft:type_specific/raider" -> {
                    JsonElement captain = object(value).get("is_captain");
                    parts.add(
                            self && captain != null && captain.getAsBoolean()
                                    ? LootCondition.of(Kind.CAPTAIN)
                                    : other(test.getKey()));
                }
                case "minecraft:type_specific/sheep" -> {
                    JsonElement sheared = object(value).get("sheared");
                    parts.add(
                            self && sheared != null && !sheared.getAsBoolean()
                                    ? LootCondition.of(Kind.NOT_SHEARED)
                                    : other(test.getKey()));
                }
                case "minecraft:components" -> {
                    for (var component : object(value).entrySet())
                        parts.add(
                                self && component.getKey().equals("minecraft:sheep/color")
                                        ? new LootCondition(
                                                Kind.COLOR, string(component.getValue()), "")
                                        : other(component.getKey()));
                }
                case "minecraft:equipment" ->
                        // Fire Aspect is in #smelts_loot, which cooks drops like burning does.
                        parts.add(
                                !self && smeltsLootWeapon(object(value))
                                        ? LootCondition.of(Kind.FIRE_WEAPON)
                                        : other(test.getKey()));
                default -> parts.add(other(test.getKey()));
            }
        }
    }

    /** A predicate about how the entity died. */
    private static void damage(List<LootCondition> parts, JsonObject predicate) {
        boolean direct = predicate.has("direct_entity");
        for (Map.Entry<String, JsonElement> test : predicate.entrySet()) {
            JsonElement value = test.getValue();
            switch (test.getKey()) {
                case "source_entity", "direct_entity" -> {
                    JsonObject entity = object(value);
                    JsonElement type = entity.get("minecraft:entity_type");
                    JsonElement components = entity.get("minecraft:components");
                    JsonElement variant =
                            components == null
                                    ? null
                                    : object(components).get("minecraft:frog/variant");
                    int known = (type != null ? 1 : 0) + (components != null ? 1 : 0);
                    String entityType = type == null ? null : entityType(type);
                    boolean described =
                            entityType != null
                                    && known == entity.size()
                                    && (components == null
                                            || variant != null && object(components).size() == 1);
                    parts.add(
                            described
                                    ? new LootCondition(
                                            Kind.KILLED_BY,
                                            entityType,
                                            variant == null ? "" : string(variant))
                                    : other(test.getKey()));
                }
                case "tags" -> {
                    for (JsonElement tag : value.getAsJsonArray()) {
                        JsonObject check = object(tag);
                        String id = string(check.get("id"));
                        boolean expected =
                                !check.has("expected") || check.get("expected").getAsBoolean();
                        if (expected && id.equals("minecraft:is_lightning"))
                            parts.add(LootCondition.of(Kind.LIGHTNING));
                        // A projectile tag only restates the direct entity, such as a fireball.
                        else if (!(expected && direct && id.equals("minecraft:is_projectile")))
                            parts.add(other(id));
                    }
                }
                default -> parts.add(other(test.getKey()));
            }
        }
    }

    private static LootCondition other(String what) {
        return new LootCondition(Kind.OTHER, what, "");
    }

    /**
     * An entity type ID or {@code #tag}, or null for anything else, such as a list of several:
     * those are any one of them, which a single part cannot say.
     */
    private static @Nullable String entityType(JsonElement value) {
        if (value.isJsonArray() && value.getAsJsonArray().size() == 1)
            return entityType(value.getAsJsonArray().get(0));
        String id = string(value);
        return id.isEmpty() ? null : id;
    }

    /**
     * A main-hand item with an enchantment in {@code #smelts_loot}, such as Fire Aspect, which
     * cooks drops like burning does: exactly the test vanilla tables write.
     */
    private static boolean smeltsLootWeapon(JsonObject equipment) {
        if (equipment.size() != 1) return false;
        JsonObject mainhand = object(equipment.get("mainhand"));
        JsonObject predicates = object(mainhand.get("predicates"));
        if (mainhand.size() != 1 || predicates.size() != 1) return false;
        JsonElement enchantments = predicates.get("minecraft:enchantments");
        if (enchantments == null
                || !enchantments.isJsonArray()
                || enchantments.getAsJsonArray().size() != 1) return false;
        JsonObject enchantment = object(enchantments.getAsJsonArray().get(0));
        return enchantment.size() == 1
                && "#minecraft:smelts_loot".equals(string(enchantment.get("enchantments")));
    }

    /** {@code 1}, {@code 2+}, {@code ≤3} or {@code 2–4}, from an exact value or a range. */
    private static String range(JsonElement value) {
        if (value.isJsonPrimitive()) return value.getAsString();
        JsonObject bounds = object(value);
        JsonElement min = bounds.get("min"), max = bounds.get("max");
        if (min != null && max != null)
            return min.getAsString().equals(max.getAsString())
                    ? min.getAsString()
                    : min.getAsString() + "–" + max.getAsString();
        if (min != null) return min.getAsString() + "+";
        if (max != null) return "≤" + max.getAsString();
        return "";
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }
}
