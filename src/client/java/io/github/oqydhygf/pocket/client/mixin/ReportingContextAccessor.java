package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ReportingContext.class)
public interface ReportingContextAccessor {
    @Accessor("environment")
    ReportEnvironment pocket$environment();
}
