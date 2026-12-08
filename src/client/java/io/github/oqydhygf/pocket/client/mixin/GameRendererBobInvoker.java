package io.github.oqydhygf.pocket.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * The camera shake the world is drawn with (view bobbing, hurt tilt), so on-screen markers can be
 * projected exactly where their world position appears instead of drifting while walking.
 */
@Mixin(GameRenderer.class)
public interface GameRendererBobInvoker {
    @Invoker("bobView")
    void pocket$bobView(CameraRenderState camera, PoseStack poseStack);

    @Invoker("bobHurt")
    void pocket$bobHurt(CameraRenderState camera, PoseStack poseStack);
}
