package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.oqydhygf.pocket.client.mixin.RenderSetupAccessor;
import io.github.oqydhygf.pocket.client.mixin.RenderTypeAccessor;
import io.github.oqydhygf.pocket.client.mixin.TextureBindingAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Bakes what a block entity renderer draws for a block state into 3D map quads: runs the game's
 * renderer for a block entity of that state at the origin and captures the models it submits, with
 * their textures (atlas sprites, or the plain texture of the model's render type). Text, items,
 * entities and special effects (end portals, beacon beams) are left out.
 */
final class BlockEntityCapture implements SubmitNodeCollector {
    private static final int FULL_BRIGHT = 0xF000F0;
    private static final float EDGE = 1.0e-3f;

    private final List<VoxelMeshBuilder.Quad> quads = new ArrayList<>();

    private BlockEntityCapture() {}

    /**
     * The quads a state's block entity renderer draws, or none when it has no renderer or the
     * renderer needs a world. Render thread only.
     */
    static VoxelMeshBuilder.Quad[] capture(@Nullable BlockState state) {
        if (state == null || !(state.getBlock() instanceof EntityBlock entityBlock)) {
            return VoxelMeshBuilder.NO_QUADS;
        }
        try {
            BlockEntity entity = entityBlock.newBlockEntity(BlockPos.ZERO, state);
            if (entity == null) return VoxelMeshBuilder.NO_QUADS;
            BlockEntityRenderer<BlockEntity, BlockEntityRenderState> renderer =
                    Minecraft.getInstance().getBlockEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null) return VoxelMeshBuilder.NO_QUADS;
            BlockEntityRenderState render = renderer.createRenderState();
            renderer.extractRenderState(entity, render, 0.0f, Vec3.ZERO, null);
            render.lightCoords = FULL_BRIGHT;
            if (render instanceof ChestRenderState chest) {
                // Without a world the renderer falls back to a single chest facing south.
                chest.facing =
                        state.getValueOrElse(
                                BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH);
                chest.type =
                        state.getValueOrElse(BlockStateProperties.CHEST_TYPE, ChestType.SINGLE);
                chest.open = 0.0f;
            }
            BlockEntityCapture capture = new BlockEntityCapture();
            renderer.submit(render, new PoseStack(), capture, new CameraRenderState());
            return capture.quads.isEmpty()
                    ? VoxelMeshBuilder.NO_QUADS
                    : capture.quads.toArray(VoxelMeshBuilder.Quad[]::new);
        } catch (RuntimeException | LinkageError exception) {
            return VoxelMeshBuilder.NO_QUADS;
        }
    }

    private static @Nullable Identifier texture(RenderType type) {
        try {
            Map<String, Object> textures =
                    ((RenderSetupAccessor)
                                    (Object) ((RenderTypeAccessor) (Object) type).pocket$state())
                            .pocket$textures();
            Object binding = textures.get("Sampler0");
            if (binding == null && !textures.isEmpty())
                binding = textures.values().iterator().next();
            return binding == null ? null : ((TextureBindingAccessor) binding).pocket$location();
        } catch (RuntimeException | LinkageError exception) {
            return null;
        }
    }

    @Override
    public <S> void submitModel(
            Model<? super S> model,
            S state,
            PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            @Nullable TextureAtlasSprite sprite,
            int outlineColor,
            ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay) {
        Identifier texture = sprite != null ? sprite.atlasLocation() : texture(renderType);
        if (texture == null) return;
        Collector collector = new Collector(MapTextures.slot(texture), tintedColor);
        VertexConsumer consumer = sprite != null ? sprite.wrap(collector) : collector;
        model.setupAnim(state);
        model.renderToBuffer(poseStack, consumer, lightCoords, overlayCoords, tintedColor);
    }

    /** Collects model polygons (four vertices each) as map quads. */
    private final class Collector implements VertexConsumer {
        private final int texture;
        private final int color;
        private final float[] pos = new float[12];
        private final float[] uv = new float[8];
        private float nx, ny, nz;
        private int count;

        Collector(int texture, int color) {
            this.texture = texture;
            this.color = color;
        }

        @Override
        public void addVertex(
                float x,
                float y,
                float z,
                int color,
                float u,
                float v,
                int overlayCoords,
                int lightCoords,
                float nx,
                float ny,
                float nz) {
            addVertex(x, y, z);
            setUv(u, v);
            setNormal(nx, ny, nz);
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if (count == 4) count = 0;
            pos[count * 3] = x;
            pos[count * 3 + 1] = y;
            pos[count * 3 + 2] = z;
            count++;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            if (count > 0) {
                uv[(count - 1) * 2] = u;
                uv[(count - 1) * 2 + 1] = v;
            }
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            nx = x;
            ny = y;
            nz = z;
            if (count == 4) finishQuad();
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }

        private void finishQuad() {
            count = 0;
            float[] p = pos.clone();
            float[] t = uv.clone();
            // Front faces wind counter-clockwise around their normal.
            float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
            float bx = p[6] - p[0], by = p[7] - p[1], bz = p[8] - p[2];
            float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
            if (cx * nx + cy * ny + cz * nz < 0.0f) {
                swap(p, 3, 9, 3);
                swap(t, 2, 6, 2);
            }
            Direction direction = Direction.getApproximateNearest(nx, ny, nz);
            int face = direction.ordinal();
            int cull = onBoundary(p, direction) ? face : -1;
            quads.add(
                    new VoxelMeshBuilder.Quad(
                            p,
                            t,
                            -1,
                            true,
                            face,
                            cull,
                            VoxelMeshBuilder.LAYER_CUTOUT,
                            texture,
                            color));
        }
    }

    /** Swaps vertex 1 and 3 ({@code stride} values each, at {@code a} and {@code b}). */
    private static void swap(float[] values, int a, int b, int stride) {
        for (int i = 0; i < stride; i++) {
            float tmp = values[a + i];
            values[a + i] = values[b + i];
            values[b + i] = tmp;
        }
    }

    /** Whether a face lies on the block's side it points out of, so neighbors can hide it. */
    private static boolean onBoundary(float[] p, Direction direction) {
        int axis = direction.getAxis().ordinal();
        float edge = direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0f : 0.0f;
        for (int v = 0; v < 4; v++) {
            if (Math.abs(p[v * 3 + axis] - edge) > EDGE) return false;
        }
        return true;
    }

    @Override
    public OrderedSubmitNodeCollector order(int order) {
        return this;
    }

    @Override
    public void submitShadow(
            PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {}

    @Override
    public void submitNameTag(
            PoseStack poseStack,
            @Nullable Vec3 nameTagAttachment,
            int offset,
            Component name,
            boolean seeThrough,
            int lightCoords,
            CameraRenderState camera) {}

    @Override
    public void submitText(
            PoseStack poseStack,
            float x,
            float y,
            FormattedCharSequence string,
            boolean dropShadow,
            Font.DisplayMode displayMode,
            int lightCoords,
            int color,
            int backgroundColor,
            int outlineColor) {}

    @Override
    public void submitFlame(
            PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {}

    @Override
    public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {}

    @Override
    public void submitMovingBlock(
            PoseStack poseStack, MovingBlockRenderState movingBlockRenderState, int outlineColor) {}

    @Override
    public void submitBlockModel(
            PoseStack poseStack,
            RenderType renderType,
            List<BlockStateModelPart> parts,
            int[] tintLayers,
            int lightCoords,
            int overlayCoords,
            int outlineColor) {}

    @Override
    public void submitBreakingBlockModel(
            PoseStack poseStack, List<BlockStateModelPart> parts, int progress) {}

    @Override
    public void submitShapeOutline(
            PoseStack poseStack,
            VoxelShape shape,
            RenderType renderType,
            int color,
            float width,
            boolean afterTerrain) {}

    @Override
    public void submitItem(
            PoseStack poseStack,
            ItemDisplayContext displayContext,
            int lightCoords,
            int overlayCoords,
            int outlineColor,
            int[] tintLayers,
            List<BakedQuad> quads,
            ItemStackRenderState.FoilType foilType) {}

    @Override
    public void submitCustomGeometry(
            PoseStack poseStack,
            RenderType renderType,
            SubmitNodeCollector.CustomGeometryRenderer customGeometryRenderer) {}

    @Override
    public void submitQuadParticleGroup(QuadParticleRenderState particles) {}

    @Override
    public void submitGizmoPrimitives(
            DrawableGizmoPrimitives.Group group, CameraRenderState camera, boolean onTop) {}
}
