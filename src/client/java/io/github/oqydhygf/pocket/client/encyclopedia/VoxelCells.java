package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.client.mixin.VoxelShapeAccessor;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/** The collision shape's occupied cells, with its own coordinates and no neighbor merging. */
public final class VoxelCells {
    private VoxelCells() {}

    public static List<AABB> boxes(VoxelShape shape) {
        if (shape.isEmpty()) return List.of();
        var xs = shape.getCoords(Direction.Axis.X);
        var ys = shape.getCoords(Direction.Axis.Y);
        var zs = shape.getCoords(Direction.Axis.Z);
        var boxes = new ArrayList<AABB>();
        ((VoxelShapeAccessor) shape)
                .pocket$voxels()
                .forAllBoxes(
                        (x1, y1, z1, x2, y2, z2) ->
                                boxes.add(
                                        new AABB(
                                                xs.getDouble(x1),
                                                ys.getDouble(y1),
                                                zs.getDouble(z1),
                                                xs.getDouble(x2),
                                                ys.getDouble(y2),
                                                zs.getDouble(z2))),
                        false);
        return List.copyOf(boxes);
    }
}
