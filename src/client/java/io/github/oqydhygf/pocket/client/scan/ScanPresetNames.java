package io.github.oqydhygf.pocket.client.scan;

import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Block;

/** Unqualified block/tag IDs are reserved across namespaces, including client-provided tags. */
public final class ScanPresetNames {
    public enum Conflict {
        NONE,
        BLOCK,
        TAG
    }

    private ScanPresetNames() {}

    public static Conflict conflict(String name, HolderLookup<Block> blocks) {
        if (blocks.listElementIds().anyMatch(key -> key.identifier().getPath().equals(name)))
            return Conflict.BLOCK;
        if (ScanBlockTags.IMMOVABLE.getPath().equals(name)
                || blocks.listTagIds().anyMatch(tag -> tag.location().getPath().equals(name)))
            return Conflict.TAG;
        return Conflict.NONE;
    }

    /** Resolve on demand so joining a server or reloading its datapacks updates reservations. */
    public static Conflict currentConflict(String name) {
        var level = Minecraft.getInstance().level;
        return conflict(
                name,
                level == null
                        ? BuiltInRegistries.BLOCK
                        : level.registryAccess().lookupOrThrow(Registries.BLOCK));
    }

    public static boolean reserved(String name) {
        return currentConflict(name) != Conflict.NONE;
    }
}
