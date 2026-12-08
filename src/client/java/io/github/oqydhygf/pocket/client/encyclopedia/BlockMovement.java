package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Movement rules applied outside block contact handlers, in living entities and enchantments. */
final class BlockMovement {
    // Registry tags are supplied by a world. Keep the vanilla catalog useful at the title screen.
    private static final Set<Block> VANILLA_CLIMBABLE =
            Set.of(
                    Blocks.LADDER,
                    Blocks.VINE,
                    Blocks.SCAFFOLDING,
                    Blocks.WEEPING_VINES,
                    Blocks.WEEPING_VINES_PLANT,
                    Blocks.TWISTING_VINES,
                    Blocks.TWISTING_VINES_PLANT,
                    Blocks.CAVE_VINES,
                    Blocks.CAVE_VINES_PLANT);

    private BlockMovement() {}

    static boolean climbable(BlockState state) {
        return (Minecraft.getInstance().level == null
                        ? VANILLA_CLIMBABLE.contains(state.getBlock())
                        : state.is(BlockTags.CLIMBABLE))
                || state.getBlock() instanceof TrapDoorBlock && state.getValue(TrapDoorBlock.OPEN);
    }

    static boolean soulSpeed(BlockState state) {
        return Minecraft.getInstance().level == null
                ? state.is(Blocks.SOUL_SAND) || state.is(Blocks.SOUL_SOIL)
                : state.is(BlockTags.SOUL_SPEED_BLOCKS);
    }
}
