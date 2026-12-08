package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.commands.arguments.EntityArgument;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets the selector editor explain single-target and players-only arguments up front. */
@Mixin(EntityArgument.class)
public interface EntityArgumentAccessor {
    @Accessor("single")
    boolean pocket$single();

    @Accessor("playersOnly")
    boolean pocket$playersOnly();
}
