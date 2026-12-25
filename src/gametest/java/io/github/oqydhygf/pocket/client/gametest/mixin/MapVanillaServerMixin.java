package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.client.map.Map3DStream;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.map.MapPayloads;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets the map tests act as if the server had no Pocket, or the client had no chunks loaded. */
@Mixin(MapClientService.class)
public abstract class MapVanillaServerMixin {
    @Inject(method = "serverCapabilities", at = @At("HEAD"), cancellable = true)
    private void pocketTest$noCapabilities(CallbackInfoReturnable<MapPayloads.Capabilities> info) {
        if (TestProbe.vanillaServer) info.setReturnValue(null);
    }

    @Inject(method = "serverModActive", at = @At("HEAD"), cancellable = true)
    private void pocketTest$noServerMod(CallbackInfoReturnable<Boolean> info) {
        if (TestProbe.vanillaServer) info.setReturnValue(false);
    }

    @Inject(method = "serverDimensionHeight", at = @At("HEAD"), cancellable = true)
    private void pocketTest$noDimensionHeight(String dim, CallbackInfoReturnable<int[]> info) {
        if (TestProbe.vanillaServer) info.setReturnValue(null);
    }

    @Inject(method = "localSource", at = @At("RETURN"), cancellable = true)
    private void pocketTest$noLocalChunks(CallbackInfoReturnable<Map3DStream.LocalSource> info) {
        if (!TestProbe.noLocalBuilds) return;
        Map3DStream.LocalSource real = info.getReturnValue();
        info.setReturnValue(
                new Map3DStream.LocalSource() {
                    @Override
                    public LevelChunk loadedChunk(String dimension, int chunkX, int chunkZ) {
                        return null;
                    }

                    @Override
                    public boolean copySurface(
                            String dimension,
                            int chunkX,
                            int chunkZ,
                            byte[] colors,
                            short[] heights,
                            int[] blocks) {
                        return real.copySurface(dimension, chunkX, chunkZ, colors, heights, blocks);
                    }

                    @Override
                    public boolean isSurfaceLoading(String dimension, int chunkX, int chunkZ) {
                        return real.isSurfaceLoading(dimension, chunkX, chunkZ);
                    }
                });
    }
}
