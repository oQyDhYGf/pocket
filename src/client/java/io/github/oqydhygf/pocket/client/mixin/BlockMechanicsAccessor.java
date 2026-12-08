package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(RedStoneWireBlock.class)
public interface BlockMechanicsAccessor {
    @Invoker("shouldConnectTo")
    static boolean pocket$connectsToWire(BlockState state, Direction direction) {
        throw new AssertionError();
    }
}
