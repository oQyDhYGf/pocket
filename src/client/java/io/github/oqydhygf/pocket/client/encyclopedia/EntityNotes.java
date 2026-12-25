package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * Types whose spawned entities differ from what the type itself says: their size or attributes are
 * set when they spawn or by their data. The values shown stay the type's own.
 */
public final class EntityNotes {
    private static final Set<EntityType<?>> RANDOM_HEALTH =
            Set.of(
                    EntityTypes.HORSE,
                    EntityTypes.DONKEY,
                    EntityTypes.MULE,
                    EntityTypes.LLAMA,
                    EntityTypes.TRADER_LLAMA);
    private static final Set<EntityType<?>> RANDOM_SPEED =
            Set.of(EntityTypes.HORSE, EntityTypes.ZOMBIE_HORSE);
    private static final Set<EntityType<?>> RANDOM_JUMP =
            Set.of(EntityTypes.HORSE, EntityTypes.SKELETON_HORSE, EntityTypes.ZOMBIE_HORSE);

    private EntityNotes() {}

    /** Why the hitbox, seat or name tag of a spawned entity can differ, or an empty string. */
    public static String size(EntityType<?> type) {
        String note;
        if (type == EntityTypes.SLIME || type == EntityTypes.MAGMA_CUBE)
            note =
                    UiText.mark(
                            "Shown for size 1. Natural ones are sizes 1, 2 or 4, which multiply the hitbox.");
        else if (type == EntityTypes.SULFUR_CUBE)
            note = UiText.mark("Shown for size 1, a baby. Adults spawn at size 2.");
        else if (type == EntityTypes.PUFFERFISH)
            note = UiText.mark("Shown fully puffed up. A calm pufferfish is half this size.");
        else if (type == EntityTypes.SALMON)
            note =
                    UiText.mark(
                            "Shown for a medium salmon. Small ones are half and large ones 1.5 times this size.");
        else if (type == EntityTypes.INTERACTION)
            note = UiText.mark("Set by its data. A new one is 1 × 1 blocks.");
        else if (type == EntityTypes.PAINTING
                || type == EntityTypes.ITEM_FRAME
                || type == EntityTypes.GLOW_ITEM_FRAME)
            note =
                    UiText.mark(
                            "Hanging entities are flat. Their size depends on the wall they face and on the painting or item.");
        else return "";
        return UiText.text(note);
    }

    /** Why a spawned entity's base value of {@code attribute} differs, or an empty string. */
    public static String attribute(EntityType<?> type, Holder<Attribute> attribute) {
        String note = "";
        boolean cube = type == EntityTypes.SLIME || type == EntityTypes.MAGMA_CUBE;
        if (cube
                && (attribute.equals(Attributes.MAX_HEALTH)
                        || attribute.equals(Attributes.MOVEMENT_SPEED)
                        || attribute.equals(Attributes.ATTACK_DAMAGE)
                        || type == EntityTypes.MAGMA_CUBE && attribute.equals(Attributes.ARMOR)))
            note = UiText.mark("Set from its size when it spawns.");
        else if (type == EntityTypes.SULFUR_CUBE && attribute.equals(Attributes.MOVEMENT_SPEED))
            note = UiText.mark("Set from its size when it spawns.");
        else if (type == EntityTypes.SULFUR_CUBE && attribute.equals(Attributes.MAX_HEALTH))
            note = UiText.mark("Set to 4 per size when it spawns.");
        else if (type == EntityTypes.PHANTOM && attribute.equals(Attributes.ATTACK_DAMAGE))
            note = UiText.mark("Set to 6 plus its size when it spawns.");
        else if (type == EntityTypes.WITHER_SKELETON && attribute.equals(Attributes.ATTACK_DAMAGE))
            note = UiText.mark("Set to 4 when it spawns.");
        else if (RANDOM_HEALTH.contains(type) && attribute.equals(Attributes.MAX_HEALTH)
                || RANDOM_SPEED.contains(type) && attribute.equals(Attributes.MOVEMENT_SPEED)
                || RANDOM_JUMP.contains(type) && attribute.equals(Attributes.JUMP_STRENGTH))
            note = UiText.mark("Random for each animal when it spawns.");
        else if (attribute.equals(Attributes.SPAWN_REINFORCEMENTS_CHANCE)
                // Always 0 for these.
                && type != EntityTypes.ZOMBIFIED_PIGLIN)
            note = UiText.mark("Random for each zombie when it spawns.");
        return note.isEmpty() ? "" : UiText.text(note);
    }
}
