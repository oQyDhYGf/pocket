package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.LineGizmo;
import net.minecraft.gizmos.PointGizmo;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

final class PreparedGeometryGameTest {
    static void assertNativeMatches(
            List<SimpleGizmoCollector.GizmoInstance> actual,
            List<SimpleGizmoCollector.GizmoInstance> logical) {
        for (boolean onTop : new boolean[] {false, true}) {
            var prepared = new DrawableGizmoPrimitives();
            var expected = new DrawableGizmoPrimitives();
            for (var instance : actual)
                if (instance.isAlwaysOnTop() == onTop) instance.gizmo().emit(prepared, 1);
            for (var instance : logical)
                if (instance.isAlwaysOnTop() == onTop) instance.gizmo().emit(expected, 1);
            check(
                    groups(prepared).equals(groups(expected)),
                    "Actual batched output must match every logical native primitive and visibility group");
        }
    }

    static void verify() {
        List<Gizmo> originals =
                List.of(
                        new CuboidGizmo(
                                new AABB(-2, 3, 1, 2, 5, 4),
                                GizmoStyle.strokeAndFill(0xFF123456, 2.5F, 0x80112233),
                                true),
                        new LineGizmo(Vec3.ZERO, new Vec3(1, 2, 3), 0x81123456, 3.25F),
                        new PointGizmo(Vec3.ZERO, 0xFFABCDEF, 4.5F),
                        new TextGizmo(
                                Vec3.ZERO,
                                "Test",
                                TextGizmo.Style.forColorAndCentered(0xFF123456).withScale(0.4F)));
        var prepared = new PreparedGizmo(originals);
        for (float alpha : new float[] {1, 0.5F, 0, 1}) {
            var actual = new DrawableGizmoPrimitives();
            var expected = new DrawableGizmoPrimitives();
            check(
                    actual instanceof PreparedGizmo.Sink,
                    "Native prepared-geometry bridge must be installed");
            new LineReservation(0xFFFFFFFF, 100).emit(actual, alpha);
            // Duplicate translucent commands are intentional: their multiplicity must survive.
            for (int repeat = 0; repeat < 2; repeat++) {
                for (Gizmo original : originals) original.emit(expected, alpha);
                prepared.emit(actual, alpha);
            }
            check(
                    groups(actual).equals(groups(expected)),
                    "Prepared native groups must exactly match vanilla order, duplicates, alpha, widths, fills, text and opacity routing");
        }
    }

    private static List<DrawableGizmoPrimitives.Group> groups(DrawableGizmoPrimitives primitives) {
        var groups = new ArrayList<DrawableGizmoPrimitives.Group>();
        var collector =
                (SubmitNodeCollector)
                        Proxy.newProxyInstance(
                                SubmitNodeCollector.class.getClassLoader(),
                                new Class<?>[] {SubmitNodeCollector.class},
                                (proxy, method, arguments) -> {
                                    if (method.getName().equals("submitGizmoPrimitives")) {
                                        groups.add((DrawableGizmoPrimitives.Group) arguments[0]);
                                        return null;
                                    }
                                    throw new AssertionError(
                                            "Unexpected native submission: " + method);
                                });
        primitives.submit(collector, new CameraRenderState(), false);
        return groups;
    }
}
