package io.github.oqydhygf.pocket.client.mixin;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Evaluates a selector against client entities for the command editor's match preview. */
@Mixin(EntitySelector.class)
public interface EntitySelectorAccessor {
    @Accessor("position")
    Function<Vec3, Vec3> pocket$position();

    @Accessor("currentEntity")
    boolean pocket$currentEntity();

    @Accessor("playerName")
    String pocket$playerName();

    @Accessor("entityUUID")
    UUID pocket$entityUuid();

    @Invoker("getAbsoluteAabb")
    AABB pocket$absoluteAabb(Vec3 position);

    @Invoker("getPredicate")
    Predicate<Entity> pocket$predicate(Vec3 position, AABB box, FeatureFlagSet features);

    @Invoker("sortAndLimit")
    <T extends Entity> List<T> pocket$sortAndLimit(Vec3 position, List<T> entities);
}
