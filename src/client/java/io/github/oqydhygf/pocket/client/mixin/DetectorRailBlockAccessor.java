package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(DetectorRailBlock.class)
public interface DetectorRailBlockAccessor {
    @Invoker("getSearchBB")
    AABB pocket$searchBox(BlockPos position);
}
