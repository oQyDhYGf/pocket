package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Turns waypoints shared in chat into links that add them. Only the displayed text changes: the
 * message's signature and report data stay as received.
 */
@Mixin(ChatComponent.class)
public abstract class ChatComponentWaypointMixin {
    @ModifyVariable(
            method =
                    "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0)
    private Component pocket$linkWaypoints(Component contents) {
        try {
            return WaypointShare.decorate(contents);
        } catch (RuntimeException exception) {
            return contents;
        }
    }
}
