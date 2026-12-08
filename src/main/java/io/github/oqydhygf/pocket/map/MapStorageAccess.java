package io.github.oqydhygf.pocket.map;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongPredicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;

/**
 * Internal read-only bridge into vanilla's {@code IOWorker} at {@code BACKGROUND} priority so map
 * queries see unsaved writes, never clash with region writers, never create empty {@code .mca}
 * files, and always yield to vanilla {@code FOREGROUND} chunk loading.
 */
public interface MapStorageAccess {
    /** Returned when a chunk is absent from pending writes and region files. */
    long STAMP_ABSENT = 0L;

    /** Returned when a chunk currently has an unsaved pending write in {@code IOWorker}. */
    long STAMP_PENDING = -1L;

    /**
     * One stored chunk: absent ({@code present == false}), an already parsed tag (an unsaved
     * pending write, or a disk read the map server parsed), an open disk stream, or — when the
     * region header stamp satisfied the caller's skip predicate — only the stamp, so the caller can
     * reuse data it already has for that exact stored version.
     */
    record RawChunk(
            CompoundTag pendingTag, DataInputStream diskStream, long stamp, boolean present) {
        public static final RawChunk ABSENT = new RawChunk(null, null, STAMP_ABSENT, false);

        public static RawChunk stampOnly(long stamp) {
            return new RawChunk(null, null, stamp, true);
        }

        public boolean isStampOnly() {
            return present && pendingTag == null && diskStream == null;
        }
    }

    interface RegionFileAccess {
        long pocket$readDiskStamp(ChunkPos pos);
    }

    interface RegionStorageAccess {
        RawChunk pocket$readChunkStreamIfPresent(ChunkPos pos, LongPredicate skipStreamForStamp)
                throws IOException;
    }

    /**
     * Thrown instead of reading when that would evict one more region file from vanilla's full
     * region cache this second; the map answers the chunk as unavailable and the client retries.
     */
    final class RegionCacheBusyException extends IOException {
        public RegionCacheBusyException() {
            super("Region file cache busy");
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }

    /**
     * Allows at most {@code limit} events per second. Evicting a region file from vanilla's cache
     * closes it, which flushes it to disk ({@code fsync}) on the {@code IOWorker} thread, so map
     * reads that would evict are budgeted. Not thread-safe; {@code IOWorker} runs one task at a
     * time.
     */
    final class EvictionBudget {
        private static final long WINDOW_NANOS = 1_000_000_000L;
        private final int limit;
        private long windowStart;
        private int used;

        public EvictionBudget(int limit) {
            this.limit = limit;
        }

        public boolean tryAcquire(long nowNanos) {
            if (used == 0 || nowNanos - windowStart >= WINDOW_NANOS) {
                windowStart = nowNanos;
                used = 0;
            }
            if (used >= limit) return false;
            used++;
            return true;
        }
    }

    /**
     * Reads a chunk at {@code BACKGROUND} priority. When the chunk is committed to its region file
     * and {@code skipStreamForStamp} accepts its header stamp, the chunk data is not read at all.
     */
    CompletableFuture<RawChunk> pocket$readChunkBackground(
            ChunkPos pos, LongPredicate skipStreamForStamp);
}
