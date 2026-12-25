package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.VoxelChunkData;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class TranslucentQuadsTest {
    private static final int STONE = 1;
    private static final int GLASS = TestAppearance.GLASS;
    private static final int WATER = TestAppearance.WATER;
    private static final int SLIME = TestAppearance.SLIME;
    private static final TestAppearance LOOK = new TestAppearance();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static VoxelMeshBuilder.BuiltMesh mesh(int[] blocks) {
        VoxelChunkData chunk =
                new VoxelChunkData(
                        0,
                        1,
                        new VoxelChunkData.Section[] {VoxelChunkData.packSection(0, blocks, null)});
        return VoxelMeshBuilder.build(chunk, null, null, null, null, LOOK);
    }

    private static int at(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    /** The quads of the batch drawn back to front, as 4 × (x, y, z). */
    private static List<float[]> sortedQuads(VoxelMeshBuilder.BuiltMesh built) {
        int first = 0;
        int count = 0;
        int[] batches = built.batches();
        for (int b = 0; b < batches.length; b += 2) {
            if (batches[b] == VoxelMeshBuilder.SORTED_KEY) {
                count = batches[b + 1];
                break;
            }
            first += batches[b + 1];
        }
        ByteBuffer buf = ByteBuffer.wrap(built.vertexBytes()).order(ByteOrder.nativeOrder());
        List<float[]> out = new ArrayList<>();
        for (int q = first; q < first + count; q++) {
            float[] quad = new float[12];
            for (int v = 0; v < 4; v++) {
                int base = q * VoxelMeshBuilder.QUAD_BYTES + v * VoxelMeshBuilder.VERTEX_BYTES;
                for (int c = 0; c < 3; c++) quad[v * 3 + c] = buf.getFloat(base + c * 4);
            }
            out.add(quad);
        }
        return out;
    }

    /**
     * Distance along the ray to where it meets the front of {@code quad}, split as the GPU draws it
     * (0-1-2, 2-3-0) and culled when facing away, or NaN when it misses.
     */
    private static double hit(float[] quad, double[] eye, double[] dir) {
        double best = Double.NaN;
        for (int[] tri : new int[][] {{0, 1, 2}, {2, 3, 0}}) {
            double[] a = vertex(quad, tri[0]), b = vertex(quad, tri[1]), c = vertex(quad, tri[2]);
            double[] e1 = minus(b, a), e2 = minus(c, a);
            double[] normal = cross(e1, e2);
            if (dot(normal, dir) >= 0) continue; // facing away: culled
            double[] p = cross(dir, e2);
            double det = dot(e1, p);
            if (Math.abs(det) < 1e-12) continue;
            double[] s = minus(eye, a);
            double u = dot(s, p) / det;
            if (u < 0 || u > 1) continue;
            double[] q = cross(s, e1);
            double v = dot(dir, q) / det;
            if (v < 0 || u + v > 1) continue;
            double t = dot(e2, q) / det;
            if (t > 1e-6 && (Double.isNaN(best) || t < best)) best = t;
        }
        return best;
    }

    /** Whether an edge of either quad meets the other quad. */
    private static boolean meet(float[] a, float[] b) {
        return edgeMeets(a, b) || edgeMeets(b, a);
    }

    private static boolean edgeMeets(float[] edges, float[] quad) {
        for (int e = 0; e < 4; e++) {
            double[] from = vertex(edges, e);
            double[] along = minus(vertex(edges, (e + 1) & 3), from);
            for (int[] tri : new int[][] {{0, 1, 2}, {2, 3, 0}}) {
                double[] a = vertex(quad, tri[0]);
                double[] e1 = minus(vertex(quad, tri[1]), a), e2 = minus(vertex(quad, tri[2]), a);
                double[] p = cross(along, e2);
                double det = dot(e1, p);
                if (Math.abs(det) < 1e-12) continue;
                double[] s = minus(from, a);
                double u = dot(s, p) / det;
                double[] q = cross(s, e1);
                double v = dot(along, q) / det;
                double t = dot(e2, q) / det;
                double eps = 1e-6;
                if (u >= -eps && v >= -eps && u + v <= 1 + eps && t >= -eps && t <= 1 + eps) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double[] vertex(float[] quad, int v) {
        return new double[] {quad[v * 3], quad[v * 3 + 1], quad[v * 3 + 2]};
    }

    private static double[] minus(double[] a, double[] b) {
        return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[] {
            a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
        };
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    /**
     * Casts rays from cameras all around (and inside) the blocks: wherever two see-through quads
     * lie on one line of sight, the farther one must draw first.
     */
    private static void assertBackToFrontAlongRays(int[] blocks, long seed) {
        VoxelMeshBuilder.BuiltMesh built = mesh(blocks);
        TranslucentQuads translucent = built.translucent();
        assertNotNull(translucent, "Overlapping see-through quads must be ordered");
        List<float[]> quads = sortedQuads(built);
        assertEquals(quads.size(), translucent.count());
        Random random = new Random(seed);
        int checked = 0;
        for (int camera = 0; camera < 80; camera++) {
            double[] eye = {
                -24 + random.nextDouble() * 64,
                -20 + random.nextDouble() * 56,
                -24 + random.nextDouble() * 64
            };
            int[] order = translucent.backToFront(translucent.viewKey(eye[0], eye[1], eye[2]));
            int[] drawnAt = new int[order.length];
            for (int i = 0; i < order.length; i++) drawnAt[order[i]] = i;
            for (int ray = 0; ray < 120; ray++) {
                // Toward somewhere among the blocks.
                double[] dir = {
                    3 + random.nextDouble() * 9 - eye[0],
                    2 + random.nextDouble() * 10 - eye[1],
                    3 + random.nextDouble() * 9 - eye[2]
                };
                List<double[]> hits = new ArrayList<>();
                for (int q = 0; q < quads.size(); q++) {
                    double t = hit(quads.get(q), eye, dir);
                    if (!Double.isNaN(t)) hits.add(new double[] {t, q});
                }
                hits.sort((a, b) -> Double.compare(a[0], b[0]));
                for (int h = 1; h < hits.size(); h++) {
                    double[] near = hits.get(h - 1), far = hits.get(h);
                    int nearQuad = (int) near[1], farQuad = (int) far[1];
                    if (far[0] - near[0] < 1e-4) continue;
                    // Quads that cross (a fluid's inset side and the full one beside it, in the
                    // corner between them) are each in front of the other somewhere; quads that
                    // touch only meet along an edge.
                    if (meet(quads.get(nearQuad), quads.get(farQuad))) continue;
                    checked++;
                    assertTrue(
                            drawnAt[farQuad] < drawnAt[nearQuad],
                            "Seen from "
                                    + eye[0]
                                    + ", "
                                    + eye[1]
                                    + ", "
                                    + eye[2]
                                    + ", a quad behind another must draw first: "
                                    + Arrays.toString(quads.get(farQuad))
                                    + " behind "
                                    + Arrays.toString(quads.get(nearQuad)));
                }
            }
        }
        assertTrue(checked > 1000, "The rays must see quads behind quads: " + checked);
    }

    @Test
    void glassAndWaterDrawBackToFrontFromAnySide() {
        Random random = new Random(7);
        for (int scene = 0; scene < 4; scene++) {
            int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
            for (int y = 2; y < 12; y++) {
                for (int z = 3; z < 12; z++) {
                    for (int x = 3; x < 12; x++) {
                        float r = random.nextFloat();
                        blocks[at(x, y, z)] =
                                r < 0.22f ? GLASS : r < 0.34f ? WATER : r < 0.40f ? STONE : 0;
                    }
                }
            }
            assertBackToFrontAlongRays(blocks, scene);
        }
    }

    @Test
    void cubesInsideCubesDrawBackToFront() {
        // Slime and honey: a cube inside a cube, seen through the outer one and each other.
        int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int i = 0; i < 6; i++) {
            blocks[at(4 + i, 3 + (i % 3) * 3, 5 + (i * 2) % 5)] = SLIME;
            blocks[at(5 + i, 4 + (i % 2) * 4, 9 - i)] = GLASS;
        }
        assertBackToFrontAlongRays(blocks, 11);
    }

    @Test
    void theOrderOnlyChangesAsTheCameraCrossesTheBlocksRowsAndLayers() {
        int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
        blocks[at(4, 2, 4)] = GLASS;
        blocks[at(6, 5, 7)] = GLASS;
        TranslucentQuads translucent = mesh(blocks).translucent();
        assertNotNull(translucent);
        // Orbiting far above and beside them, the camera always sees them in the same order.
        long above = translucent.viewKey(40, 90, -30);
        assertEquals(above, translucent.viewKey(25, 300, -9));
        assertEquals(above, translucent.viewKey(1000, 8, -1000));
        // Below them is another view, and so is a camera over them.
        assertNotEquals(above, translucent.viewKey(40, -20, -30));
        assertNotEquals(above, translucent.viewKey(5.5, 90, -30));
        // Inside their rows, each block the camera moves counts.
        assertNotEquals(translucent.viewKey(5.5, 3.5, 30), translucent.viewKey(4.5, 3.5, 30));
        assertEquals(translucent.viewKey(5.2, 3.5, 30), translucent.viewKey(5.9, 3.1, 31));
    }

    @Test
    void aFlatSurfaceNeedsNoOrder() {
        // A pond on stone shows only its surface: nothing in it is behind anything else.
        int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                blocks[at(x, 0, z)] = STONE;
                blocks[at(x, 1, z)] = (x == 0 || x == 15 || z == 0 || z == 15) ? STONE : WATER;
            }
        }
        VoxelMeshBuilder.BuiltMesh built = mesh(blocks);
        assertEquals(14 * 14, built.layerQuads(VoxelMeshBuilder.LAYER_TRANSLUCENT));
        assertNull(built.translucent());
    }
}
