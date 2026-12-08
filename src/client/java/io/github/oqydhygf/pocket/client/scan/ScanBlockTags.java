package io.github.oqydhygf.pocket.client.scan;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockReport;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Built-in client search tags do not require the mod to be installed on the server. */
final class ScanBlockTags {
    static final Identifier IMMOVABLE = Pocket.id("immovable");
    private static final Map<Block, Set<BlockState>> STATES = new IdentityHashMap<>();

    private ScanBlockTags() {}

    private static Set<BlockState> states(Block block) {
        return STATES.computeIfAbsent(
                block,
                value ->
                        value.getStateDefinition().getPossibleStates().stream()
                                .filter(BlockReport::blocksPiston)
                                .collect(Collectors.toUnmodifiableSet()));
    }

    static boolean immovable(BlockState state) {
        return states(state.getBlock()).contains(state);
    }

    /**
     * A candidate is included if any of its states blocks a piston. Matches still check the state.
     */
    static Set<Block> immovable(HolderLookup<Block> lookup) {
        return lookup.listElements()
                .map(holder -> holder.value())
                .filter(block -> !states(block).isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
