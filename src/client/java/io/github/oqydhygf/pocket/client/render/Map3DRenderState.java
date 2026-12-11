package io.github.oqydhygf.pocket.client.render;

import com.mojang.blaze3d.buffers.GpuBuffer;
import io.github.oqydhygf.pocket.client.map.TranslucentIndexBuffer;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of the 3D world map view submitted to {@link Map3DRenderer} through vanilla's {@code
 * PictureInPictureRenderer} pipeline. Chunk meshes are pre-built GPU vertex buffers that stay on
 * the GPU across camera moves. The camera orbits the focus at {@code yaw}, {@code pitch} and {@code
 * distance} with a vertical field of view of {@code fov} degrees; the view is drawn over what is
 * under it at {@code alpha}.
 */
public record Map3DRenderState(
        List<ChunkDraw> draws,
        double focusX,
        double focusY,
        double focusZ,
        float yaw,
        float pitch,
        float distance,
        float fov,
        float alpha,
        boolean hasPlayer,
        int x0,
        int y0,
        int x1,
        int y1,
        @Nullable ScreenRectangle scissorArea,
        @Nullable ScreenRectangle bounds)
        implements PictureInPictureRenderState {
    /**
     * One chunk's mesh. {@code batches} holds {@code (key, quadCount)} pairs in vertex order (see
     * {@code VoxelMeshBuilder.batchKey}): quads grouped by texture and render layer. {@code
     * translucent} draws its see-through quads back to front, or is {@code null} when their order
     * does not matter.
     */
    public record ChunkDraw(
            int chunkX,
            int chunkZ,
            int minY,
            int maxY,
            GpuBuffer vertexBuffer,
            int quadCount,
            int[] batches,
            @Nullable TranslucentIndexBuffer translucent) {}

    public Map3DRenderState(
            List<ChunkDraw> draws,
            double focusX,
            double focusY,
            double focusZ,
            float yaw,
            float pitch,
            float distance,
            float fov,
            float alpha,
            boolean hasPlayer,
            int x0,
            int y0,
            int x1,
            int y1,
            @Nullable ScreenRectangle scissorArea) {
        this(
                List.copyOf(draws),
                focusX,
                focusY,
                focusZ,
                yaw,
                pitch,
                distance,
                fov,
                alpha,
                hasPlayer,
                x0,
                y0,
                x1,
                y1,
                scissorArea,
                PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissorArea));
    }

    @Override
    public float scale() {
        return 1.0F;
    }

    /** Whether {@code other} draws the same picture, however faded. */
    public boolean samePicture(Map3DRenderState other) {
        return other != null
                && draws.equals(other.draws)
                && focusX == other.focusX
                && focusY == other.focusY
                && focusZ == other.focusZ
                && yaw == other.yaw
                && pitch == other.pitch
                && distance == other.distance
                && fov == other.fov
                && hasPlayer == other.hasPlayer
                && x0 == other.x0
                && y0 == other.y0
                && x1 == other.x1
                && y1 == other.y1
                && Objects.equals(scissorArea, other.scissorArea);
    }
}
