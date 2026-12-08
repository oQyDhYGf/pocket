package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(FlowingFluid.class)
public interface FlowingFluidAccessor {
    @Invoker("canHoldFluid")
    static boolean pocket$canHoldFluid(
            BlockGetter level, BlockPos pos, BlockState state, Fluid fluid) {
        throw new AssertionError();
    }
}
