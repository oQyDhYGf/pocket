package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.render.PreparedGizmo;
import java.util.ArrayList;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.util.ARGB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Only mod-owned prepared gizmos use this append path; vanilla rendering stays unchanged. */
@Mixin(DrawableGizmoPrimitives.class)
public abstract class PreparedGizmoSinkMixin implements PreparedGizmo.Sink {
    @Shadow @Final private DrawableGizmoPrimitives.Group opaque;
    @Shadow @Final private DrawableGizmoPrimitives.Group translucent;
    @Shadow private boolean isEmpty;

    @Override
    public void pocket$appendPrepared(PreparedGizmo.Data data) {
        if (data.isEmpty()) return;
        data.appendTo(opaque, translucent);
        isEmpty = false;
    }

    @Override
    public void pocket$reserveLines(int color, int count) {
        var lines = (ARGB.alpha(color) < 255 ? translucent : opaque).lines();
        if (count > 0 && lines instanceof ArrayList<?> array)
            array.ensureCapacity(lines.size() + count);
    }
}
