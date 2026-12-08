package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3x2f;
import org.jspecify.annotations.Nullable;

/**
 * Every textured quad of the 2D map's close-up block layer in one GUI element: one draw call
 * instead of one per block, any corner order and uv (rotated textures), and a mipmapped sampler so
 * textures stay calm while they are still small on screen.
 */
final class MapDetailBatch implements GuiElementRenderState {
    private static final Matrix3x2f IDENTITY = new Matrix3x2f();
    private static final int MIN_VERTICES = 2048;

    /** Builds in a row using under a quarter of the arrays before they shrink to fit. */
    static final int SHRINK_AFTER_BUILDS = 60;

    private float[] xy = new float[MIN_VERTICES * 2];
    private float[] uv = new float[MIN_VERTICES * 2];
    private int[] colors = new int[MIN_VERTICES];
    private int vertices;
    private int smallBuilds;
    private int smallPeak;
    private TextureSetup textures = TextureSetup.noTexture();
    private @Nullable ScreenRectangle area;

    void begin(GpuTextureView atlas, ScreenRectangle area) {
        reset();
        this.area = area;
        this.textures =
                TextureSetup.singleTexture(
                        atlas,
                        RenderSystem.getSamplerCache()
                                .getSampler(
                                        AddressMode.CLAMP_TO_EDGE,
                                        AddressMode.CLAMP_TO_EDGE,
                                        FilterMode.LINEAR,
                                        FilterMode.NEAREST,
                                        true));
    }

    /**
     * Empties the batch. The arrays only grow while building, so once a spike (a big screen at a
     * close zoom) has passed for a while they shrink back to twice what recent builds needed.
     */
    void reset() {
        if (colors.length <= MIN_VERTICES || vertices * 4 >= colors.length) {
            smallBuilds = 0;
            smallPeak = 0;
        } else {
            smallPeak = Math.max(smallPeak, vertices);
            if (++smallBuilds >= SHRINK_AFTER_BUILDS) {
                resize(Math.max(MIN_VERTICES, smallPeak * 2));
                smallBuilds = 0;
                smallPeak = 0;
            }
        }
        vertices = 0;
    }

    /** Empties the batch and gives its memory back, while the close-up layer is not shown. */
    void release() {
        vertices = 0;
        smallBuilds = 0;
        smallPeak = 0;
        if (colors.length > MIN_VERTICES) resize(MIN_VERTICES);
    }

    private void resize(int capacity) {
        xy = new float[capacity * 2];
        uv = new float[capacity * 2];
        colors = new int[capacity];
    }

    /** How many corners fit before the arrays grow. */
    int capacity() {
        return colors.length;
    }

    boolean isEmpty() {
        return vertices == 0;
    }

    /** Adds one corner; corners come in fours, in the GUI's front-face order. */
    void vertex(float x, float y, float u, float v, int argb) {
        if (vertices == colors.length) {
            xy = Arrays.copyOf(xy, xy.length * 2);
            uv = Arrays.copyOf(uv, uv.length * 2);
            colors = Arrays.copyOf(colors, colors.length * 2);
        }
        xy[vertices * 2] = x;
        xy[vertices * 2 + 1] = y;
        uv[vertices * 2] = u;
        uv[vertices * 2 + 1] = v;
        colors[vertices] = argb;
        vertices++;
    }

    /** An axis-aligned rectangle showing the uv rectangle {@code u0,v0 - u1,v1}. */
    void rect(
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float v0,
            float u1,
            float v1,
            int argb) {
        vertex(x0, y0, u0, v0, argb);
        vertex(x0, y1, u0, v1, argb);
        vertex(x1, y1, u1, v1, argb);
        vertex(x1, y0, u1, v0, argb);
    }

    @Override
    public void buildVertices(VertexConsumer consumer) {
        for (int i = 0; i < vertices; i++) {
            consumer.addVertexWith2DPose(IDENTITY, xy[i * 2], xy[i * 2 + 1])
                    .setUv(uv[i * 2], uv[i * 2 + 1])
                    .setColor(colors[i]);
        }
    }

    @Override
    public RenderPipeline pipeline() {
        return RenderPipelines.GUI_TEXTURED;
    }

    @Override
    public TextureSetup textureSetup() {
        return textures;
    }

    @Override
    public @Nullable ScreenRectangle scissorArea() {
        return area;
    }

    @Override
    public @Nullable ScreenRectangle bounds() {
        return area;
    }
}
