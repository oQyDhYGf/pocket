package io.github.oqydhygf.pocket.client.gametest.mixin;

import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets tests look at the region file storage behind a chunk storage's {@code IOWorker}. */
@Mixin(IOWorker.class)
public interface IOWorkerStorageAccessor {
    @Accessor("storage")
    RegionFileStorage pocketTest$storage();
}
