package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Coordinate conversion needs the edited block's position. */
@Mixin(CommandBlockEditScreen.class)
public interface CommandBlockEditScreenAccessor {
    @Accessor("autoCommandBlock")
    CommandBlockEntity pocket$commandBlock();
}
