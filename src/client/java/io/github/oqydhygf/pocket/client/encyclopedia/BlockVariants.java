package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.level.block.Block;

/** Placement counterparts share a catalog entry, but retain their own states and reports. */
public final class BlockVariants {
    private final Map<Block, BlockEncyclopedia.Entry> primary = new IdentityHashMap<>();
    private final Map<Block, List<BlockEncyclopedia.Entry>> variants = new IdentityHashMap<>();

    BlockVariants(List<BlockEncyclopedia.Entry> entries) {
        Map<Block, BlockEncyclopedia.Entry> byBlock = new IdentityHashMap<>();
        entries.forEach(entry -> byBlock.put(entry.block(), entry));
        for (var entry : entries) {
            var item = entry.block().asItem();
            var main =
                    item instanceof StandingAndWallBlockItem placement
                            ? byBlock.getOrDefault(placement.getBlock(), entry)
                            : entry;
            primary.put(entry.block(), main);
            variants.computeIfAbsent(main.block(), ignored -> new ArrayList<>()).add(entry);
        }
        variants.replaceAll(
                (block, forms) ->
                        forms.stream()
                                .sorted(
                                        Comparator.<BlockEncyclopedia.Entry, Boolean>comparing(
                                                        entry -> entry.block() != block)
                                                .thenComparing(BlockEncyclopedia.Entry::id))
                                .toList());
    }

    public BlockEncyclopedia.Entry primary(BlockEncyclopedia.Entry entry) {
        return primary.getOrDefault(entry.block(), entry);
    }

    public List<BlockEncyclopedia.Entry> forms(BlockEncyclopedia.Entry entry) {
        return variants.getOrDefault(primary(entry).block(), List.of(entry));
    }
}
