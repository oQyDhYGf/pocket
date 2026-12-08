package io.github.oqydhygf.pocket.client.scan;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Candidate block types plus the types whose actual states must pass the immovable check. */
public record ScanSelection(Set<Block> blocks, Set<Block> immovableOnly) {
    public ScanSelection {
        blocks = Set.copyOf(blocks);
        var restricted = new HashSet<>(immovableOnly);
        restricted.retainAll(blocks);
        immovableOnly = Set.copyOf(restricted);
    }

    public static ScanSelection all(Set<Block> blocks) {
        return new ScanSelection(blocks, Set.of());
    }

    public boolean matches(BlockState state) {
        return blocks.contains(state.getBlock())
                && (!immovableOnly.contains(state.getBlock()) || ScanBlockTags.immovable(state));
    }
}
