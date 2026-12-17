package io.github.oqydhygf.pocket.client.encyclopedia;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Bucketable;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.Shearable;
import net.minecraft.world.level.Level;

/**
 * Facts that each mob class decides in code, read from a sample created in the joined world. The
 * sample is dropped at once; only the facts stay, until the world changes.
 */
final class EntitySamples {
    /**
     * @param living whether the facts about living entities hold; boats and other non-living
     *     entities only have {@code leashable}
     * @param baby the hitbox of a baby, or null when the type has no babies
     */
    record Facts(
            boolean living,
            EntityDimensions baby,
            boolean breathesUnderwater,
            boolean freezes,
            boolean leashable,
            boolean bucketable,
            boolean shearable,
            boolean hurtByWater) {}

    private static WeakReference<Level> level = new WeakReference<>(null);
    private static final Map<EntityType<?>, Optional<Facts>> FACTS = new HashMap<>();

    private EntitySamples() {}

    /** Null outside a world, and for types that cannot be created. */
    static Facts of(EntityType<?> type) {
        Level current = Minecraft.getInstance().level;
        if (current == null) return null;
        if (level.get() != current) {
            FACTS.clear();
            level = new WeakReference<>(current);
        }
        return FACTS.computeIfAbsent(type, key -> Optional.ofNullable(read(current, key)))
                .orElse(null);
    }

    private static Facts read(Level level, EntityType<?> type) {
        try {
            // Skip the spawn checks: Peaceful would refuse every hostile mob.
            var sample =
                    type.create(level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
            if (sample == null) return null;
            // A fresh one: a tamed wolf or an angry one may differ.
            boolean leashable = sample instanceof Leashable leash && leash.canBeLeashed();
            if (!(sample instanceof LivingEntity living))
                return new Facts(false, null, false, false, leashable, false, false, false);
            boolean bucketable = sample instanceof Bucketable;
            boolean shearable = sample instanceof Shearable;
            boolean hurtByWater = living.isSensitiveToWater();
            boolean breathes = living.canBreatheUnderwater();
            boolean freezes = living.canFreeze();
            EntityDimensions baby = null;
            if (living instanceof Mob mob) {
                // Mobs without babies ignore this, so isBaby stays false.
                mob.setBaby(true);
                if (mob.isBaby()) baby = mob.getDimensions(Pose.STANDING);
            }
            return new Facts(
                    true, baby, breathes, freezes, leashable, bucketable, shearable, hurtByWater);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
