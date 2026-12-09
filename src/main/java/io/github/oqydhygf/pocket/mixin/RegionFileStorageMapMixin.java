package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.LongPredicate;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(RegionFileStorage.class)
public abstract class RegionFileStorageMapMixin implements MapStorageAccess.RegionStorageAccess {
    /**
     * Region files map reads may evict from vanilla's full cache per second, per storage. A client
     * asking for one chunk in each of many regions would otherwise churn the cache, and every
     * eviction flushes that file to disk on the {@code IOWorker} thread.
     */
    @Unique private static final int POCKET$MAX_EVICTIONS_PER_SECOND = 4;

    @Shadow @Final private static int MAX_CACHE_SIZE;
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<RegionFile> regionCache;
    @Shadow @Final private Path folder;

    @Unique
    private final MapStorageAccess.EvictionBudget pocket$evictions =
            new MapStorageAccess.EvictionBudget(POCKET$MAX_EVICTIONS_PER_SECOND);

    @Shadow
    protected abstract RegionFile getRegionFile(ChunkPos pos) throws IOException;

    @Unique
    private RegionFile pocket$existingRegion(ChunkPos pos) throws IOException {
        long key = ChunkPos.pack(pos.getRegionX(), pos.getRegionZ());
        RegionFile cached = this.regionCache.getAndMoveToFirst(key);
        if (cached != null) return cached;
        Path file = this.folder.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca");
        // Never call getRegionFile when the .mca file does not exist: RegionFile opens with CREATE.
        if (!Files.exists(file)) return null;
        if (this.regionCache.size() >= MAX_CACHE_SIZE
                && !this.pocket$evictions.tryAcquire(System.nanoTime())) {
            throw new MapStorageAccess.RegionCacheBusyException();
        }
        return this.getRegionFile(pos);
    }

    @Override
    public MapStorageAccess.RawChunk pocket$readChunkStreamIfPresent(
            ChunkPos pos, LongPredicate skipStreamForStamp) throws IOException {
        RegionFile region = pocket$existingRegion(pos);
        if (region == null) return MapStorageAccess.RawChunk.ABSENT;
        long stamp =
                ((MapStorageAccess.RegionFileAccess) (Object) region).pocket$readDiskStamp(pos);
        if (stamp == MapStorageAccess.STAMP_ABSENT) return MapStorageAccess.RawChunk.ABSENT;
        if (skipStreamForStamp != null && skipStreamForStamp.test(stamp)) {
            return MapStorageAccess.RawChunk.stampOnly(stamp);
        }
        DataInputStream stream = region.getChunkDataInputStream(pos);
        if (stream == null) return MapStorageAccess.RawChunk.ABSENT;
        return new MapStorageAccess.RawChunk(null, stream, stamp, true);
    }

    @Override
    public Path pocket$folder() {
        return this.folder;
    }

    @Override
    public boolean pocket$readRegionStamps(int regionX, int regionZ, long[] out)
            throws IOException {
        // get() leaves the cache order alone: listing a region is not a use of it.
        RegionFile open = this.regionCache.get(ChunkPos.pack(regionX, regionZ));
        if (open != null) {
            ((MapStorageAccess.RegionFileAccess) (Object) open).pocket$readDiskStamps(out);
            return true;
        }
        // Only IOWorker writes region files, and this runs on its thread: a region that is not
        // open is fully written and not being written to.
        return MapRegions.readHeaderFile(
                this.folder.resolve("r." + regionX + "." + regionZ + ".mca"), out);
    }
}
