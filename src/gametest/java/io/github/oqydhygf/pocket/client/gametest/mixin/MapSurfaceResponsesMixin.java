package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.map.MapPayloads;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records the surface answers the client receives. */
@Mixin(MapClientService.class)
public abstract class MapSurfaceResponsesMixin {
    @Inject(method = "onSurfaceResponse", at = @At("HEAD"))
    private void pocketTest$record(MapPayloads.SurfaceResponse payload, CallbackInfo info) {
        TestProbe.responses.add(payload);
    }
}
