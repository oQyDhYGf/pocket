package io.github.oqydhygf.pocket.mixin;

import net.minecraft.nbt.CompoundTag;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.chunk.storage.IOWorker$PendingStore")
public interface PendingStoreAccessor {
    @Accessor("data")
    @Nullable CompoundTag pocket$data();
}
