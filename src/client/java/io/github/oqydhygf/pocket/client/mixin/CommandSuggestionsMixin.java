package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.screen.WrapsLines;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Suggestions for a wrapped command box open under its last line instead of a fixed height. */
@Mixin(CommandSuggestions.class)
public abstract class CommandSuggestionsMixin {
    @Shadow @Final private EditBox input;

    @ModifyConstant(
            method = {"showSuggestions", "extractUsage"},
            constant = @Constant(intValue = 72))
    private int pocket$belowWrappedBox(int original) {
        return input instanceof WrapsLines wraps && wraps.pocket$wrapped()
                ? input.getBottom() + 2
                : original;
    }
}
