package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.MiningGuard;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Refuses to break the blocks the Wall and Floor helpers protect. */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {
    @Inject(method = "startDestroyBlock", at = @At("HEAD"), cancellable = true)
    private void pocket$guardStart(
            BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> callback) {
        if (MiningGuard.refuses(pos)) callback.setReturnValue(false);
    }

    @Inject(method = "continueDestroyBlock", at = @At("HEAD"), cancellable = true)
    private void pocket$guardContinue(
            BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> callback) {
        if (!MiningGuard.refuses(pos)) return;
        // A break already under way (started before the helper was on) must stop, too.
        ((MultiPlayerGameMode) (Object) this).stopDestroyBlock();
        callback.setReturnValue(false);
    }
}
