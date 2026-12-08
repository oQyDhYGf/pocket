package io.github.oqydhygf.pocket.client.encyclopedia;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.client.mixin.VoxelShapeAccessor;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;

/** Independent occupancy checks against every cell of the native grid, rather than merged boxes. */
final class VoxelCellsGameTest {
    static void fixtures() {
        var split =
                Shapes.joinUnoptimized(
                        Shapes.box(0, 0, 0, 0.5, 1, 1),
                        Shapes.box(0.5, 0, 0, 1, 1, 1),
                        BooleanOp.OR);
        check(
                split.toAabbs().size() == 1 && VoxelCells.boxes(split).size() == 2,
                "Native neighboring cells must remain distinct even when the box decomposition merges them");
        var exact = new AABB(0.1, 0.2, 0.3, 0.4, 0.6, 1.25);
        check(
                VoxelCells.boxes(Shapes.create(exact)).equals(List.of(exact)),
                "Native nonuniform and out-of-block coordinates must not be rounded to a fixed grid");
        check(
                VoxelCells.boxes(Shapes.empty()).isEmpty(),
                "Empty shapes must have no internal cells");
    }

    static void verify(BlockState state, CollisionGeometry geometry) {
        var shape =
                state.getCollisionShape(new BlockReport.IsolatedBlockView(state), BlockPos.ZERO);
        var grid = ((VoxelShapeAccessor) shape).pocket$voxels();
        var xs = shape.getCoords(Direction.Axis.X);
        var ys = shape.getCoords(Direction.Axis.Y);
        var zs = shape.getCoords(Direction.Axis.Z);
        var expected = new HashSet<AABB>();
        for (int x = 0; x < grid.getXSize(); x++)
            for (int y = 0; y < grid.getYSize(); y++)
                for (int z = 0; z < grid.getZSize(); z++)
                    if (grid.isFull(x, y, z))
                        expected.add(
                                new AABB(
                                        xs.getDouble(x),
                                        ys.getDouble(y),
                                        zs.getDouble(z),
                                        xs.getDouble(x + 1),
                                        ys.getDouble(y + 1),
                                        zs.getDouble(z + 1)));
        check(
                geometry.internalBoxes().size() == expected.size()
                        && new HashSet<>(geometry.internalBoxes()).equals(expected),
                "The encyclopedia must retain exactly the occupied native collision cells for "
                        + state);
    }
}
