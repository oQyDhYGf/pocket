package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** The "Previous Output" label moves down with the command box when it grows. */
@Mixin(AbstractCommandBlockEditScreen.class)
public abstract class CommandBlockScreenMixin {
    @Shadow protected EditBox commandEdit;

    @ModifyConstant(method = "extractRenderState", constant = @Constant(intValue = 75))
    private int pocket$belowCommand(int original) {
        return commandEdit == null
                ? original
                : original + Math.max(0, commandEdit.getHeight() - 20);
    }
}
