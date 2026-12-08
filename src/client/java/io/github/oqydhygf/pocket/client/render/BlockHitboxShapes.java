package io.github.oqydhygf.pocket.client.render;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Native inspection geometry, independent of where the inspecting player stands. */
final class BlockHitboxShapes {
    private final ClientLevel level;
    private CollisionContext solidProbe;

    BlockHitboxShapes(ClientLevel level) {
        this.level = level;
    }

    VoxelShape get(BlockState state, BlockPos pos, Player player, boolean playerContext) {
        if (playerContext) return state.getCollisionShape(level, pos, CollisionContext.of(player));
        VoxelShape shape = state.getCollisionShape(level, pos, CollisionContext.empty());
        if (!shape.isEmpty() || state.isAir()) return shape;
        // Powder snow has no entity-free collision. Ask vanilla for its solid falling-block
        // shape rather than substituting an outline or an assumed full cube. The probe is
        // never added to the world, ticked, or sent to the server.
        if (solidProbe == null)
            solidProbe =
                    CollisionContext.of(new FallingBlockEntity(EntityTypes.FALLING_BLOCK, level));
        return state.getCollisionShape(level, pos, solidProbe);
    }
}
