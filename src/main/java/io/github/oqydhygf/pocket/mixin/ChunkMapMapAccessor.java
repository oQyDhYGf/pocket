package io.github.oqydhygf.pocket.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Server-thread access to chunk holders whose {@code LevelChunk} is still in memory. */
@Mixin(ChunkMap.class)
public interface ChunkMapMapAccessor {
    @Invoker("getVisibleChunkIfPresent")
    @Nullable ChunkHolder pocket$visibleHolder(long pos);

    @Accessor("pendingUnloads")
    Long2ObjectLinkedOpenHashMap<ChunkHolder> pocket$pendingUnloads();
}
