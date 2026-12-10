package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import java.nio.file.Path;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records each region file vanilla opens, so tests can tell the map never opened one. */
@Mixin(RegionFile.class)
public abstract class RegionFileOpensMixin {
    @Inject(
            method =
                    "<init>(Lnet/minecraft/world/level/chunk/storage/RegionStorageInfo;"
                            + "Ljava/nio/file/Path;Ljava/nio/file/Path;"
                            + "Lnet/minecraft/world/level/chunk/storage/RegionFileVersion;Z)V",
            at = @At("RETURN"))
    private void pocketTest$recordOpen(
            RegionStorageInfo info,
            Path path,
            Path externalFileDir,
            RegionFileVersion version,
            boolean sync,
            CallbackInfo ci) {
        TestProbe.regionFileOpens.add(path.toAbsolutePath().normalize());
    }
}
