package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.PocketClient;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The 2D map records each column's block light, which the light engine works out after the blocks
 * change (or arrive with a chunk), so it hears when a section's light has changed.
 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheLightMixin {
    @Shadow @Final private ClientLevel level;

    @Inject(method = "onLightUpdate", at = @At("HEAD"))
    private void pocket$recordLight(LightLayer layer, SectionPos pos, CallbackInfo info) {
        if (layer == LightLayer.BLOCK && PocketClient.map() != null) {
            PocketClient.map().lightChanged(level, pos.x(), pos.z());
        }
    }
}
