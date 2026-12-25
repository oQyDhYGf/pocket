package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.VoxelChunkData;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Ambient occlusion in the 3D map's meshes: terrain steps shade the ground beside them. */
final class VoxelAmbientOcclusionTest {
    private static final int STONE = 1;
    private static final int FLOOR_Y = 3;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A stone floor at {@link #FLOOR_Y} over the whole chunk with one block standing on it. */
    private static VoxelMeshBuilder.BuiltMesh floorWithBlock(boolean occlusion) {
        int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) blocks[(FLOOR_Y << 8) | (z << 4) | x] = STONE;
        }
        blocks[((FLOOR_Y + 1) << 8) | (8 << 4) | 8] = STONE;
        VoxelChunkData chunk =
                new VoxelChunkData(
                        0,
                        1,
                        new VoxelChunkData.Section[] {VoxelChunkData.packSection(0, blocks, null)});
        return VoxelMeshBuilder.build(chunk, null, null, null, null, new TestAppearance(occlusion));
    }

    /**
     * The four vertices of the top face over block column {@code (x, z)} at height {@code top}, in
     * the order they were emitted, as {@code (x, z, brightness 0..255)}.
     */
    private static int[][] topFace(VoxelMeshBuilder.BuiltMesh built, int x, int z, float top) {
        ByteBuffer buf = ByteBuffer.wrap(built.vertexBytes()).order(ByteOrder.nativeOrder());
        for (int q = 0; q < built.quadCount(); q++) {
            int[][] vertices = new int[4][];
            boolean match = true;
            for (int v = 0; v < 4 && match; v++) {
                int base = q * VoxelMeshBuilder.QUAD_BYTES + v * VoxelMeshBuilder.VERTEX_BYTES;
                float vx = buf.getFloat(base);
                float vy = buf.getFloat(base + 4);
                float vz = buf.getFloat(base + 8);
                match = vy == top && vx >= x && vx <= x + 1 && vz >= z && vz <= z + 1;
                vertices[v] = new int[] {(int) vx, (int) vz, buf.get(base + 20) & 0xFF};
            }
            if (match) return vertices;
        }
        fail("No top face over " + x + "," + z);
        return null;
    }

    private static int brightnessAt(int[][] face, int x, int z) {
        for (int[] vertex : face) {
            if (vertex[0] == x && vertex[1] == z) return vertex[2];
        }
        fail("No vertex at " + x + "," + z);
        return -1;
    }

    @Test
    void aBlockShadesTheGroundBesideIt() {
        VoxelMeshBuilder.BuiltMesh built = floorWithBlock(true);
        // The floor just west of the block: darker along the block, unshaded on the far side.
        int[][] beside = topFace(built, 7, 8, FLOOR_Y + 1);
        assertTrue(brightnessAt(beside, 8, 8) < 230, "The corner against the block is shaded");
        assertTrue(brightnessAt(beside, 8, 9) < 230, "The corner against the block is shaded");
        assertEquals(255, brightnessAt(beside, 7, 8));
        assertEquals(255, brightnessAt(beside, 7, 9));
        // The block's own top is open to the sky, and so is ground two blocks away.
        for (int[] vertex : topFace(built, 8, 8, FLOOR_Y + 2)) assertEquals(255, vertex[2]);
        for (int[] vertex : topFace(built, 5, 8, FLOOR_Y + 1)) assertEquals(255, vertex[2]);
    }

    @Test
    void blocksThatDoNotOccludeShadeNothing() {
        for (int[] vertex : topFace(floorWithBlock(false), 7, 8, FLOOR_Y + 1)) {
            assertEquals(255, vertex[2]);
        }
    }

    @Test
    void aShadedCornerStaysInItsOwnTriangle() {
        // Diagonal to the block, only one corner is shaded. Quads are drawn as the triangles
        // (0, 1, 2) and (2, 3, 0), so the shaded vertex must not be on the 0-2 diagonal, or its
        // shade would streak across the face.
        int[][] diagonal = topFace(floorWithBlock(true), 7, 7, FLOOR_Y + 1);
        int dark = -1;
        for (int v = 0; v < 4; v++) {
            if (diagonal[v][2] < 255) {
                assertEquals(-1, dark, "Only the corner touching the block is shaded");
                dark = v;
            }
        }
        assertEquals(8, diagonal[dark][0]);
        assertEquals(8, diagonal[dark][1]);
        assertTrue(dark == 1 || dark == 3, "The shaded corner is off the split diagonal");
    }

    @Test
    void previewTopsShadeBesideHigherColumns() {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        Arrays.fill(colors, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 64);
        heights[(8 << 4) | 8] = 66;
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(STONE, 0));
        VoxelMeshBuilder.BuiltMesh built =
                VoxelMeshBuilder.buildSurfacePreview(
                        colors, 0, heights, 0, blocks, 0, 0, 0, new TestAppearance());
        int[][] beside = topFace(built, 7, 8, 65);
        assertTrue(brightnessAt(beside, 8, 8) < 230, "The column's foot is shaded");
        assertEquals(255, brightnessAt(beside, 7, 8));
        for (int[] vertex : topFace(built, 8, 8, 67)) assertEquals(255, vertex[2]);
    }
}
