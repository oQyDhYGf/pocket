package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.MapStorageAccess;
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
                    } catch (Exception exception) {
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
