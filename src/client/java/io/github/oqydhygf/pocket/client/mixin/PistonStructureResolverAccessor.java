package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PistonStructureResolver.class)
public interface PistonStructureResolverAccessor {
    @Invoker("canStickToEachOther")
    static boolean pocket$canStickToEachOther(BlockState first, BlockState second) {
        throw new AssertionError();
    }
}
