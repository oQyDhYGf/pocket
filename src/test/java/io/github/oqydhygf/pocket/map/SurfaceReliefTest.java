package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The 2D map's relief shading and water over its floor. */
final class SurfaceReliefTest {
    private static final short GROUND = 64;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static int at(int x, int z) {
        return (z << 4) | x;
    }

    private static short[] flat() {
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, GROUND);
        return heights;
    }

    /**
     * Shades one chunk with no neighbors known, with one layer under each column when {@code
     * layers} is not null.
     */
    private static int[] shade(short[] heights, int[] blocks, int[] layers, boolean underWater) {
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        int[] columns = null;
        if (layers != null) {
            columns = new int[SurfaceData.COLUMNS];
            Arrays.fill(columns, SurfaceData.packColumn(1, 0));
        }
        SurfaceData.copyIntoWindows(heights, 0, blocks, columns, 0, layers, 0, 0, surface, floor);
        int[] out = new int[SurfaceData.COLUMNS];
        SurfaceData.relief(underWater ? floor : surface, out);
        return out;
    }

    private static int[] shade(short[] heights) {
        return shade(heights, null, null, false);
    }

    @Test
    void flatGroundHasTheFlatShade() {
        for (int s : shade(flat())) assertEquals(SurfaceData.FLAT_SHADE, s);
    }

    @Test
    void higherGroundIsBrighter() {
        int sea = flatShadeAt(63);
        int hills = flatShadeAt(120);
        int peaks = flatShadeAt(191);
        assertEquals(SurfaceData.FLAT_SHADE, sea);
        assertTrue(sea < hills && hills < peaks, "Brighter the higher it lies");
        assertEquals(peaks, flatShadeAt(300), "No brighter past the top of the range");
        assertEquals(sea, flatShadeAt(-60), "Superflat and other low ground left as it is");
        assertTrue(peaks - sea <= 25, "Gentle next to the relief");
    }

    private static int flatShadeAt(int height) {
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) height);
        return shade(heights)[at(8, 8)];
    }

    @Test
    void aRaisedBlockShowsAnEdgeOnEverySide() {
        short[] heights = flat();
        for (int z = 6; z <= 9; z++) {
            for (int x = 6; x <= 9; x++) heights[at(x, z)] = GROUND + 1;
        }
        int[] s = shade(heights);
        int flat = SurfaceData.FLAT_SHADE;
        // The ground at its foot is darker on all four sides, and darkest where it faces away
        // from the light (south and east).
        for (int i = 6; i <= 9; i++) {
            assertTrue(s[at(i, 5)] < flat, "north foot");
            assertTrue(s[at(5, i)] < flat, "west foot");
            assertTrue(s[at(i, 10)] < s[at(i, 5)], "south foot is in shadow");
            assertTrue(s[at(10, i)] < s[at(5, i)], "east foot is in shadow");
        }
        // Its top edge facing the light is bright, and its middle is flat.
        assertTrue(s[at(7, 6)] > flat, "north top edge");
        assertTrue(s[at(6, 7)] > flat, "west top edge");
        assertEquals(flat, s[at(7, 7)]);
    }

    @Test
    void slopesFacingTheLightAreBrighterThanSlopesFacingAway() {
        short[] east = new short[SurfaceData.COLUMNS];
        short[] west = new short[SurfaceData.COLUMNS];
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            east[i] = (short) (GROUND + (i & 15));
            west[i] = (short) (GROUND - (i & 15));
        }
        // Rising to the east faces west, toward the light.
        assertTrue(shade(east)[at(8, 8)] > SurfaceData.FLAT_SHADE);
        assertTrue(shade(west)[at(8, 8)] < SurfaceData.FLAT_SHADE);
    }

    @Test
    void eachStepOfAStaircaseShadesTowardTheNextOneUp() {
        // Stairs rising to the west, away from the light, so no corner reaches full brightness.
        short[] stairs = new short[SurfaceData.COLUMNS];
        for (int i = 0; i < SurfaceData.COLUMNS; i++) stairs[i] = (short) (GROUND - (i & 15));
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        SurfaceData.copyIntoWindows(stairs, 0, null, null, 0, null, 0, 0, surface, floor);
        int[] corners = new int[SurfaceData.COLUMNS * 4];
        SurfaceData.reliefCorners(surface, corners);
        int[] columns = new int[SurfaceData.COLUMNS];
        SurfaceData.relief(surface, columns);
        for (int x = 1; x < 15; x++) {
            int o = at(x, 8) * 4;
            // West corners (under the step up) are darker than east ones (by the step down).
            assertTrue(corners[o] + 20 < corners[o + 1], "north-west under north-east at " + x);
            assertTrue(corners[o + 2] + 20 < corners[o + 3], "south-west under south-east at " + x);
            int mean = (corners[o] + corners[o + 1] + corners[o + 2] + corners[o + 3]) / 4;
            assertEquals(columns[at(x, 8)], mean, 2, "Corners average to the column's shade");
        }
    }

    @Test
    void neighboringStepsOfAStaircaseDiffer() {
        short[] stairs = new short[SurfaceData.COLUMNS];
        for (int i = 0; i < SurfaceData.COLUMNS; i++) stairs[i] = (short) (GROUND + (i >>> 4));
        int[] s = shade(stairs);
        // Rows 1 to 14 lie between two steps (the window holds no neighbors past the chunk).
        for (int z = 1; z + 2 <= 14; z++) {
            assertNotEquals(s[at(8, z)], s[at(8, z + 1)], "Steps " + z + " and " + (z + 1));
            // Alike but for their height, two blocks apart.
            assertEquals(s[at(8, z)], s[at(8, z + 2)], 1, "Every other step alike");
        }
    }

    @Test
    void stepsAcrossAChunkBorderShadeBothSides() {
        short[] chunk = flat();
        short[] east = flat();
        Arrays.fill(east, (short) (GROUND + 1));
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        SurfaceData.copyIntoWindows(chunk, 0, null, null, 0, null, 0, 0, surface, floor);
        SurfaceData.copyIntoWindows(east, 0, null, null, 0, null, 1, 0, surface, floor);
        int[] out = new int[SurfaceData.COLUMNS];
        SurfaceData.relief(surface, out);
        assertTrue(out[at(15, 8)] < SurfaceData.FLAT_SHADE, "Foot of the step in the next chunk");
        assertEquals(SurfaceData.FLAT_SHADE, out[at(13, 8)]);
    }

    @Test
    void plantsAndTorchesShadeAtTheirGroundHeight() {
        int grass = Block.getId(Blocks.SHORT_GRASS.defaultBlockState());
        int torch = Block.getId(Blocks.TORCH.defaultBlockState());
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        short[] heights = flat();
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(stone, -1));
        heights[at(4, 4)] = GROUND + 1;
        blocks[at(4, 4)] = SurfaceData.packBlock(grass, -1);
        heights[at(10, 10)] = GROUND + 1;
        blocks[at(10, 10)] = SurfaceData.packBlock(torch, -1);
        for (int s : shade(heights, blocks, null, false)) {
            assertEquals(SurfaceData.FLAT_SHADE, s, "Plants and torches leave the ground flat");
        }
        // A solid block in the same place does show.
        blocks[at(4, 4)] = SurfaceData.packBlock(stone, -1);
        assertTrue(shade(heights, blocks, null, false)[at(4, 5)] < SurfaceData.FLAT_SHADE);
    }

    @Test
    void theFloorUnderWaterHasItsOwnRelief() {
        int sand = Block.getId(Blocks.SAND.defaultBlockState());
        short[] heights = flat();
        int[] layers = new int[SurfaceData.COLUMNS];
        for (int i = 0; i < layers.length; i++) {
            // A trench three blocks deeper than the rest across the middle of the chunk.
            layers[i] = SurfaceData.packLayer((i & 15) >= 6 && (i & 15) <= 9 ? 6 : 3, sand);
        }
        assertEquals(SurfaceData.FLAT_SHADE, shade(heights, null, layers, false)[at(5, 8)]);
        int[] floor = shade(heights, null, layers, true);
        assertTrue(floor[at(6, 8)] < SurfaceData.FLAT_SHADE, "The trench's west wall shades it");
        assertEquals(SurfaceData.FLAT_SHADE, floor[at(2, 8)]);
    }

    @Test
    void shallowWaterShowsItsFloorAndDeepWaterHidesIt() {
        int sand = 0xFFDBD3A0;
        int water = 0xFF3F76E4;
        int shallow = SurfaceData.overWater(sand, water, 1);
        int deep = SurfaceData.overWater(sand, water, 40);
        assertTrue(red(shallow) > red(deep) + 60, "Sand shows through shallow water");
        assertTrue(brightness(deep) < brightness(water), "Deep water is darker");
        assertTrue(
                brightness(SurfaceData.overWater(0, water, 40))
                        < brightness(SurfaceData.overWater(0, water, 2)),
                "Water without a known floor still darkens with depth");
    }

    @Test
    void layerWordsKeepDepthAndBlock() {
        int word = SurfaceData.packLayer(12, 4321);
        assertEquals(12, SurfaceData.layerDepth(word));
        assertEquals(4321, SurfaceData.layerState(word));
        assertEquals(
                SurfaceData.MAX_DEPTH, SurfaceData.layerDepth(SurfaceData.packLayer(99_999, 1)));
        assertEquals(1, SurfaceData.layerDepth(SurfaceData.packLayer(0, 1)));
    }

    private static int red(int argb) {
        return (argb >>> 16) & 0xFF;
    }

    private static int brightness(int argb) {
        return ((argb >>> 16) & 0xFF) + ((argb >>> 8) & 0xFF) + (argb & 0xFF);
    }
}
