package io.github.oqydhygf.pocket.client.render;

import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of one circular minimap frame submitted to {@link MinimapCircleRenderer}. Tile quads are
 * positioned in GUI pixels relative to the minimap center; {@code mapAngleRad} rotates them around
 * that center before the fragment shader clips the texture into an anti-aliased circle with a
 * border ring.
 */
public record MinimapRenderState(
        List<TileQuad> tiles,
        int outerSize,
        float mapAngleRad,
        float darkness,
        int x0,
        int y0,
        int x1,
        int y1,
        @Nullable ScreenRectangle scissorArea,
        @Nullable ScreenRectangle bounds)
        implements PictureInPictureRenderState {
    /** One lit 2D tile quad centered relative to the minimap origin. */
    public record TileQuad(
            GpuTextureView view,
            GpuSampler sampler,
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float u1,
            float v0,
            float v1) {}

    public MinimapRenderState(
            List<TileQuad> tiles,
            int outerSize,
            float mapAngleRad,
            float darkness,
            int x0,
            int y0,
            int x1,
            int y1,
            @Nullable ScreenRectangle scissorArea) {
        this(
                List.copyOf(tiles),
                outerSize,
                mapAngleRad,
                darkness,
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
}
