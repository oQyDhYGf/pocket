package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapRegions;
import io.github.oqydhygf.pocket.map.MapStorageAccess;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.SequencedMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongPredicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.thread.PriorityConsecutiveExecutor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(IOWorker.class)
public abstract class IOWorkerMapMixin implements MapStorageAccess {
    @Unique private static final int POCKET$BACKGROUND_PRIORITY = pocket$priority("BACKGROUND");

    @Shadow @Final private AtomicBoolean shutdownRequested;
    @Shadow @Final private PriorityConsecutiveExecutor consecutiveExecutor;
    @Shadow @Final private RegionFileStorage storage;
    @Shadow @Final private SequencedMap<ChunkPos, ?> pendingWrites;

    @Override
    public CompletableFuture<RawChunk> pocket$readChunkBackground(
            ChunkPos pos, LongPredicate skipStreamForStamp) {
        if (this.shutdownRequested.get()) {
            return CompletableFuture.completedFuture(RawChunk.ABSENT);
        }
        return this.consecutiveExecutor.scheduleWithResult(
                POCKET$BACKGROUND_PRIORITY,
                future -> {
                    if (this.shutdownRequested.get()) {
                        future.complete(RawChunk.ABSENT);
                        return;
                    }
                    try {
                        Object pending = this.pendingWrites.get(pos);
                        if (pending != null) {
                            CompoundTag data = ((PendingStoreAccessor) pending).pocket$data();
                            future.complete(
                                    data == null
                                            ? RawChunk.ABSENT
                                            : new RawChunk(data.copy(), null, STAMP_PENDING, true));
                            return;
                        }
                        future.complete(
                                ((MapStorageAccess.RegionStorageAccess) (Object) this.storage)
                                        .pocket$readChunkStreamIfPresent(pos, skipStreamForStamp));
                    } catch (Throwable exception) {
                        future.completeExceptionally(exception);
                    }
                });
    }

    @Override
    public Path pocket$regionFolder() {
        return ((MapStorageAccess.RegionStorageAccess) (Object) this.storage).pocket$folder();
    }

    @Override
    public CompletableFuture<long[][]> pocket$readRegionStampsBackground(long[] regions) {
        if (this.shutdownRequested.get()) {
            return CompletableFuture.completedFuture(new long[regions.length][]);
        }
        return this.consecutiveExecutor.scheduleWithResult(
                POCKET$BACKGROUND_PRIORITY,
                future -> {
                    long[][] stamps = new long[regions.length][];
                    if (this.shutdownRequested.get()) {
                        future.complete(stamps);
                        return;
                    }
                    try {
                        Map<Long, Integer> index = new HashMap<>();
                        for (int i = 0; i < regions.length; i++) {
                            long[] out = new long[MapRegions.CHUNKS];
                            try {
                                ((MapStorageAccess.RegionStorageAccess) (Object) this.storage)
                                        .pocket$readRegionStamps(
                                                ChunkPos.getX(regions[i]),
                                                ChunkPos.getZ(regions[i]),
                                                out);
                                stamps[i] = out;
                                index.putIfAbsent(regions[i], i);
                            } catch (IOException unreadable) {
                                // Stays null: the client counts the region as failed.
                            }
                        }
                        // Writes waiting in the queue are newer than any header.
                        for (var entry : this.pendingWrites.entrySet()) {
                            ChunkPos pos = entry.getKey();
                            Integer i =
                                    index.get(ChunkPos.pack(pos.getRegionX(), pos.getRegionZ()));
                            if (i == null) continue;
                            boolean deleted =
                                    ((PendingStoreAccessor) entry.getValue()).pocket$data() == null;
                            stamps[i][pos.getRegionLocalX() + pos.getRegionLocalZ() * 32] =
                                    deleted ? STAMP_ABSENT : STAMP_PENDING;
                        }
                        future.complete(stamps);
                    } catch (Throwable exception) {
                        future.completeExceptionally(exception);
                    }
                });
    }

    /** Ordinal of a package-private {@code IOWorker.Priority} constant, looked up by name. */
    @Unique
    private static int pocket$priority(String name) {
        try {
            Class<?> priority =
                    Class.forName(
                            IOWorker.class.getName() + "$Priority",
                            true,
                            IOWorker.class.getClassLoader());
            for (Object constant : priority.getEnumConstants()) {
                if (((Enum<?>) constant).name().equals(name)) return ((Enum<?>) constant).ordinal();
            }
        } catch (ClassNotFoundException ignored) {
            // Reported below.
        }
        throw new IllegalStateException("IOWorker.Priority." + name + " not found");
    }
}
