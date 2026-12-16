package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BiomeManager.class)
public interface BiomeManagerAccessor {
    /** The hash of the world's seed, as the server sent it; it tells worlds apart. */
    @Accessor("biomeZoomSeed")
    long pocket$biomeZoomSeed();
}
