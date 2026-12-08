package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adds a shared waypoint when its chat link is clicked, without contacting the server. */
@Mixin(ChatScreen.class)
public abstract class ChatScreenWaypointMixin {
    @Inject(method = "handleComponentClicked", at = @At("HEAD"), cancellable = true)
    private void pocket$addSharedWaypoint(
            Style clicked, boolean allowInsertions, CallbackInfoReturnable<Boolean> cir) {
        if (!allowInsertions && WaypointShare.handleClick(clicked.getClickEvent())) {
            cir.setReturnValue(true);
        }
    }
}
