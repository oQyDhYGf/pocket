package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapChunkStamp;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The map records each column's block light, which the light engine changes after the blocks do
 * (and around them, in neighboring chunks too), so a light change clears a loaded chunk's map stamp
 * as well. This runs on the server thread, once per changed section.
 */
@Mixin(ChunkHolder.class)
public abstract class ChunkHolderMapStampMixin {
    @Inject(method = "sectionLightChanged", at = @At("HEAD"))
    private void pocket$invalidateMapStampOnLight(
            LightLayer layer, int sectionY, CallbackInfoReturnable<Boolean> info) {
        if (layer == LightLayer.BLOCK
                && ((ChunkHolder) (Object) this).getChunkIfPresent(ChunkStatus.FULL)
                        instanceof MapChunkStamp stamp) {
            stamp.pocket$setMapStamp(0L);
        }
    }
}
