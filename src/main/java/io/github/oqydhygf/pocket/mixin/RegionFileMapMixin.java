package io.github.oqydhygf.pocket.mixin;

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
        int offset = this.offsets.get(idx);
        if (offset == 0) return 0L;
        int timestamp = this.timestamps.get(idx);
        // Bit 62 identifies a region-file disk stamp; combining sector offset + Unix timestamp
        // ensures even two saves within the same Unix second produce distinct stamps because
        // RegionFile allocates a fresh sector before freeing the old one.
        return (1L << 62)
                | ((Integer.toUnsignedLong(offset) & 0x3FFF_FFFFL) << 32)
                | Integer.toUnsignedLong(timestamp);
    }
}
