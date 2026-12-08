package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.map.MapServerService;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Counts stored chunks the map server reads, so tests can tell a header-only check apart. */
@Mixin(MapServerService.class)
public abstract class MapStorageReadsMixin {
    @Inject(method = "parseChunkTag", at = @At("HEAD"))
    private static void pocketTest$countRead(CallbackInfoReturnable<CompoundTag> info) {
        TestProbe.storageReads.incrementAndGet();
    }
}
