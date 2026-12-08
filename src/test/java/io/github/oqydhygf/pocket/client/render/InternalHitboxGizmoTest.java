package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.LineGizmo;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class InternalHitboxGizmoTest {
    @Test
    void adjacentCellsKeepTheirSharedBoundaryWithoutDuplicatingItsEdges() {
        var boxes = List.of(new AABB(0, 0, 0, 0.5, 1, 1), new AABB(0.5, 0, 0, 1, 1, 1));
        var gizmo = new InternalHitboxGizmo(boxes, new BlockPos(-3, 5, 8), 0x80123456, 3);
        assertEquals(20, gizmo.edges.size());
        assertTrue(
                gizmo.edges.contains(
                        new InternalHitboxGizmo.Edge(new Vec3(-2.5, 5, 8), new Vec3(-2.5, 6, 8))));
        var probe = new Lines();
        gizmo.emit(probe, 0.5F);
        assertEquals(20, probe.lines.size());
        assertEquals(0x40123456, probe.lines.getFirst().color());
        assertEquals(3, probe.lines.getFirst().width());
    }

    @Test
    void fullyInternalEdgesOfAThreeDimensionalGridAreNotSimplifiedAway() {
        var boxes = new ArrayList<AABB>();
        for (int x = 0; x < 2; x++)
            for (int y = 0; y < 2; y++)
                for (int z = 0; z < 2; z++)
                    boxes.add(
                            new AABB(
                                    x / 2.0,
                                    y / 2.0,
                                    z / 2.0,
                                    (x + 1) / 2.0,
                                    (y + 1) / 2.0,
                                    (z + 1) / 2.0));
        var gizmo = new InternalHitboxGizmo(boxes, BlockPos.ZERO, 0xFFFFFFFF, 1);
        assertEquals(54, gizmo.edges.size());
        assertTrue(
                gizmo.edges.contains(
                        new InternalHitboxGizmo.Edge(
                                new Vec3(0.5, 0.5, 0), new Vec3(0.5, 0.5, 0.5))));
    }

    private static final class Lines implements GizmoPrimitives {
        final List<LineGizmo> lines = new ArrayList<>();

        @Override
        public void addLine(Vec3 from, Vec3 to, int color, float width) {
            lines.add(new LineGizmo(from, to, color, width));
        }

        @Override
        public void addPoint(Vec3 point, int color, float size) {
            fail("Unexpected point");
        }

        @Override
        public void addText(Vec3 point, String text, TextGizmo.Style style) {
            fail("Unexpected text");
        }

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            fail("Unexpected quad");
        }

        @Override
        public void addTriangleFan(Vec3[] vertices, int color) {
            fail("Unexpected fan");
        }
    }
}
