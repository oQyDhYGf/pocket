package io.github.oqydhygf.pocket.client.scan;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Candidate block types plus the types whose actual states must pass the immovable check. */
public record ScanSelection(Set<Block> blocks, Set<Block> immovableOnly) {
    public ScanSelection {
        // Asked for every block scanned, where a HashSet is over twice as fast as Set.copyOf.
        blocks = Collections.unmodifiableSet(new HashSet<>(blocks));
        var restricted = new HashSet<>(immovableOnly);
        restricted.retainAll(blocks);
        immovableOnly = Collections.unmodifiableSet(restricted);
    }

    public static ScanSelection all(Set<Block> blocks) {
        return new ScanSelection(blocks, Set.of());
    }

    public boolean matches(BlockState state) {
        return blocks.contains(state.getBlock())
                && (!immovableOnly.contains(state.getBlock()) || ScanBlockTags.immovable(state));
    }

    /** The selection without the block type {@code id}. */
    ScanSelection without(String id) {
        var kept = new HashSet<>(blocks);
        kept.removeIf(block -> BuiltInRegistries.BLOCK.getKey(block).toString().equals(id));
        return new ScanSelection(kept, immovableOnly);
    }
}
