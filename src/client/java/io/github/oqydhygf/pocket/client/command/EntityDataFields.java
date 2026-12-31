package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;

/**
 * Turns an entity's saved data into editable fields: which keys are worth showing, what kind of
 * control each needs, readable labels, and parsing typed text back into the same tag type.
 */
public final class EntityDataFields {
    public enum Kind {
        TOGGLE,
        NUMBER,
        TEXT,
        /** The UUID of another entity, such as an owner. */
        ENTITY,
        ITEM,
        /** A block state. */
        BLOCK,
        /** Block coordinates. */
        POSITION,
        /** Lists and compounds, edited as SNBT. */
        SNBT
    }

    /**
     * One editable field. An {@code optional} field is not saved by default; its {@code original}
     * then only shows the type and an example or the game's fallback.
     */
    public record Field(String key, Kind kind, Tag original, boolean optional) {}

    /** Bookkeeping, or data with its own controls in the menu. */
    private static final Set<String> HIDDEN =
            Set.of(
                    "id",
                    "Pos",
                    "Motion",
                    "Rotation",
                    "OnGround",
                    "UUID",
                    "CustomName",
                    "CustomNameVisible",
                    "Silent",
                    "NoGravity",
                    "Glowing",
                    "Invulnerable",
                    "Passengers",
                    "HurtTime",
                    "DeathTime",
                    "HurtByTimestamp",
                    "current_impulse_context_reset_grace_time",
                    "current_explosion_impact_pos",
                    "attributes",
                    "active_effects",
                    "sleeping_pos",
                    "Brain",
                    "last_hurt_by_player",
                    "last_hurt_by_player_memory_time",
                    "last_hurt_by_mob",
                    "ticks_since_last_hurt_by_mob",
                    "equipment",
                    "locator_bar_icon",
                    "CanPickUpLoot",
                    "PersistenceRequired",
                    "LeftHanded",
                    "NoAI",
                    "IsBaby",
                    "Fire",
                    "block_pos",
                    "listener",
                    "creaking",
                    "errors",
                    "shared_data",
                    "server_data");

    /** Fields shared by most entities, listed apart from what makes a type special. */
    private static final Set<String> GENERAL =
            Set.of(
                    "fall_distance",
                    "Air",
                    "PortalCooldown",
                    "HasVisualFire",
                    "Tags",
                    "data",
                    "AbsorptionAmount",
                    "FallFlying",
                    "DeathLootTable",
                    "DeathLootTableSeed",
                    "drop_chances",
                    "home_radius",
                    "home_pos",
                    "leash",
                    "TicksFrozen",
                    "ForcedAge",
                    "InLove",
                    "LoveCause");

    private static final Set<String> ENTITIES =
            Set.of(
                    "Owner",
                    "owner",
                    "Thrower",
                    "LoveCause",
                    "Target",
                    "angry_at",
                    "ConversionPlayer");

    private static final Set<String> ITEMS =
            Set.of("item", "Item", "weapon", "FireworksItem", "Book", "RecordItem");

    private static final Set<String> BLOCKS =
            Set.of(
                    "block_state",
                    "BlockState",
                    "inBlockState",
                    "DisplayState",
                    "carriedBlockState");

    /** Byte fields that hold numbers or directions; every other byte is a saved boolean. */
    private static final Set<String> NUMERIC_BYTES =
            Set.of(
                    "AttachFace",
                    "BatFlags",
                    "Color",
                    "Dir",
                    "ExplosionPower",
                    "ExplosionRadius",
                    "Facing",
                    "FoodLevel",
                    "ItemRotation",
                    "Peek",
                    "PierceLevel",
                    "facing",
                    "pickup",
                    "shake",
                    "text_opacity");

    /** Friendlier names for keys whose own spelling is unclear. */
    private static final Map<String, String> LABELS =
            Map.ofEntries(
                    Map.entry("powered", UiText.mark("Charged")),
                    Map.entry("ExplosionRadius", UiText.mark("Explosion radius")),
                    Map.entry("Fuse", UiText.mark("Fuse (ticks)")),
                    Map.entry("ignited", UiText.mark("Ignited")),
                    Map.entry("Size", UiText.mark("Size")),
                    Map.entry("Color", UiText.mark("Color (0–15)")),
                    Map.entry("Sheared", UiText.mark("Sheared")),
                    Map.entry("Variant", UiText.mark("Variant number")),
                    Map.entry("variant", UiText.mark("Variant")),
                    Map.entry("sound_variant", UiText.mark("Sound variant")),
                    Map.entry("AngerTime", UiText.mark("Anger time")),
                    Map.entry("anger_end_time", UiText.mark("Anger end time")),
                    Map.entry("CanBreakDoors", UiText.mark("Can break doors")),
                    Map.entry("Tame", UiText.mark("Tamed")),
                    Map.entry("Sitting", UiText.mark("Sitting")),
                    Map.entry("EatingHaystack", UiText.mark("Eating hay")),
                    Map.entry("Bred", UiText.mark("Bred")),
                    Map.entry("Temper", UiText.mark("Temper")),
                    Map.entry("Strength", UiText.mark("Strength")),
                    Map.entry("ChestedHorse", UiText.mark("Has chest")),
                    Map.entry("PlayerCreated", UiText.mark("Built by a player")),
                    Map.entry("Invisible", UiText.mark("Invisible")),
                    Map.entry("NoBasePlate", UiText.mark("No base plate")),
                    Map.entry("ShowArms", UiText.mark("Show arms")),
                    Map.entry("Small", UiText.mark("Small")),
                    Map.entry("Marker", UiText.mark("Marker")),
                    Map.entry("DisabledSlots", UiText.mark("Locked slots")),
                    Map.entry("Johnny", UiText.mark("Johnny (attacks everything)")),
                    Map.entry("PatrolLeader", UiText.mark("Patrol leader")),
                    Map.entry("Patrolling", UiText.mark("Patrolling")),
                    Map.entry("CanJoinRaid", UiText.mark("Can join raids")),
                    Map.entry("Wave", UiText.mark("Raid wave")),
                    Map.entry("Xp", UiText.mark("Experience")),
                    Map.entry("FromBucket", UiText.mark("From a bucket")),
                    Map.entry("PuffState", UiText.mark("Puff state (0–2)")),
                    Map.entry("Trusting", UiText.mark("Trusts players")),
                    Map.entry("HasEgg", UiText.mark("Has egg")),
                    Map.entry("EggLayTime", UiText.mark("Egg timer (ticks)")),
                    Map.entry("IsChickenJockey", UiText.mark("Chicken jockey")),
                    Map.entry("CannotHunt", UiText.mark("Cannot hunt")),
                    Map.entry("Brightness", UiText.mark("Brightness")),
                    Map.entry("Rotations", UiText.mark("Rotations")),
                    Map.entry("Count", UiText.mark("Count")),
                    Map.entry("Value", UiText.mark("Experience value")),
                    Map.entry("Duration", UiText.mark("Duration (ticks)")),
                    Map.entry("Radius", UiText.mark("Radius")),
                    Map.entry("Damage", UiText.mark("Damage")),
                    Map.entry("life", UiText.mark("Age (ticks)")),
                    Map.entry("crit", UiText.mark("Critical")),
                    Map.entry("pickup", UiText.mark("Pickup rule (0–2)")),
                    Map.entry("ShowBottom", UiText.mark("Show base")),
                    Map.entry("LeftOwner", UiText.mark("Has left its owner")),
                    Map.entry("Air", UiText.mark("Air (ticks)")),
                    Map.entry("TicksFrozen", UiText.mark("Frozen (ticks)")),
                    Map.entry("InLove", UiText.mark("In love (ticks)")),
                    Map.entry("PickupDelay", UiText.mark("Pickup delay (ticks)")),
                    Map.entry("data", UiText.mark("Custom data")),
                    Map.entry("inBlockState", UiText.mark("Stuck in block")),
                    Map.entry("Dir", UiText.mark("Direction (0–5)")));

    private EntityDataFields() {}

    /** Editable top-level fields of an entity's saved data. */
    public static List<Field> fields(CompoundTag saved) {
        return fields(saved, new CompoundTag());
    }

    /**
     * Editable fields of the saved data, and of {@code optional}: examples of fields that are only
     * saved once they are set.
     */
    public static List<Field> fields(CompoundTag saved, CompoundTag optional) {
        return fields(saved, optional, false);
    }

    /** The fields most entities share, such as air and scoreboard tags. */
    public static List<Field> general(CompoundTag saved, CompoundTag optional) {
        return fields(saved, optional, true);
    }

    private static List<Field> fields(CompoundTag saved, CompoundTag optional, boolean general) {
        List<Field> fields = new ArrayList<>();
        for (CompoundTag source : List.of(saved, optional))
            for (String key : source.keySet()) {
                if (source == optional && saved.contains(key)) continue;
                if (HIDDEN.contains(key) || GENERAL.contains(key) != general) continue;
                // Living things have their own health row, and animals a baby switch for their age.
                if (key.equals("Health") && saved.contains("attributes")) continue;
                if (key.equals("Age") && saved.contains("ForcedAge")) continue;
                Tag tag = source.get(key);
                Kind kind = kind(key, tag);
                if (kind != null) fields.add(new Field(key, kind, tag, source == optional));
            }
        // Owners and choices such as variants first, then switches, then numbers and raw data;
        // alphabetical within each.
        fields.sort(
                Comparator.comparingInt(
                                (Field field) ->
                                        switch (field.kind()) {
                                            case ENTITY -> 0;
                                            case TEXT -> 1;
                                            case ITEM, BLOCK -> 2;
                                            case TOGGLE -> 3;
                                            case NUMBER -> 4;
                                            case POSITION -> 5;
                                            case SNBT -> 6;
                                        })
                        .thenComparing(field -> label(field.key())));
        return fields;
    }

    private static Kind kind(String key, Tag tag) {
        if (ENTITIES.contains(key) && tag instanceof IntArrayTag) return Kind.ENTITY;
        if (tag instanceof CompoundTag) {
            if (ITEMS.contains(key)) return Kind.ITEM;
            if (BLOCKS.contains(key)) return Kind.BLOCK;
        }
        if (tag instanceof ByteTag value) {
            byte number = value.byteValue();
            return (number == 0 || number == 1) && !NUMERIC_BYTES.contains(key)
                    ? Kind.TOGGLE
                    : Kind.NUMBER;
        }
        if (tag instanceof NumericTag) return Kind.NUMBER;
        if (tag instanceof StringTag) return Kind.TEXT;
        return position(tag) ? Kind.POSITION : Kind.SNBT;
    }

    /** Block coordinates are saved as three integers. */
    private static boolean position(Tag tag) {
        return tag instanceof IntArrayTag array && array.getAsIntArray().length == 3;
    }

    /** "ExplosionRadius" or "sound_variant" read as "Explosion radius" and "Sound variant". */
    public static String label(String key) {
        String known = LABELS.get(key);
        if (known != null) return known;
        String spaced =
                key.replace('_', ' ')
                        .replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                        .replaceAll("([A-Z])([A-Z][a-z])", "$1 $2")
                        .strip()
                        .toLowerCase(Locale.ROOT);
        return spaced.isEmpty()
                ? key
                : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    /** Text typed for a field, as a tag of the original's type; null when it does not fit. */
    public static Tag parse(Tag original, String text) {
        String value = text.strip();
        if (original instanceof StringTag) return StringTag.valueOf(text);
        if (value.isEmpty()) return null;
        if (position(original)) {
            String[] parts = value.split("[\\s,]+");
            if (parts.length != 3) return null;
            try {
                int[] position = new int[3];
                for (int i = 0; i < 3; i++) position[i] = Integer.parseInt(parts[i]);
                return new IntArrayTag(position);
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        if (!(original instanceof NumericTag)) {
            try {
                Tag parsed = TagParser.create(NbtOps.INSTANCE).parseFully(value);
                return parsed.getId() == original.getId() ? parsed : null;
            } catch (CommandSyntaxException exception) {
                return null;
            }
        }
        try {
            return switch (original) {
                case ByteTag ignored -> ByteTag.valueOf(Byte.parseByte(value));
                case ShortTag ignored -> ShortTag.valueOf(Short.parseShort(value));
                case IntTag ignored -> IntTag.valueOf(Integer.parseInt(value));
                case LongTag ignored -> LongTag.valueOf(Long.parseLong(value));
                case FloatTag ignored -> finite(Float.parseFloat(value), FloatTag::valueOf);
                case DoubleTag ignored -> finite(Double.parseDouble(value), DoubleTag::valueOf);
                default -> null;
            };
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** NaN and infinities have no SNBT spelling, so a command could not carry them. */
    private static <N extends Number> Tag finite(N value, Function<N, Tag> tag) {
        return Double.isFinite(value.doubleValue()) ? tag.apply(value) : null;
    }

    /** How a tag reads in a text field. */
    public static String display(Tag tag) {
        return switch (tag) {
            case StringTag string -> string.value();
            case NumericTag number -> {
                double value = number.doubleValue();
                if (number instanceof FloatTag || number instanceof DoubleTag) {
                    if (value == Math.rint(value) && Math.abs(value) < 1e15)
                        yield Long.toString((long) value);
                    // A float printed as a double shows its binary error: 0.30000001192092896.
                    yield number instanceof FloatTag floatTag
                            ? Float.toString(floatTag.floatValue())
                            : Double.toString(value);
                }
                yield Long.toString(number.longValue());
            }
            case IntArrayTag array when position(array) -> {
                int[] position = array.getAsIntArray();
                yield position[0] + " " + position[1] + " " + position[2];
            }
            default -> tag.toString();
        };
    }
}
