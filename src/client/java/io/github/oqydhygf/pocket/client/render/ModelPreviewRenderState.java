package io.github.oqydhygf.pocket.client.render;

import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * A real block or entity drawn in a GUI rectangle, turned to {@code yaw}/{@code pitch} around the
 * center of {@code frame}, with marker lines drawn in the same 3D space. Coordinates are in blocks,
 * relative to the block's corner or the entity's feet; {@code scale} is GUI pixels per block.
 */
public record ModelPreviewRenderState(
        @Nullable BlockState block,
        @Nullable EntityRenderState entity,
        List<Line> lines,
        AABB frame,
        float yaw,
        float pitch,
        int x0,
        int y0,
        int x1,
        int y1,
        float scale,
        @Nullable ScreenRectangle scissorArea,
        @Nullable ScreenRectangle bounds)
        implements PictureInPictureRenderState {
    public record Line(Vec3 from, Vec3 to, int color) {}

    public ModelPreviewRenderState(
            @Nullable BlockState block,
            @Nullable EntityRenderState entity,
            List<Line> lines,
            AABB frame,
            float yaw,
            float pitch,
            int x0,
            int y0,
            int x1,
            int y1,
            float scale,
            @Nullable ScreenRectangle scissorArea) {
        this(
                block,
                entity,
                List.copyOf(lines),
                frame,
                yaw,
                pitch,
                x0,
                y0,
                x1,
                y1,
                scale,
                scissorArea,
                PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissorArea));
    }

    /** The twelve edges of a box. */
    public static void box(List<Line> into, AABB box, int color) {
        for (int i = 0; i < 8; i++)
            for (int bit : new int[] {1, 2, 4}) {
                if ((i & bit) != 0) continue;
                into.add(new Line(corner(box, i), corner(box, i | bit), color));
            }
    }

    private static Vec3 corner(AABB box, int index) {
        return new Vec3(
                (index & 1) == 0 ? box.minX : box.maxX,
                (index & 2) == 0 ? box.minY : box.maxY,
                (index & 4) == 0 ? box.minZ : box.maxZ);
    }
}
