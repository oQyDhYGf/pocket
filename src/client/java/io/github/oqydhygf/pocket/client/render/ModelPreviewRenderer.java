package io.github.oqydhygf.pocket.client.render;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.FoliageColor;
import net.minecraft.world.level.GrassColor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Draws {@link ModelPreviewRenderState}s: the real model, lit like an inventory item. */
public final class ModelPreviewRenderer extends PictureInPictureRenderer<ModelPreviewRenderState> {
    private int guiScale = 1;

    @Override
    public Class<ModelPreviewRenderState> getRenderStateClass() {
        return ModelPreviewRenderState.class;
    }

    @Override
    public void prepare(
            ModelPreviewRenderState state,
            GuiRenderState guiRenderState,
            FeatureRenderDispatcher features,
            int guiScale) {
        this.guiScale = guiScale;
        super.prepare(state, guiRenderState, features, guiScale);
    }

    @Override
    protected float getTranslateY(int height, int guiScale) {
        return height / 2.0F;
    }

    @Override
    protected void renderToTexture(
            ModelPreviewRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
        Minecraft client = Minecraft.getInstance();
        client.gameRenderer
                .lighting()
                .setupFor(
                        state.entity() != null
                                ? Lighting.Entry.ENTITY_IN_UI
                                : Lighting.Entry.ITEMS_3D);
        // GUI space points down; turn the model upright, then to the viewer's angle.
        poseStack.mulPose(new Quaternionf().rotateZ((float) Math.PI));
        poseStack.mulPose(new Quaternionf().rotateX(-state.pitch()));
        poseStack.mulPose(new Quaternionf().rotateY(state.yaw()));
        Vec3 center = state.frame().getCenter();
        poseStack.translate(-center.x, -center.y, -center.z);
        if (state.block() != null && state.block().getRenderShape() == RenderShape.MODEL) {
            var block = new LitBlock();
            block.blockState = state.block();
            collector.submitMovingBlock(poseStack, block, 0);
        }
        if (state.entity() != null) {
            // Billboards (orbs, thrown items) face the viewer: the inverse of the model's turn,
            // then half a turn, as vanilla's GUI entity renderer sets its camera.
            var camera = new CameraRenderState();
            camera.orientation =
                    new Quaternionf()
                            .rotateY(-state.yaw())
                            .rotateX(state.pitch())
                            .rotateY((float) Math.PI);
            client.getEntityRenderDispatcher()
                    .submit(state.entity(), camera, 0, 0, 0, poseStack, collector);
        }
        if (state.lines().isEmpty()) return;
        // The lines shader is built for the world: it shrinks toward the camera, fogs by
        // distance and sizes lines by the window, none of which fits this texture, so edges went
        // missing depending on where they sat. Lines here are thin quads facing the viewer,
        // built in texture space and still depth-tested against the model.
        Matrix4f transform = new Matrix4f(poseStack.last().pose());
        float half = Math.max(1, Math.round(guiScale * 0.6F)) / 2.0F;
        float lift = 2.0F * Math.max(1, guiScale);
        List<float[]> quads = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        Vector3f a = new Vector3f(), b = new Vector3f();
        for (var line : state.lines()) {
            transform.transformPosition(
                    (float) line.from().x, (float) line.from().y, (float) line.from().z, a);
            transform.transformPosition(
                    (float) line.to().x, (float) line.to().y, (float) line.to().z, b);
            // Edges lie exactly on the model's faces; lift them a hair toward the viewer.
            a.z += lift;
            b.z += lift;
            float dx = b.x - a.x, dy = b.y - a.y;
            float length = (float) Math.hypot(dx, dy);
            // Seen end-on, an edge is a dot.
            float ux = length < 1.0E-4F ? 1 : dx / length, uy = length < 1.0E-4F ? 0 : dy / length;
            float nx = -uy * half, ny = ux * half;
            float ex = ux * half, ey = uy * half;
            quads.add(
                    new float[] {
                        a.x - ex + nx,
                        a.y - ey + ny,
                        a.z,
                        a.x - ex - nx,
                        a.y - ey - ny,
                        a.z,
                        b.x + ex - nx,
                        b.y + ey - ny,
                        b.z,
                        b.x + ex + nx,
                        b.y + ey + ny,
                        b.z
                    });
            colors.add(line.color());
        }
        collector.submitCustomGeometry(
                new PoseStack(),
                RenderTypes.debugQuads(),
                (pose, consumer) -> {
                    for (int i = 0; i < quads.size(); i++) {
                        float[] quad = quads.get(i);
                        int color = colors.get(i);
                        for (int corner = 0; corner < 4; corner++)
                            consumer.addVertex(
                                            pose,
                                            quad[corner * 3],
                                            quad[corner * 3 + 1],
                                            quad[corner * 3 + 2])
                                    .setColor(color);
                    }
                });
    }

    @Override
    protected String getTextureLabel() {
        return "pocket model preview";
    }

    /** A block alone in full light, tinted like the default plains biome. */
    private static final class LitBlock extends MovingBlockRenderState {
        @Override
        public int getBrightness(LightLayer layer, BlockPos pos) {
            return 15;
        }

        @Override
        public int getRawBrightness(BlockPos pos, int darkening) {
            return 15;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (resolver == BiomeColors.GRASS_COLOR_RESOLVER) return GrassColor.getDefaultColor();
            if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) return FoliageColor.FOLIAGE_DEFAULT;
            if (resolver == BiomeColors.WATER_COLOR_RESOLVER) return 0xFF3F76E4;
            return -1;
        }
    }
}
