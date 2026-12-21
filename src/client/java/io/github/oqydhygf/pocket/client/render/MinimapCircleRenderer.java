package io.github.oqydhygf.pocket.client.render;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.map.MapLighting;
import java.nio.ByteBuffer;
import java.util.Optional;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/**
 * Renders the circular minimap's lit (and optionally rotated) 2D tiles into an offscreen PiP
 * texture, then blits it through {@code core/minimap_circle} for an anti-aliased circular mask and
 * crisp 1-GUI-pixel border ring.
 */
public final class MinimapCircleRenderer extends PictureInPictureRenderer<MinimapRenderState> {
    private static final RenderPipeline CIRCLE_PIPELINE =
            RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
                    .withLocation(Pocket.id("pipeline/minimap_circle"))
                    .withFragmentShader(Pocket.id("core/minimap_circle"))
                    .build();

    // Matches Map2DTiles.CANVAS_BG (0xFF101215).
    private static final Vector4f CLEAR_BG =
            new Vector4f(0x10 / 255.0F, 0x12 / 255.0F, 0x15 / 255.0F, 1.0F);
    private static final int QUAD_BYTES =
            DefaultVertexFormat.POSITION_TEX_COLOR.getVertexSize() * 4;

    private final ProjectionMatrixBuffer orthoBuffer =
            new ProjectionMatrixBuffer("Pocket Minimap Ortho");
    private final Matrix4f ortho = new Matrix4f();
    private final Matrix4f modelView = new Matrix4f();
    private @Nullable GpuBuffer vertexBuffer;
    private @Nullable GpuTextureView pictureView;
    private int guiScale = 1;

    @Override
    public Class<MinimapRenderState> getRenderStateClass() {
        return MinimapRenderState.class;
    }

    @Override
    public String getTextureLabel() {
        return "pocket_minimap_circle";
    }

    @Override
    protected float getTranslateY(int height, int guiScale) {
        return height / 2.0F;
    }

    @Override
    public void prepare(
            MinimapRenderState state,
            GuiRenderState guiRenderState,
            FeatureRenderDispatcher features,
            int guiScale) {
        this.guiScale = Math.max(1, guiScale);
        super.prepare(state, guiRenderState, features, guiScale);
    }

    @Override
    protected boolean textureIsReadyToBlit(MinimapRenderState state) {
        // Tile textures can update in place on live block edits without changing view identity.
        return false;
    }

    @Override
    protected void renderToTexture(
            MinimapRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
        GpuTextureView colorTarget = RenderSystem.outputColorTextureOverride;
        pictureView = colorTarget;
        if (colorTarget == null || state.outerSize() <= 0) return;

        int tileCount = state.tiles().size();
        int vertexColor = MapLighting.vertexColor(1.0F, state.darkness());
        ByteBuffer uploaded = null;
        ByteBufferBuilder builder = null;
        MeshData mesh = null;
        if (tileCount > 0) {
            builder = new ByteBufferBuilder(tileCount * QUAD_BYTES);
            BufferBuilder buffer =
                    new BufferBuilder(
                            builder,
                            PrimitiveTopology.QUADS,
                            DefaultVertexFormat.POSITION_TEX_COLOR);
            for (MinimapRenderState.TileQuad tile : state.tiles()) {
                buffer.addVertex(tile.x0(), tile.y0(), 0.0F)
                        .setUv(tile.u0(), tile.v0())
                        .setColor(vertexColor);
                buffer.addVertex(tile.x0(), tile.y1(), 0.0F)
                        .setUv(tile.u0(), tile.v1())
                        .setColor(vertexColor);
                buffer.addVertex(tile.x1(), tile.y1(), 0.0F)
                        .setUv(tile.u1(), tile.v1())
                        .setColor(vertexColor);
                buffer.addVertex(tile.x1(), tile.y0(), 0.0F)
                        .setUv(tile.u1(), tile.v0())
                        .setColor(vertexColor);
            }
            mesh = buffer.buildOrThrow();
            uploaded = mesh.vertexBuffer();
        }
        try {
            if (uploaded != null) {
                ensureVertexBuffer(uploaded.remaining());
                RenderSystem.getDevice()
                        .createCommandEncoder()
                        .writeToBuffer(vertexBuffer.slice(0, uploaded.remaining()), uploaded);
            }

            float size = state.outerSize();
            float center = size * 0.5F;
            ortho.setOrtho(0.0F, size, size, 0.0F, -1000.0F, 1000.0F);
            RenderSystem.setProjectionMatrix(
                    orthoBuffer.getBuffer(ortho), ProjectionType.ORTHOGRAPHIC);
            modelView.identity().translate(center, center, 0.0F).rotateZ(state.mapAngleRad());
            GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(modelView);
            RenderSystem.AutoStorageIndexBuffer autoIndices =
                    RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            GpuBuffer indexBuffer = autoIndices.getBuffer(6);
            IndexType indexType = autoIndices.type();

            try (RenderPass pass =
                    RenderSystem.getDevice()
                            .createCommandEncoder()
                            .createRenderPass(
                                    () -> "Pocket Minimap Circle",
                                    colorTarget,
                                    Optional.of(CLEAR_BG))) {
                if (tileCount == 0 || vertexBuffer == null) return;
                pass.setPipeline(MapLighting.PIPELINE);
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", transform);
                pass.setIndexBuffer(indexBuffer, indexType);
                for (int i = 0; i < tileCount; i++) {
                    MinimapRenderState.TileQuad tile = state.tiles().get(i);
                    if (tile.view().isClosed()) continue;
                    pass.bindTexture("Sampler0", tile.view(), tile.sampler());
                    pass.setVertexBuffer(0, vertexBuffer.slice((long) i * QUAD_BYTES, QUAD_BYTES));
                    pass.drawIndexed(6, 1, 0, 0, 0);
                }
            }
        } finally {
            if (mesh != null) mesh.close();
            if (builder != null) builder.close();
        }
    }

    @Override
    protected void blitTexture(MinimapRenderState state, GuiRenderState guiRenderState) {
        if (pictureView == null || pictureView.isClosed()) return;
        int encodedScale = Math.clamp(guiScale, 1, 255);
        int color = 0xFF000000 | (encodedScale << 16) | 0xFFFF;
        guiRenderState.addBlitToCurrentLayer(
                new BlitRenderState(
                        CIRCLE_PIPELINE,
                        TextureSetup.singleTexture(
                                pictureView,
                                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)),
                        state.pose(),
                        state.x0(),
                        state.y0(),
                        state.x1(),
                        state.y1(),
                        0.0F,
                        1.0F,
                        1.0F,
                        0.0F,
                        color,
                        state.scissorArea(),
                        state.bounds()));
    }

    private void ensureVertexBuffer(int requiredBytes) {
        if (vertexBuffer != null
                && !vertexBuffer.isClosed()
                && vertexBuffer.size() >= requiredBytes) {
            return;
        }
        if (vertexBuffer != null && !vertexBuffer.isClosed()) {
            vertexBuffer.close();
        }
        int capacity = Math.max(requiredBytes, QUAD_BYTES * 9);
        vertexBuffer =
                RenderSystem.getDevice()
                        .createBuffer(
                                () -> "Pocket Minimap Vertices",
                                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                                capacity);
    }

    @Override
    public void close() {
        if (vertexBuffer != null && !vertexBuffer.isClosed()) {
            vertexBuffer.close();
            vertexBuffer = null;
        }
        orthoBuffer.close();
        super.close();
    }
}
