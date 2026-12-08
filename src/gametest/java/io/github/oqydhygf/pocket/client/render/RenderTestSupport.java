package io.github.oqydhygf.pocket.client.render;

import java.util.List;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.LineGizmo;
import net.minecraft.gizmos.PointGizmo;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;

/**
 * Inspect logical commands independently of submission batching. Primitive parity is tested too.
 */
final class RenderTestSupport {
    private RenderTestSupport() {}

    static List<SimpleGizmoCollector.GizmoInstance> logical(
            List<SimpleGizmoCollector.GizmoInstance> submitted) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            for (var instance : submitted) append(instance.gizmo(), instance.isAlwaysOnTop());
        }
        var logical = collector.drainGizmos();
        PreparedGeometryGameTest.assertNativeMatches(submitted, logical);
        return logical;
    }

    private static void append(Gizmo gizmo, boolean onTop) {
        if (gizmo instanceof LineReservation) return;
        if (gizmo instanceof PreparedGizmo prepared) {
            for (Gizmo original : prepared.originals()) append(original, onTop);
        } else if (gizmo instanceof HistoryGizmo history) {
            history.forEachVisible(prepared -> append(prepared, onTop));
        } else if (gizmo instanceof ExposureGizmo exposure) {
            exposure.emit(
                    new GizmoPrimitives() {
                        @Override
                        public void addLine(Vec3 from, Vec3 to, int color, float width) {
                            append(new LineGizmo(from, to, color, width), onTop);
                        }

                        @Override
                        public void addPoint(Vec3 position, int color, float size) {
                            append(new PointGizmo(position, color, size), onTop);
                        }

                        @Override
                        public void addText(Vec3 position, String text, TextGizmo.Style style) {
                            append(new TextGizmo(position, text, style), onTop);
                        }

                        @Override
                        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
                            throw new AssertionError("Unexpected exposure quad");
                        }

                        @Override
                        public void addTriangleFan(Vec3[] vertices, int color) {
                            throw new AssertionError("Unexpected exposure fan");
                        }
                    },
                    1);
        } else {
            var properties = Gizmos.addGizmo(gizmo);
            if (onTop) properties.setAlwaysOnTop();
        }
    }
}
