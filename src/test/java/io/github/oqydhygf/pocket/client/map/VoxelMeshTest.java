package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.VoxelChunkData;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class VoxelMeshTest {
    private static final int STONE = 1;
    private static final int DEEPSLATE = 2;
    private static final int WATER = TestAppearance.WATER;
    private static final int FALLING = TestAppearance.FALLING;
    private static final int GRASS = 4;
    private static final int DIRT = 5;
    private static final TestAppearance LOOK = new TestAppearance();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static VoxelChunkData solidChunk(int sectionY, int state) {
        int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
        Arrays.fill(blocks, state);
        VoxelChunkData.Section[] sections = new VoxelChunkData.Section[24];
        int minSy = -4;
        sections[sectionY - minSy] = VoxelChunkData.packSection(sectionY, blocks, null);
        return new VoxelChunkData(minSy, 24, sections);
    }

    private static VoxelMeshBuilder.BuiltMesh mesh(
            VoxelChunkData chunk,
            VoxelChunkData north,
            VoxelChunkData south,
            VoxelChunkData east,
            VoxelChunkData west) {
        return VoxelMeshBuilder.build(chunk, north, south, east, west, LOOK);
    }

    @Test
    void voxelEncodingRoundTripsOmitsAirAndHitsCompactSize() throws Exception {
        int minSy = -4;
        VoxelChunkData.Section[] sections = new VoxelChunkData.Section[24];
        // 8 underground stone/deepslate sections + 1 mixed surface section, 15 air sections omitted
        int[] deepslate = new int[VoxelChunkData.SECTION_BLOCKS];
        Arrays.fill(deepslate, DEEPSLATE);
        short[] biomes = new short[VoxelChunkData.BIOME_CELLS];
        Arrays.fill(biomes, (short) 7);
        for (int i = 0; i < 4; i++) {
            sections[i] = VoxelChunkData.packSection(minSy + i, deepslate, biomes);
        }
        int[] stoneWithCaves = new int[VoxelChunkData.SECTION_BLOCKS];
        Arrays.fill(stoneWithCaves, STONE);
        for (int y = 4; y < 10; y++) {
            for (int z = 3; z < 12; z++) {
                for (int x = 3; x < 12; x++) {
                    stoneWithCaves[(y << 8) | (z << 4) | x] = 0;
                }
            }
        }
        for (int i = 4; i < 8; i++) {
            sections[i] = VoxelChunkData.packSection(minSy + i, stoneWithCaves, null);
        }
        int[] surface = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                surface[(0 << 8) | (z << 4) | x] = DIRT;
                surface[(1 << 8) | (z << 4) | x] = x < 6 ? WATER : GRASS;
            }
        }
        sections[8] = VoxelChunkData.packSection(4, surface, biomes);

        VoxelChunkData original = new VoxelChunkData(minSy, 24, sections);
        assertEquals(9, original.nonEmptySectionCount());

        byte[] encoded = original.encodeDeflated();
        assertTrue(
                encoded.length < 4096,
                "Expected a few KB per 3D chunk, got " + encoded.length + " bytes");

        VoxelChunkData decoded = VoxelChunkData.decodeDeflated(encoded);
        assertEquals(original.minSectionY, decoded.minSectionY);
        assertEquals(original.sectionCount, decoded.sectionCount);
        assertEquals(9, decoded.nonEmptySectionCount());
        assertNull(decoded.sectionAtY(10), "All-air section must remain omitted");
        assertEquals(DEEPSLATE, decoded.stateAt(0, -64, 0));
        assertEquals(0, decoded.stateAt(6, 6, 6));
        assertEquals(WATER, decoded.stateAt(2, 65, 8));
        assertEquals(GRASS, decoded.stateAt(10, 65, 8));
        assertEquals(7, decoded.sectionAtY(4).biomeAt(10, 1, 8));
        assertEquals(-1, decoded.sectionAtY(0).biomeAt(0, 0, 0), "No biomes recorded");
        assertTrue(decoded.sameContent(original));
    }

    @Test
    void tintsFollowThePositionWithinABiome() {
        TestAppearance swamp =
                new TestAppearance() {
                    @Override
                    public int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z) {
                        return 0xFF000000 | (x & 15) << 8 | (z & 15);
                    }

                    @Override
                    public int faceTintIndex(int stateId, int face) {
                        return 0;
                    }
                };
        byte[] colors = new byte[SurfaceData.COLUMNS];
        Arrays.fill(colors, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, GRASS);
        VoxelMeshBuilder.BuiltMesh mesh =
                VoxelMeshBuilder.buildSurfacePreview(
                        colors, 0, new short[SurfaceData.COLUMNS], 0, blocks, 0, 0, 0, swamp);
        ByteBuffer vertices = ByteBuffer.wrap(mesh.vertexBytes()).order(ByteOrder.nativeOrder());
        Set<Integer> tints = new HashSet<>();
        for (int at = 20; at < vertices.limit(); at += VoxelMeshBuilder.VERTEX_BYTES) {
            tints.add(vertices.getInt(at));
        }
        assertEquals(256, tints.size(), "One for each column");
    }

    @Test
    void largePalettesRoundTrip() throws Exception {
        int[] states = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int i = 0; i < states.length; i++) states[i] = 1 + (i % 3000) * 17;
        VoxelChunkData.Section[] sections = {VoxelChunkData.packSection(0, states, null)};
        VoxelChunkData chunk = new VoxelChunkData(0, 1, sections);
        VoxelChunkData decoded = VoxelChunkData.decodeDeflated(chunk.encodeDeflated());
        for (int i = 0; i < states.length; i += 97) {
            assertEquals(states[i], decoded.stateAt(i & 15, i >> 8, (i >> 4) & 15));
        }
    }

    @Test
    void identicalCapturesAndBordersAreDetected() {
        VoxelChunkData a = solidChunk(4, STONE);
        VoxelChunkData b = solidChunk(4, STONE);
        assertTrue(a.sameContent(b));
        assertTrue(a.sameBorders(b));

        int[] inner = new int[VoxelChunkData.SECTION_BLOCKS];
        Arrays.fill(inner, STONE);
        inner[(5 << 8) | (5 << 4) | 5] = GRASS; // interior change only
        VoxelChunkData.Section[] sections = new VoxelChunkData.Section[24];
        sections[8] = VoxelChunkData.packSection(4, inner, null);
        VoxelChunkData c = new VoxelChunkData(-4, 24, sections);
        assertFalse(a.sameContent(c));
        assertTrue(a.sameBorders(c), "Neighbors need no rebuild for an interior edit");

        inner[(5 << 8) | (0 << 4) | 5] = GRASS; // north border column
        sections[8] = VoxelChunkData.packSection(4, inner, null);
        assertFalse(a.sameBorders(new VoxelChunkData(-4, 24, sections)));
    }

    @Test
    void mesherEmitsEveryExposedFaceAndCullsNeighbors() {
        VoxelChunkData cube = solidChunk(4, STONE);
        VoxelMeshBuilder.BuiltMesh solo = mesh(cube, null, null, null, null);
        // A solid 16×16×16 cube has 6 × 256 exposed block faces, each its own textured quad.
        assertEquals(1536, solo.quadCount());
        assertEquals(1536 * VoxelMeshBuilder.QUAD_BYTES, solo.vertexBytes().length);

        // With an identical neighbor to the east (+X), the shared east wall is hidden.
        assertEquals(1280, mesh(cube, null, null, cube, null).quadCount());

        // With all 4 horizontal neighbors present, only the top and bottom remain.
        assertEquals(512, mesh(cube, cube, cube, cube, cube).quadCount());
    }

    @Test
    void mesherEmitsInteriorFacesForHollowRoom() {
        int[] room = new int[VoxelChunkData.SECTION_BLOCKS];
        Arrays.fill(room, STONE);
        // Carve a 4×4×4 interior hollow room at x=6..9, y=6..9, z=6..9
        for (int y = 6; y < 10; y++) {
            for (int z = 6; z < 10; z++) {
                for (int x = 6; x < 10; x++) {
                    room[(y << 8) | (z << 4) | x] = 0;
                }
            }
        }
        VoxelChunkData.Section[] sections = {VoxelChunkData.packSection(0, room, null)};
        VoxelChunkData chunk = new VoxelChunkData(0, 1, sections);
        // 1536 exterior faces + 6 room walls of 16 faces each.
        assertEquals(1536 + 96, mesh(chunk, null, null, null, null).quadCount());
    }

    @Test
    void fluidsHideSharedFacesAndShowLoweredSurface() {
        int[] pool = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) pool[(0 << 8) | (z << 4) | x] = WATER;
        }
        VoxelChunkData.Section[] sections = {VoxelChunkData.packSection(0, pool, null)};
        VoxelChunkData chunk = new VoxelChunkData(0, 1, sections);
        VoxelMeshBuilder.BuiltMesh built = mesh(chunk, null, null, null, null);
        // One layer of water: 256 tops + 256 bottoms + 64 outer walls seen from both sides; no
        // faces between cells. All of it is translucent.
        assertEquals(256 + 256 + 64 * 2, built.quadCount());
        assertEquals(built.quadCount(), built.layerQuads(VoxelMeshBuilder.LAYER_TRANSLUCENT));
        // The middle of the pool is a flat source surface (8/9 high, just under it).
        float[] top = topFace(built, 8, 8, 0);
        for (int v = 0; v < 4; v++) assertEquals(8.0f / 9.0f - 0.001f, top[v * 5 + 1], 1e-4f);
    }

    @Test
    void waterUnderWaterFillsItsBlock() {
        int[] column = new int[VoxelChunkData.SECTION_BLOCKS];
        column[(0 << 8) | (8 << 4) | 8] = FALLING;
        column[(1 << 8) | (8 << 4) | 8] = WATER;
        VoxelChunkData chunk =
                new VoxelChunkData(0, 1, new VoxelChunkData.Section[] {packSection(column)});
        VoxelMeshBuilder.BuiltMesh built = mesh(chunk, null, null, null, null);
        // The lower block's sides reach all the way up to the block above.
        float maxY = 0.0f;
        for (float[] quad : quads(built)) {
            boolean lower = true;
            for (int v = 0; v < 4; v++) lower &= quad[v * 5 + 1] <= 1.0f + 1e-4f;
            if (lower) {
                for (int v = 0; v < 4; v++) maxY = Math.max(maxY, quad[v * 5 + 1]);
            }
        }
        assertEquals(1.0f, maxY, 1e-4f);
    }

    @Test
    void flowingWaterSlopesDownstreamWithFlowingTexture() {
        int[] stream = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) stream[(0 << 8) | (z << 4) | x] = STONE;
        }
        // A source at x=2 flowing east: levels 1, 2, 3 at x=3..5, on a stone floor.
        for (int z = 6; z <= 10; z++) {
            stream[(1 << 8) | (z << 4) | 2] = WATER;
            for (int level = 1; level <= 3; level++) {
                stream[(1 << 8) | (z << 4) | (2 + level)] = TestAppearance.FLOWING + level - 1;
            }
        }
        VoxelChunkData chunk =
                new VoxelChunkData(0, 1, new VoxelChunkData.Section[] {packSection(stream)});
        VoxelMeshBuilder.BuiltMesh built = mesh(chunk, null, null, null, null);
        float[] top = topFace(built, 4, 8, 1);
        // Vertices: north-west, south-west, south-east, north-east.
        assertTrue(top[1] > top[2 * 5 + 1] && top[5 + 1] > top[3 * 5 + 1], "Slopes down east");
        // Flowing water uses the flowing sprite, turned along the flow, not the still corners.
        float u = top[3];
        assertTrue(u > 0.0f && u < TestAppearance.FLOW[2], "Flowing texture: " + u);
    }

    @Test
    void waterloggedBlocksHoldWater() {
        int[] pool = new int[VoxelChunkData.SECTION_BLOCKS];
        for (int z = 4; z < 8; z++) {
            for (int x = 4; x < 8; x++) pool[(0 << 8) | (z << 4) | x] = WATER;
        }
        pool[(0 << 8) | (5 << 4) | 5] = TestAppearance.WATERLOGGED;
        VoxelChunkData chunk =
                new VoxelChunkData(0, 1, new VoxelChunkData.Section[] {packSection(pool)});
        VoxelMeshBuilder.BuiltMesh built = mesh(chunk, null, null, null, null);
        // The cube's model is drawn whole (water hides none of its faces)...
        assertEquals(6, built.layerQuads(VoxelMeshBuilder.LAYER_SOLID));
        // ...and its water joins the pool: a surface on every cell and nothing between cells;
        // the cube's own full bottom hides its water's underside.
        assertEquals(16 + 15 + 16 * 2, built.layerQuads(VoxelMeshBuilder.LAYER_TRANSLUCENT));
    }

    @Test
    void translucentQuadsAreBatchedAfterOpaqueOnesAndOrdered() {
        int[] blocks = new int[VoxelChunkData.SECTION_BLOCKS];
        blocks[(6 << 8) | (2 << 4) | 2] = TestAppearance.GLASS;
        blocks[(1 << 8) | (2 << 4) | 2] = TestAppearance.GLASS;
        blocks[(3 << 8) | (9 << 4) | 9] = STONE;
        blocks[(3 << 8) | (9 << 4) | 10] = TestAppearance.GLASS;
        VoxelChunkData chunk =
                new VoxelChunkData(0, 1, new VoxelChunkData.Section[] {packSection(blocks)});
        VoxelMeshBuilder.BuiltMesh built = mesh(chunk, null, null, null, null);
        int[] batches = built.batches();
        assertEquals(4, batches.length, "One solid and one translucent batch");
        assertEquals(VoxelMeshBuilder.LAYER_SOLID, VoxelMeshBuilder.batchLayer(batches[0]));
        assertEquals(VoxelMeshBuilder.LAYER_TRANSLUCENT, VoxelMeshBuilder.batchLayer(batches[2]));
        // Stone shows all faces but the one against... nothing: glass hides no stone face.
        assertEquals(6, batches[1]);
        // Glass hides nothing against stone either: 3 cubes of 6 faces.
        assertEquals(18, batches[3]);
        // The glass comes with what draws it back to front (see TranslucentQuadsTest).
        assertEquals(VoxelMeshBuilder.SORTED_KEY, batches[2]);
        assertNotNull(built.translucent());
        assertEquals(18, built.translucent().count());
    }

    private static VoxelChunkData.Section packSection(int[] blocks) {
        return VoxelChunkData.packSection(0, blocks, null);
    }

    /** Every quad as 4 × (x, y, z, u, v). */
    private static List<float[]> quads(VoxelMeshBuilder.BuiltMesh built) {
        ByteBuffer buf = ByteBuffer.wrap(built.vertexBytes()).order(ByteOrder.nativeOrder());
        List<float[]> out = new ArrayList<>();
        for (int q = 0; q < built.quadCount(); q++) {
            float[] quad = new float[20];
            for (int v = 0; v < 4; v++) {
                int base = q * VoxelMeshBuilder.QUAD_BYTES + v * VoxelMeshBuilder.VERTEX_BYTES;
                for (int c = 0; c < 5; c++) quad[v * 5 + c] = buf.getFloat(base + c * 4);
            }
            out.add(quad);
        }
        return out;
    }

    /** The up-facing fluid surface over block {@code (x, y, z)}. */
    private static float[] topFace(VoxelMeshBuilder.BuiltMesh built, int x, int z, int y) {
        for (float[] quad : quads(built)) {
            boolean match = true;
            for (int v = 0; v < 4 && match; v++) {
                float qx = quad[v * 5], qy = quad[v * 5 + 1], qz = quad[v * 5 + 2];
                match = qx >= x && qx <= x + 1 && qz >= z && qz <= z + 1;
                match &= qy > y + 0.01f && qy < y + 1.0f;
            }
            // Top faces span the whole cell.
            if (match && quad[0] == x && quad[2] == z && quad[10] == x + 1 && quad[12] == z + 1) {
                return quad;
            }
        }
        fail("No surface over " + x + "," + y + "," + z);
        return null;
    }

    @Test
    void voxelChunksSupportTallDimensions() throws Exception {
        int sections = 254; // 4064-block-tall dimension
        VoxelChunkData.Section[] data = new VoxelChunkData.Section[sections];
        int[] stone = new int[VoxelChunkData.SECTION_BLOCKS];
        Arrays.fill(stone, 1);
        int minSy = -128;
        data[0] = VoxelChunkData.packSection(minSy, stone, null);
        data[sections - 1] = VoxelChunkData.packSection(minSy + sections - 1, stone, null);
        VoxelChunkData chunk = new VoxelChunkData(minSy, sections, data);

        VoxelChunkData decoded = VoxelChunkData.decodeDeflated(chunk.encodeDeflated());
        assertEquals(sections, decoded.sectionCount);
        assertEquals(2, decoded.nonEmptySectionCount());
        assertEquals(1, decoded.stateAt(3, (minSy + sections - 1) * 16 + 5, 3));
    }

    @Test
    void surfacePreviewMeshCoversColumnsAndSteps() {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        Arrays.fill(colors, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 64);
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(1, 0));
        VoxelMeshBuilder.BuiltMesh flat =
                VoxelMeshBuilder.buildSurfacePreview(colors, 0, heights, 0, blocks, 0, 0, 0, LOOK);
        // 256 tops + 4 borders x 16 skirt walls, each 3 one-block segments tall.
        assertEquals(256 + 64 * 3, flat.quadCount());
        assertEquals(flat.quadCount() * VoxelMeshBuilder.QUAD_BYTES, flat.vertexBytes().length);

        heights[(8 << 4) | 8] = 70; // a pillar 6 blocks above its neighbors adds 4 walls
        VoxelMeshBuilder.BuiltMesh pillar =
                VoxelMeshBuilder.buildSurfacePreview(colors, 0, heights, 0, blocks, 0, 0, 0, LOOK);
        assertEquals(flat.quadCount() + 4 * 6, pillar.quadCount());

        // Unknown blocks still draw, in their map color.
        assertEquals(
                pillar.quadCount(),
                VoxelMeshBuilder.buildSurfacePreview(colors, 0, heights, 0, null, 0, 0, 0, LOOK)
                        .quadCount());

        byte[] empty = new byte[SurfaceData.COLUMNS];
        assertEquals(
                0,
                VoxelMeshBuilder.buildSurfacePreview(empty, 0, heights, 0, blocks, 0, 0, 0, LOOK)
                        .quadCount());
    }
}
