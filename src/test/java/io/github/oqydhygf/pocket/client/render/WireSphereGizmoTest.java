package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class WireSphereGizmoTest {
    @Test
    void cachedGeometryKeepsStyleChangesAndDifferentOriginsIndependent() {
        Vec3 origin = new Vec3(-2, 7, 3);
        Probe original = new Probe(origin, 4, 1.5F);
        new WireSphereGizmo(origin, 4, 0xFFFFAA52, 32, 4, 1.5F, 0).emit(original, 1);
        assertEquals(224, original.lines);
        Probe edited = new Probe(origin, 4, 3.75F);
        new WireSphereGizmo(origin, 4, 0x80112233, 32, 4, 3.75F, 0).emit(edited, 0.5F);
        assertEquals(64, edited.alpha);
        Vec3 moved = origin.add(10, -1, 3);
        Probe translated = new Probe(moved, 9, 2.5F);
        new WireSphereGizmo(moved, 9, 0xFFFFFFFF, 32, 4, 2.5F, 0).emit(translated, 1);
        Probe restored = new Probe(origin, 4, 1.5F);
        new WireSphereGizmo(origin, 4, 0xFFFFAA52, 32, 4, 1.5F, 0).emit(restored, 1);
        assertEquals(255, restored.alpha);
        assertEquals(original.lines, restored.lines);
    }

    @Test
    void densityAndThicknessChangeLinesWithoutChangingTheRadiusOrFade() {
        Vec3 origin = new Vec3(10, -5, 3);
        Probe sparse = new Probe(origin, 8, 1.5F);
        Probe dense = new Probe(origin, 8, 3.25F);
        new WireSphereGizmo(origin, 8, 0xFFFFAA52, 32, 2, 1.5F, 0).emit(sparse, 0.5F);
        new WireSphereGizmo(origin, 8, 0xFFFFAA52, 32, 10, 3.25F, 0).emit(dense, 0.5F);
        assertTrue(sparse.lines > 0);
        assertTrue(dense.lines > sparse.lines * 4);
        assertEquals(sparse.alpha, dense.alpha);
        assertTrue(dense.alpha >= 126 && dense.alpha <= 128);
    }

    @Test
    void facesFormAClosedShellOnTheSphereThatFadesWithTheOutline() {
        Vec3 origin = new Vec3(3, 70, -8);
        int[] quads = {0};
        int[] lines = {0};
        new WireSphereGizmo(origin, 5, 0xFFFFAA52, 32, 4, 2, 0x40FFAA52)
                .emit(
                        new GizmoPrimitives() {
                            @Override
                            public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
                                for (Vec3 corner : new Vec3[] {a, b, c, d})
                                    assertEquals(5, corner.distanceTo(origin), 0.000001);
                                assertEquals(0x20, color >>> 24);
                                quads[0]++;
                            }

                            @Override
                            public void addLine(Vec3 from, Vec3 to, int color, float width) {
                                lines[0]++;
                            }

                            @Override
                            public void addPoint(Vec3 position, int color, float size) {
                                fail("Unexpected point");
                            }

                            @Override
                            public void addTriangleFan(Vec3[] vertices, int color) {
                                fail("Unexpected fan");
                            }

                            @Override
                            public void addText(Vec3 position, String text, TextGizmo.Style style) {
                                fail("Unexpected label");
                            }
                        },
                        0.5F);
        assertEquals(16 * 32, quads[0], "Sixteen latitude bands of 32 quads");
        assertEquals(224, lines[0], "Faces must not change the wire grid");
    }

    @Test
    void movingSpheresKeepTheGeometryCacheBounded() {
        WireSphereGizmo.clearGeometryCache();
        // An interpolated mob sphere has a new center every frame; use the densest settings.
        for (int frame = 0; frame < 2_000; frame++) {
            Vec3 center = new Vec3(frame * 0.01, 64, 0);
            Probe probe = new Probe(center, 16, 1.5F);
            new WireSphereGizmo(center, 16, 0xFFFFAA52, 64, 16, 1.5F, 0).emit(probe, 1);
            assertEquals(64 * 31, probe.lines);
        }
        assertTrue(
                WireSphereGizmo.cachedVertices() <= WireSphereGizmo.MAX_CACHED_VERTICES,
                () -> "cached vertices: " + WireSphereGizmo.cachedVertices());
        assertTrue(WireSphereGizmo.cachedSpheres() < WireSphereGizmo.MAX_CACHED_SPHERES);

        WireSphereGizmo.clearGeometryCache();
        for (int frame = 0; frame < 2_000; frame++) {
            Vec3 center = new Vec3(0, 64, frame * 0.01);
            new WireSphereGizmo(center, 3, 0xFFFFAA52, 12, 2, 1.5F, 0)
                    .emit(new Probe(center, 3, 1.5F), 1);
        }
        assertEquals(WireSphereGizmo.MAX_CACHED_SPHERES, WireSphereGizmo.cachedSpheres());
        assertEquals(WireSphereGizmo.MAX_CACHED_SPHERES * 36, WireSphereGizmo.cachedVertices());
        WireSphereGizmo.clearGeometryCache();
        assertEquals(0, WireSphereGizmo.cachedVertices());
    }

    private static final class Probe implements GizmoPrimitives {
        final Vec3 origin;
        final double radius;
        final float thickness;
        int lines;
        int alpha;

        Probe(Vec3 origin, double radius, float thickness) {
            this.origin = origin;
            this.radius = radius;
            this.thickness = thickness;
        }

        @Override
        public void addLine(Vec3 from, Vec3 to, int color, float width) {
            assertEquals(radius, from.distanceTo(origin), 0.000001);
            assertEquals(radius, to.distanceTo(origin), 0.000001);
            assertTrue(from.distanceToSqr(to) > 0);
            assertEquals(thickness, width);
            lines++;
            alpha = color >>> 24;
        }

        @Override
        public void addPoint(Vec3 position, int color, float size) {
            fail("Unexpected point");
        }

        @Override
        public void addTriangleFan(Vec3[] vertices, int color) {
            fail("Unexpected fill");
        }

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            fail("Unexpected fill");
        }

        @Override
        public void addText(Vec3 position, String text, TextGizmo.Style style) {
            fail("Unexpected label");
        }
    }
}
