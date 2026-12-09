package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import java.nio.IntBuffer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(RegionFile.class)
public abstract class RegionFileMapMixin implements MapStorageAccess.RegionFileAccess {
    @Shadow @Final private IntBuffer offsets;
    @Shadow @Final private IntBuffer timestamps;

    @Override
    public synchronized long pocket$readDiskStamp(ChunkPos pos) {
        int idx = pos.getRegionLocalX() + pos.getRegionLocalZ() * 32;
        return MapStorageAccess.diskStamp(this.offsets.get(idx), this.timestamps.get(idx));
    }

    @Override
    public synchronized void pocket$readDiskStamps(long[] out) {
        for (int i = 0; i < MapRegions.CHUNKS; i++) {
            out[i] = MapStorageAccess.diskStamp(this.offsets.get(i), this.timestamps.get(i));
        }
    }
}
