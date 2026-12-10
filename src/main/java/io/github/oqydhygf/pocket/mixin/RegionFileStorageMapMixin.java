package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.LongPredicate;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RegionFileStorage.class)
public abstract class RegionFileStorageMapMixin implements MapStorageAccess.RegionStorageAccess {
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<RegionFile> regionCache;
    @Shadow @Final private Path folder;

    /**
     * The region file that map reads last read while vanilla had it closed, kept open read-only
     * (with its header) for the next map read in the same region. Map reads never open a region
     * through vanilla's {@code regionCache}, which would evict, and so flush ({@code fsync}),
     * another region. Its header stays current because vanilla reads and writes every region
     * through {@code getRegionFile}, which closes this first. Used only by the storage's {@code
     * IOWorker} tasks, which run one at a time, and by {@code close}, after the last of them.
     */
    @Unique private MapRegions.ReadOnlyRegion pocket$readOnly;

    /** The region of {@link #pocket$readOnly}, packed like a chunk position. */
    @Unique private long pocket$readOnlyKey;

    @Unique
    private void pocket$closeReadOnly() {
        MapRegions.ReadOnlyRegion open = this.pocket$readOnly;
        this.pocket$readOnly = null;
        if (open != null) {
            try {
                open.close();
            } catch (IOException ignored) {
                // Opened read-only: nothing is lost.
            }
        }
    }

    @Inject(method = "getRegionFile", at = @At("HEAD"))
    private void pocket$releaseReadOnlyBeforeOpen(
            ChunkPos pos, CallbackInfoReturnable<RegionFile> cir) {
        if (this.pocket$readOnly != null
                && this.pocket$readOnlyKey == ChunkPos.pack(pos.getRegionX(), pos.getRegionZ())) {
            pocket$closeReadOnly();
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pocket$releaseReadOnlyOnClose(CallbackInfo ci) {
        pocket$closeReadOnly();
    }

    @Override
    public MapStorageAccess.RawChunk pocket$readChunkStreamIfPresent(
            ChunkPos pos, LongPredicate skipStreamForStamp) throws IOException {
        long key = ChunkPos.pack(pos.getRegionX(), pos.getRegionZ());
        RegionFile open = this.regionCache.getAndMoveToFirst(key);
        if (open != null) {
            long stamp =
                    ((MapStorageAccess.RegionFileAccess) (Object) open).pocket$readDiskStamp(pos);
            if (stamp == MapStorageAccess.STAMP_ABSENT) return MapStorageAccess.RawChunk.ABSENT;
            if (skipStreamForStamp != null && skipStreamForStamp.test(stamp)) {
                return MapStorageAccess.RawChunk.stampOnly(stamp);
            }
            DataInputStream stream = open.getChunkDataInputStream(pos);
            if (stream == null) return MapStorageAccess.RawChunk.ABSENT;
            return new MapStorageAccess.RawChunk(null, stream, stamp, true);
        }

        // Only IOWorker writes region files, and this runs as one of its tasks: a region that is
        // not in regionCache is fully written and not being written to.
        if (this.pocket$readOnly == null || this.pocket$readOnlyKey != key) {
            pocket$closeReadOnly();
            this.pocket$readOnly =
                    MapRegions.ReadOnlyRegion.open(this.folder, pos.getRegionX(), pos.getRegionZ());
            this.pocket$readOnlyKey = key;
        }
        if (this.pocket$readOnly == null) return MapStorageAccess.RawChunk.ABSENT;
        return this.pocket$readOnly.readChunk(pos, skipStreamForStamp);
    }

    @Override
    public Path pocket$folder() {
        return this.folder;
    }

    @Override
    public boolean pocket$readRegionStamps(int regionX, int regionZ, long[] out)
            throws IOException {
        // get() leaves the cache order alone: listing a region is not a use of it.
        long key = ChunkPos.pack(regionX, regionZ);
        RegionFile open = this.regionCache.get(key);
        if (open != null) {
            ((MapStorageAccess.RegionFileAccess) (Object) open).pocket$readDiskStamps(out);
            return true;
        }
        if (this.pocket$readOnly != null && this.pocket$readOnlyKey == key) {
            this.pocket$readOnly.readDiskStamps(out);
            return true;
        }
        // Only IOWorker writes region files, and this runs on its thread: a region that is not
        // open is fully written and not being written to.
        return MapRegions.readHeaderFile(
                this.folder.resolve("r." + regionX + "." + regionZ + ".mca"), out);
    }
}
