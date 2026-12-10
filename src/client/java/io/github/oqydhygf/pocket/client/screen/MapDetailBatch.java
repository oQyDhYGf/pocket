package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
 *
 * <p>It holds the chunks' meshes ({@link MapDetailMesh}) as they are, in blocks, each with where
 * the view puts its corner on screen; the view's pan and zoom and the layer's fade apply only as
 * the corners are handed to the GPU. Panning, zooming or fading the layer builds nothing again.
 */
final class MapDetailBatch implements GuiElementRenderState {
    private final List<MapDetailMesh> meshes = new ArrayList<>();
    private float[] origins = new float[64];
    private float scale = 1.0f;
    private int alpha = 255;
    private TextureSetup textures = TextureSetup.noTexture();
    private @Nullable ScreenRectangle area;
    private final Matrix3x2f pose = new Matrix3x2f();

    /**
     * Starts a frame's batch: chunks drawn {@code scale} pixels per block, faded to {@code alpha}
     * (0 to 255), within {@code area}.
     */
    void begin(GpuTextureView atlas, ScreenRectangle area, float scale, int alpha) {
        begin(
                TextureSetup.singleTexture(
                        atlas,
                        RenderSystem.getSamplerCache()
                                .getSampler(
                                        AddressMode.CLAMP_TO_EDGE,
                                        AddressMode.CLAMP_TO_EDGE,
                                        FilterMode.LINEAR,
                                        FilterMode.NEAREST,
                                        true)),
                area,
                scale,
                alpha);
    }

    /** {@link #begin} with the textures already set up (tests). */
    void begin(TextureSetup textures, ScreenRectangle area, float scale, int alpha) {
        meshes.clear();
        this.textures = textures;
        this.area = area;
        this.scale = scale;
        this.alpha = Math.clamp(alpha, 0, 255);
    }

    /** Adds a chunk's mesh, its north-west corner at {@code (x, y)} on screen. */
    void add(MapDetailMesh mesh, float x, float y) {
        int i = meshes.size();
        if (origins.length < (i + 1) * 2) origins = Arrays.copyOf(origins, origins.length * 2);
        meshes.add(mesh);
        origins[i * 2] = x;
        origins[i * 2 + 1] = y;
    }

    /** Lets go of the meshes, while the close-up layer is not shown. */
    void release() {
        meshes.clear();
        if (origins.length > 64) origins = new float[64];
    }

    boolean isEmpty() {
        for (MapDetailMesh mesh : meshes) {
            if (mesh.vertices() > 0) return false;
        }
        return true;
    }

    int meshes() {
        return meshes.size();
    }

    @Override
    public void buildVertices(VertexConsumer consumer) {
        // Every chunk's columns, then what hangs over them, so it lies over the columns of the
        // chunks beside its own too.
        for (int i = 0; i < meshes.size(); i++) {
            MapDetailMesh mesh = meshes.get(i);
            build(consumer, mesh, i, 0, mesh.columnsEnd());
        }
        for (int i = 0; i < meshes.size(); i++) {
            MapDetailMesh mesh = meshes.get(i);
            build(consumer, mesh, i, mesh.columnsEnd(), mesh.vertices());
        }
    }

    private void build(VertexConsumer consumer, MapDetailMesh mesh, int i, int from, int to) {
        if (from >= to) return;
        pose.translation(origins[i * 2], origins[i * 2 + 1]).scale(scale);
        for (int v = from; v < to; v++) {
            int color = mesh.color(v);
            int a = ((color >>> 24) * alpha + 127) / 255;
            consumer.addVertexWith2DPose(pose, mesh.x(v), mesh.y(v))
                    .setUv(mesh.u(v), mesh.v(v))
                    .setColor((a << 24) | (color & 0xFFFFFF));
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
