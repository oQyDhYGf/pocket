package io.github.oqydhygf.pocket.client.render;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.map.MapTextures;
import io.github.oqydhygf.pocket.client.map.TranslucentIndexBuffer;
import io.github.oqydhygf.pocket.client.map.VoxelMeshBuilder;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Renders GPU-resident 3D voxel chunk meshes inside the map screen, like the game draws terrain:
 * solid and cutout quads first (one batch per texture), then players with their real models, then
 * translucent quads (water, stained glass, ice...) blended back to front without writing depth.
 * Reuses the cached PiP texture when nothing changed, frustum-culls off-screen chunks, and never
 * rebuilds or re-uploads chunk geometry when the camera orbits, zooms, or pans.
 */
public final class Map3DRenderer extends PictureInPictureRenderer<Map3DRenderState> {
    /** Vertical field of view of the 3D map camera at rest, in degrees. */
    public static final float FOV_DEGREES = 50.0F;

    /**
     * The map camera's view: orbiting the focus (the origin) at {@code yaw}, {@code pitch} and
     * {@code distance}, with screen-up toward the far side of the focus. Unlike a fixed world-up,
     * that stays defined looking straight down, where north is up as on the flat map.
     */
    public static Matrix4f viewMatrix(float yaw, float pitch, float distance, Matrix4f dest) {
        double cosPitch = Math.cos(pitch);
        double sinPitch = Math.sin(pitch);
        double sinYaw = Math.sin(yaw);
        double cosYaw = Math.cos(yaw);
        return dest.setLookAt(
                (float) (distance * cosPitch * sinYaw),
                (float) (distance * sinPitch),
                (float) (distance * cosPitch * cosYaw),
                0.0F,
                0.0F,
                0.0F,
                (float) (-sinPitch * sinYaw),
                (float) cosPitch,
                (float) (-sinPitch * cosYaw));
    }

    /** Near clip plane of the map camera at {@code distance} from the focus. */
    public static float nearPlane(float distance) {
        return Math.max(0.5F, distance * 0.01F);
    }

    /** Far clip plane of the map camera at {@code distance} from the focus. */
    public static float farPlane(float distance) {
        return Math.max(800.0F, distance * 6.0F);
    }

    private static final RenderPipeline.Snippet VOXEL_SNIPPET =
            RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                    .withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
                    .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                    // The game's own textured, colored vertex shader; only shading differs.
                    .withVertexShader(Identifier.withDefaultNamespace("core/position_tex_color"))
                    .withFragmentShader(Pocket.id("core/map_voxel"))
                    .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                    .withPrimitiveTopology(PrimitiveTopology.QUADS)
                    .withCull(true)
                    .buildSnippet();

    private static final RenderPipeline SOLID_PIPELINE =
            RenderPipeline.builder(VOXEL_SNIPPET)
                    .withLocation(Pocket.id("pipeline/map_3d_solid"))
                    .withColorTargetState(ColorTargetState.DEFAULT)
                    .withDepthStencilState(DepthStencilState.DEFAULT)
                    .build();

    private static final RenderPipeline CUTOUT_PIPELINE =
            RenderPipeline.builder(VOXEL_SNIPPET)
                    .withLocation(Pocket.id("pipeline/map_3d_cutout"))
                    .withShaderDefine("ALPHA_CUTOUT", 0.5F)
                    .withColorTargetState(ColorTargetState.DEFAULT)
                    .withDepthStencilState(DepthStencilState.DEFAULT)
                    .build();

    private static final RenderPipeline TRANSLUCENT_PIPELINE =
            RenderPipeline.builder(VOXEL_SNIPPET)
                    .withLocation(Pocket.id("pipeline/map_3d_translucent"))
                    .withShaderDefine("ALPHA_CUTOUT", 0.01F)
                    .withShaderDefine("TRANSLUCENT")
                    .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                    .withDepthStencilState(
                            new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                    .build();

    private static final Vector4f WHITE = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
    private static final Vector3f ZERO_OFFSET = new Vector3f();
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final int FULL_BRIGHT = 0xF000F0;

    private final Projection perspective = new Projection();
    private final ProjectionMatrixBuffer perspectiveBuffer =
            new ProjectionMatrixBuffer("Pocket Map 3D Perspective");
    private final FrustumIntersection frustum = new FrustumIntersection();
    private final Matrix4f projView = new Matrix4f();
    private final List<Map3DRenderState.ChunkDraw> visibleScratch = new ArrayList<>();
    private Map3DRenderState lastRenderedState;
    private GpuTextureView lastAtlasView;
    // The picture's texture, kept to blit it faded (it only changes on a resize, which redraws).
    private GpuTextureView pictureView;
    private long playersStamp;
    private long lastPlayersStamp;

    // Translucent quads drawn after the players (in blitTexture), so they show through water.
    private final List<Map3DRenderState.ChunkDraw> translucentDraws = new ArrayList<>();
    private final List<GpuBufferSlice> translucentTransforms = new ArrayList<>();
    private GpuTextureView translucentColor;
    private GpuTextureView translucentDepth;
    private int translucentIndices;

    @Override
    public Class<Map3DRenderState> getRenderStateClass() {
        return Map3DRenderState.class;
    }

    @Override
    public void prepare(
            Map3DRenderState state,
            GuiRenderState guiRenderState,
            FeatureRenderDispatcher features,
            int guiScale) {
        playersStamp = state.hasPlayer() ? playersStamp(state) : 0L;
        // The map's perspective stays set while the players' models draw after renderToTexture.
        RenderSystem.backupProjectionMatrix();
        try {
            super.prepare(state, guiRenderState, features, guiScale);
        } finally {
            translucentDraws.clear();
            translucentTransforms.clear();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    @Override
    protected boolean textureIsReadyToBlit(Map3DRenderState state) {
        // A change of fade alone reuses the picture.
        if (lastRenderedState == null || !lastRenderedState.samePicture(state)) return false;
        if (playersStamp != lastPlayersStamp) return false;
        if (MapTextures.view(MapTextures.BLOCKS) != lastAtlasView) return false;
        // Verify no buffer in the cached state was closed since the last render.
        for (Map3DRenderState.ChunkDraw draw : state.draws()) {
            if (draw.vertexBuffer().isClosed()) return false;
        }
        return true;
    }

    @Override
    protected void renderToTexture(
            Map3DRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
        lastRenderedState = state;
        lastPlayersStamp = playersStamp;
        translucentDraws.clear();
        translucentTransforms.clear();
        GpuTextureView colorTarget = RenderSystem.outputColorTextureOverride;
        GpuTextureView depthTarget = RenderSystem.outputDepthTextureOverride;
        pictureView = colorTarget;
        if (colorTarget == null || depthTarget == null) return;

        int drawCount = state.draws().size();
        boolean drawPlayers = state.hasPlayer();
        if (drawCount == 0 && !drawPlayers) return;
        GpuTextureView atlas = MapTextures.view(MapTextures.BLOCKS);
        lastAtlasView = atlas;
        if (atlas == null) return;

        int width = colorTarget.getWidth(0);
        int height = colorTarget.getHeight(0);
        if (width <= 0 || height <= 0) return;

        perspective.setupPerspective(
                nearPlane(state.distance()),
                farPlane(state.distance()),
                state.fov(),
                width,
                height);

        double cosPitch = Math.cos(state.pitch());
        float camX = (float) (state.distance() * cosPitch * Math.sin(state.yaw()));
        float camY = (float) (state.distance() * Math.sin(state.pitch()));
        float camZ = (float) (state.distance() * cosPitch * Math.cos(state.yaw()));
        Matrix4f view = viewMatrix(state.yaw(), state.pitch(), state.distance(), new Matrix4f());

        // Frustum-cull chunk AABBs in focus-relative world coordinates before uploading uniforms.
        perspective.getMatrix(projView).mul(view);
        frustum.set(projView);
        // Players in view are only known now that the frustum is set.
        if (drawPlayers) lastPlayersStamp = playersStamp(state);
        visibleScratch.clear();
        for (int i = 0; i < drawCount; i++) {
            Map3DRenderState.ChunkDraw draw = state.draws().get(i);
            if (draw.vertexBuffer().isClosed() || draw.quadCount() <= 0) continue;
            float minX = (float) (draw.chunkX() * 16.0 - state.focusX());
            float minY = (float) (draw.minY() - state.focusY());
            float minZ = (float) (draw.chunkZ() * 16.0 - state.focusZ());
            if (frustum.testAab(
                    minX,
                    minY,
                    minZ,
                    minX + 16.0F,
                    (float) (draw.maxY() - state.focusY()),
                    minZ + 16.0F)) {
                visibleScratch.add(draw);
            }
        }

        int visibleCount = visibleScratch.size();
        DynamicUniforms.Transform[] transforms = new DynamicUniforms.Transform[visibleCount];
        int maxIndices = 6;
        int maxTranslucent = 0;
        IntArrayList opaqueKeys = new IntArrayList();
        for (int i = 0; i < visibleCount; i++) {
            Map3DRenderState.ChunkDraw draw = visibleScratch.get(i);
            Matrix4f mv =
                    new Matrix4f(view)
                            .translate(
                                    (float) (draw.chunkX() * 16.0 - state.focusX()),
                                    (float) (-state.focusY()),
                                    (float) (draw.chunkZ() * 16.0 - state.focusZ()));
            transforms[i] = new DynamicUniforms.Transform(mv, WHITE, ZERO_OFFSET, IDENTITY);
            int[] batches = draw.batches();
            for (int b = 0; b < batches.length; b += 2) {
                int key = batches[b];
                maxIndices = Math.max(maxIndices, batches[b + 1] * 6);
                if (VoxelMeshBuilder.batchLayer(key) == VoxelMeshBuilder.LAYER_TRANSLUCENT) {
                    maxTranslucent = Math.max(maxTranslucent, batches[b + 1] * 6);
                } else if (!opaqueKeys.contains(key)) {
                    opaqueKeys.add(key);
                }
            }
        }
        opaqueKeys.sort(null);
        GpuBufferSlice[] dynamicSlices =
                transforms.length == 0
                        ? new GpuBufferSlice[0]
                        : RenderSystem.getDynamicUniforms().writeTransforms(transforms);
        RenderSystem.AutoStorageIndexBuffer autoIndices =
                RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer indexBuffer = autoIndices.getBuffer(maxIndices);
        IndexType indexType = autoIndices.type();

        RenderSystem.setProjectionMatrix(
                perspectiveBuffer.getBuffer(perspective), ProjectionType.PERSPECTIVE);
        try (RenderPass pass =
                RenderSystem.getDevice()
                        .createCommandEncoder()
                        .createRenderPass(
                                () -> "Pocket Map 3D",
                                colorTarget,
                                Optional.empty(),
                                depthTarget,
                                OptionalDouble.empty())) {
            GpuSampler sampler = atlasSampler();
            for (int k = 0; k < opaqueKeys.size(); k++) {
                int key = opaqueKeys.getInt(k);
                GpuTextureView texture = MapTextures.view(VoxelMeshBuilder.batchTexture(key));
                if (texture == null) continue;
                pass.setPipeline(
                        VoxelMeshBuilder.batchLayer(key) == VoxelMeshBuilder.LAYER_SOLID
                                ? SOLID_PIPELINE
                                : CUTOUT_PIPELINE);
                RenderSystem.bindDefaultUniforms(pass);
                pass.bindTexture("Sampler0", texture, sampler);
                pass.setIndexBuffer(indexBuffer, indexType);
                for (int i = 0; i < visibleCount; i++) {
                    drawBatch(pass, visibleScratch.get(i), key, dynamicSlices[i]);
                }
            }
        }

        if (drawPlayers) submitPlayers(state, view, collector);

        if (maxTranslucent > 0) {
            // Whole chunks back to front: along a line of sight, the chunk columns crossed only get
            // farther from the camera's column along x and along z, so a chunk can only hide
            // chunks farther in columns along the axes. Inside a chunk, its quads are sorted for
            // the camera the same way, by block cells.
            double eyeX = state.focusX() + camX;
            double eyeY = state.focusY() + camY;
            double eyeZ = state.focusZ() + camZ;
            int eyeChunkX = Mth.floor(eyeX / 16.0);
            int eyeChunkZ = Mth.floor(eyeZ / 16.0);
            int key = VoxelMeshBuilder.SORTED_KEY;
            LongArrayList order = new LongArrayList();
            for (int i = 0; i < visibleCount; i++) {
                Map3DRenderState.ChunkDraw draw = visibleScratch.get(i);
                if (batchQuads(draw.batches(), key) == 0) continue;
                TranslucentIndexBuffer sorted = draw.translucent();
                if (sorted != null) {
                    sorted.sortFor(eyeX - draw.chunkX() * 16.0, eyeY, eyeZ - draw.chunkZ() * 16.0);
                }
                long far =
                        Math.abs(draw.chunkX() - eyeChunkX) + Math.abs(draw.chunkZ() - eyeChunkZ);
                order.add((far << 32) | i);
            }
            order.sort(null);
            for (int k = order.size() - 1; k >= 0; k--) {
                int i = (int) order.getLong(k);
                translucentDraws.add(visibleScratch.get(i));
                translucentTransforms.add(dynamicSlices[i]);
            }
            translucentColor = colorTarget;
            translucentDepth = depthTarget;
            translucentIndices = maxTranslucent;
        }
    }

    @Override
    protected void blitTexture(Map3DRenderState state, GuiRenderState guiRenderState) {
        if (!translucentDraws.isEmpty()) {
            drawTranslucent();
            translucentDraws.clear();
            translucentTransforms.clear();
        }
        if (state.alpha() >= 0.999F || pictureView == null) {
            super.blitTexture(state, guiRenderState);
            return;
        }
        // The picture is premultiplied, so fading it scales every channel alike.
        float a = Math.max(0.0F, state.alpha());
        guiRenderState.addBlitToCurrentLayer(
                new BlitRenderState(
                        RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
                        TextureSetup.singleTexture(
                                pictureView,
                                RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST)),
                        state.pose(),
                        state.x0(),
                        state.y0(),
                        state.x1(),
                        state.y1(),
                        0.0F,
                        1.0F,
                        1.0F,
                        0.0F,
                        ARGB.colorFromFloat(a, a, a, a),
                        state.scissorArea(),
                        state.bounds()));
    }

    private void drawTranslucent() {
        GpuTextureView atlas = MapTextures.view(MapTextures.BLOCKS);
        if (atlas == null || translucentColor == null || translucentDepth == null) return;
        RenderSystem.setProjectionMatrix(
                perspectiveBuffer.getBuffer(perspective), ProjectionType.PERSPECTIVE);
        RenderSystem.AutoStorageIndexBuffer autoIndices =
                RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer indexBuffer = autoIndices.getBuffer(translucentIndices);
        int key = VoxelMeshBuilder.SORTED_KEY;
        try (RenderPass pass =
                RenderSystem.getDevice()
                        .createCommandEncoder()
                        .createRenderPass(
                                () -> "Pocket Map 3D translucent",
                                translucentColor,
                                Optional.empty(),
                                translucentDepth,
                                OptionalDouble.empty())) {
            pass.setPipeline(TRANSLUCENT_PIPELINE);
            RenderSystem.bindDefaultUniforms(pass);
            pass.bindTexture("Sampler0", atlas, atlasSampler());
            for (int i = 0; i < translucentDraws.size(); i++) {
                Map3DRenderState.ChunkDraw draw = translucentDraws.get(i);
                TranslucentIndexBuffer sorted = draw.translucent();
                if (sorted != null && sorted.sorted()) {
                    pass.setIndexBuffer(sorted.buffer(), sorted.type());
                } else {
                    // Their order does not matter (or could not be had): draw them as stored.
                    pass.setIndexBuffer(indexBuffer, autoIndices.type());
                }
                drawBatch(pass, draw, key, translucentTransforms.get(i));
            }
        }
    }

    /** Draws one batch of a chunk's mesh, if it has one. */
    private static void drawBatch(
            RenderPass pass, Map3DRenderState.ChunkDraw draw, int key, GpuBufferSlice transform) {
        if (draw.vertexBuffer().isClosed()) return;
        int[] batches = draw.batches();
        int offset = 0;
        for (int b = 0; b < batches.length; b += 2) {
            int quads = batches[b + 1];
            if (batches[b] == key) {
                if (quads <= 0) return;
                pass.setUniform("DynamicTransforms", transform);
                pass.setVertexBuffer(
                        0,
                        draw.vertexBuffer()
                                .slice(
                                        (long) offset * VoxelMeshBuilder.QUAD_BYTES,
                                        (long) quads * VoxelMeshBuilder.QUAD_BYTES));
                pass.drawIndexed(quads * 6, 1, 0, 0, 0);
                return;
            }
            offset += quads;
        }
    }

    private static int batchQuads(int[] batches, int key) {
        for (int b = 0; b < batches.length; b += 2) {
            if (batches[b] == key) return batches[b + 1];
        }
        return 0;
    }

    /**
     * Submits the players in view with their real models, lit like in the world and depth tested
     * against the map. They draw after this pass, with the map's camera as model-view.
     */
    private void submitPlayers(
            Map3DRenderState state, Matrix4f view, SubmitNodeCollector collector) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) return;
        EntityRenderDispatcher dispatcher = minecraft.getEntityRenderDispatcher();
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        CameraRenderState camera = new CameraRenderState();
        camera.orientation = new Matrix4f(view).invert().getUnnormalizedRotation(new Quaternionf());
        PoseStack pose = new PoseStack();
        boolean any = false;
        for (AbstractClientPlayer player : level.players()) {
            if (!inView(player, state)) continue;
            try {
                EntityRenderState render =
                        dispatcher.getRenderer(player).createRenderState(player, partialTick);
                render.lightCoords = FULL_BRIGHT;
                render.outlineColor = EntityRenderState.NO_OUTLINE;
                render.shadowPieces.clear();
                render.nameTag = null;
                render.scoreText = null;
                render.leashStates = null;
                render.displayFireAnimation = false;
                if (!any) {
                    minecraft.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    RenderSystem.getModelViewStack().set(view);
                    any = true;
                }
                dispatcher.submit(
                        render,
                        camera,
                        render.x - state.focusX(),
                        render.y - state.focusY(),
                        render.z - state.focusZ(),
                        pose,
                        collector);
            } catch (RuntimeException exception) {
                // A player whose model cannot be drawn is left out.
            }
        }
    }

    /** Whether a player is drawn: not a spectator and inside the last rendered view. */
    private boolean inView(AbstractClientPlayer player, Map3DRenderState state) {
        if (player.isSpectator()) return false;
        double x = player.getX() - state.focusX();
        double y = player.getY() - state.focusY();
        double z = player.getZ() - state.focusZ();
        return frustum.testAab(
                (float) x - 1.0F,
                (float) y - 1.0F,
                (float) z - 1.0F,
                (float) x + 1.0F,
                (float) y + 3.0F,
                (float) z + 1.0F);
    }

    /**
     * Changes whenever a drawn player's position, rotation, pose or equipment does, or one enters
     * or leaves the view, so the view redraws. Players out of view (anywhere else on a server)
     * never cause a redraw. Only meaningful for an unchanged state, whose frustum is the last
     * rendered one.
     */
    private long playersStamp(Map3DRenderState state) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return 0L;
        long h = 17L;
        for (AbstractClientPlayer player : level.players()) {
            if (!inView(player, state)) continue;
            h = h * 31 + player.getId();
            h = h * 31 + Double.doubleToLongBits(player.getX());
            h = h * 31 + Double.doubleToLongBits(player.getY());
            h = h * 31 + Double.doubleToLongBits(player.getZ());
            h = h * 31 + Float.floatToIntBits(player.getYRot());
            h = h * 31 + Float.floatToIntBits(player.getXRot());
            h = h * 31 + Float.floatToIntBits(player.yBodyRot);
            h = h * 31 + Float.floatToIntBits(player.yHeadRot);
            h = h * 31 + Float.floatToIntBits(player.walkAnimation.position());
            h = h * 31 + Float.floatToIntBits(player.getAttackAnim(1.0F));
            h = h * 31 + player.getPose().ordinal();
            h = h * 31 + player.getTicksUsingItem();
            for (EquipmentSlot slot : EquipmentSlot.VALUES) {
                h = h * 31 + ItemStack.hashItemAndComponents(player.getItemBySlot(slot));
            }
        }
        return h;
    }

    /** Smooth when far (mipmapped minification), crisp pixels up close. */
    private static GpuSampler atlasSampler() {
        return RenderSystem.getSamplerCache()
                .getSampler(
                        AddressMode.CLAMP_TO_EDGE,
                        AddressMode.CLAMP_TO_EDGE,
                        FilterMode.LINEAR,
                        FilterMode.NEAREST,
                        true);
    }

    @Override
    protected String getTextureLabel() {
        return "pocket map 3d";
    }

    @Override
    public void close() {
        lastRenderedState = null;
        pictureView = null;
        translucentDraws.clear();
        translucentTransforms.clear();
        perspectiveBuffer.close();
        super.close();
    }
}
