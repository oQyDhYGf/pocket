package io.github.oqydhygf.pocket.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.oqydhygf.pocket.map.MapChunkStamp;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelChunk.class)
public abstract class LevelChunkMapStampMixin implements MapChunkStamp {
    @Unique private long pocket$stamp;

    // A return-value hook, unlike @Inject, allocates nothing on this hot path.
    @ModifyReturnValue(method = "setBlockState", at = @At("RETURN"))
    private BlockState pocket$invalidateMapStamp(BlockState previous) {
        if (previous != null) {
            this.pocket$stamp = 0L;
        }
        return previous;
    }

    @Override
    public long pocket$mapStamp() {
        return this.pocket$stamp;
    }

    @Override
    public void pocket$setMapStamp(long stamp) {
        this.pocket$stamp = stamp;
    }
}
