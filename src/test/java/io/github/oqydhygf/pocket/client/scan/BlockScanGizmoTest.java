package io.github.oqydhygf.pocket.client.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.BitSet;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class BlockScanGizmoTest {
    @Test
    void mergedLinesPreserveEveryCubeEdgeWithoutDuplicates() {
        BitSet marks = new BitSet(4096);
        marks.set(BlockScanGizmo.index(0, 0, 0));
        marks.set(BlockScanGizmo.index(1, 0, 0));
        marks.set(BlockScanGizmo.index(15, 15, 15));
        marks.set(BlockScanGizmo.index(2, 5, 8));
        Set<String> expected = unitEdges(marks);
        Probe actual = new Probe();
        new BlockScanGizmo(0, 0, 0, BlockScanGizmo.mesh(marks), 0xFFFF55FF, 1.5F, new int[0], 0)
                .emit(actual, .5F);
        assertEquals(expected, actual.edges);
        assertEquals(expected.size(), actual.unitEdges);
        assertEquals(127, actual.alpha);
        assertTrue(actual.lines < actual.unitEdges);
    }

    @Test
    void fullSectionHasAll4096OutlinesWithOnly867LineSubmissions() {
        BitSet marks = new BitSet(4096);
        marks.set(0, 4096);
        int[] mesh = BlockScanGizmo.mesh(marks);
        assertEquals(867, mesh.length);
        Probe actual = new Probe();
        new BlockScanGizmo(0, 0, 0, mesh, 0xFFFF55FF, 1.5F, new int[0], 0).emit(actual, 1);
        assertEquals(unitEdges(marks), actual.edges);
        assertEquals(actual.edges.size(), actual.unitEdges);
        assertEquals(255, actual.alpha);
    }

    @Test
    void mergedFacesCoverExactlyTheBoundaryBetweenMarkedAndUnmarkedCells() {
        BitSet marks = new BitSet(4096);
        Random random = new Random(7);
        for (int i = 0; i < 4096; i++) if (random.nextInt(5) == 0) marks.set(i);
        for (int x = 3; x < 9; x++)
            for (int y = 0; y < 16; y++)
                for (int z = 4; z < 12; z++) marks.set(BlockScanGizmo.index(x, y, z));
        int[] faces = BlockScanGizmo.faces(marks);
        QuadProbe probe = new QuadProbe();
        new BlockScanGizmo(
                        16, -64, 32, BlockScanGizmo.mesh(marks), 0xFFFF55FF, 2, faces, 0x40FF55FF)
                .emit(probe, 0.5F);
        assertEquals(boundaryFaces(marks), probe.unitFaces);
        assertEquals(faces.length, probe.quads);
        assertEquals(0x20, probe.fillAlpha);
        BitSet solid = new BitSet(4096);
        for (int x = 3; x < 9; x++)
            for (int y = 0; y < 16; y++)
                for (int z = 4; z < 12; z++) solid.set(BlockScanGizmo.index(x, y, z));
        assertEquals(6, BlockScanGizmo.faces(solid).length, "Coplanar faces must be merged");

        BitSet full = new BitSet(4096);
        full.set(0, 4096);
        assertEquals(6, BlockScanGizmo.faces(full).length, "A full section is six rectangles");
        assertEquals(0, BlockScanGizmo.faces(new BitSet()).length);
    }

    /** Unit faces as "axis,plane,u,v" in section-local coordinates, by brute force. */
    private static Set<String> boundaryFaces(BitSet marks) {
        Set<String> faces = new HashSet<>();
        for (int x = 0; x <= 16; x++)
            for (int y = 0; y <= 16; y++)
                for (int z = 0; z <= 16; z++) {
                    boolean here = cell(marks, x, y, z);
                    if (y < 16 && z < 16 && here != cell(marks, x - 1, y, z))
                        faces.add("0," + x + "," + y + "," + z);
                    if (x < 16 && z < 16 && here != cell(marks, x, y - 1, z))
                        faces.add("1," + y + "," + x + "," + z);
                    if (x < 16 && y < 16 && here != cell(marks, x, y, z - 1))
                        faces.add("2," + z + "," + x + "," + y);
                }
        return faces;
    }

    private static boolean cell(BitSet marks, int x, int y, int z) {
        return x >= 0
                && y >= 0
                && z >= 0
                && x < 16
                && y < 16
                && z < 16
                && marks.get(BlockScanGizmo.index(x, y, z));
    }

    private static final class QuadProbe implements GizmoPrimitives {
        final Set<String> unitFaces = new HashSet<>();
        int quads, fillAlpha;

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            quads++;
            fillAlpha = color >>> 24;
            double minX = Math.min(a.x, c.x) - 16, maxX = Math.max(a.x, c.x) - 16;
            double minY = Math.min(a.y, c.y) + 64, maxY = Math.max(a.y, c.y) + 64;
            double minZ = Math.min(a.z, c.z) - 32, maxZ = Math.max(a.z, c.z) - 32;
            int axis = minX == maxX ? 0 : minY == maxY ? 1 : 2;
            assertTrue(
                    (minX == maxX ? 1 : 0) + (minY == maxY ? 1 : 0) + (minZ == maxZ ? 1 : 0) == 1,
                    "Each face must be planar and axis-aligned");
            for (int x = (int) minX; x < (axis == 0 ? minX + 1 : maxX); x++)
                for (int y = (int) minY; y < (axis == 1 ? minY + 1 : maxY); y++)
                    for (int z = (int) minZ; z < (axis == 2 ? minZ + 1 : maxZ); z++) {
                        String face =
                                switch (axis) {
                                    case 0 -> "0," + x + "," + y + "," + z;
                                    case 1 -> "1," + y + "," + x + "," + z;
                                    default -> "2," + z + "," + x + "," + y;
                                };
                        assertTrue(unitFaces.add(face), "Faces must not overlap: " + face);
                    }
        }

        @Override
        public void addLine(Vec3 from, Vec3 to, int color, float width) {
            assertEquals(2, width);
        }

        @Override
        public void addPoint(Vec3 p, int c, float s) {
            fail("Unexpected point");
        }

        @Override
        public void addTriangleFan(Vec3[] v, int c) {
            fail("Unexpected fan");
        }

        @Override
        public void addText(Vec3 p, String t, TextGizmo.Style s) {
            fail("Unexpected label");
        }
    }

    private static Set<String> unitEdges(BitSet marks) {
        Set<String> edges = new HashSet<>();
        for (int i = marks.nextSetBit(0); i >= 0; i = marks.nextSetBit(i + 1)) {
            int x = i & 15, y = i >> 8, z = i >> 4 & 15;
            for (int a = 0; a <= 1; a++)
                for (int b = 0; b <= 1; b++) {
                    edges.add(x + "," + (y + a) + "," + (z + b) + ",0");
                    edges.add((x + a) + "," + y + "," + (z + b) + ",1");
                    edges.add((x + a) + "," + (y + b) + "," + z + ",2");
                }
        }
        return edges;
    }

    private static final class Probe implements GizmoPrimitives {
        final Set<String> edges = new HashSet<>();
        int lines, unitEdges, alpha;

        @Override
        public void addLine(Vec3 from, Vec3 to, int color, float width) {
            int axis = from.x != to.x ? 0 : from.y != to.y ? 1 : 2;
            int length = (int) from.distanceTo(to);
            assertTrue(length > 0);
            assertEquals(length, from.distanceTo(to), .000001);
            assertEquals(1.5F, width);
            for (int i = 0; i < length; i++) {
                edges.add(
                        (int) (from.x + (axis == 0 ? i : 0))
                                + ","
                                + (int) (from.y + (axis == 1 ? i : 0))
                                + ","
                                + (int) (from.z + (axis == 2 ? i : 0))
                                + ","
                                + axis);
                unitEdges++;
            }
            lines++;
            alpha = color >>> 24;
        }

        @Override
        public void addPoint(Vec3 p, int c, float s) {
            fail("Unexpected point");
        }

        @Override
        public void addTriangleFan(Vec3[] v, int c) {
            fail("Unexpected fill");
        }

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            fail("Unexpected fill");
        }

        @Override
        public void addText(Vec3 p, String t, TextGizmo.Style s) {
            fail("Unexpected label");
        }
    }
}
