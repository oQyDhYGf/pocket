package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapChunkStamp;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Biome edits ({@code /fillbiome}) change map tints without touching blocks, so they clear a loaded
 * chunk's map stamp as well. Worldgen calls this on proto chunks, which carry no stamp.
 */
@Mixin(ChunkAccess.class)
public abstract class ChunkAccessMapStampMixin {
    @Inject(method = "fillBiomesFromNoise", at = @At("RETURN"))
    private void pocket$invalidateMapStampOnBiomes(
            BiomeResolver resolver, Climate.Sampler sampler, CallbackInfo info) {
        if ((Object) this instanceof MapChunkStamp stamp) {
            stamp.pocket$setMapStamp(0L);
        }
    }
}
