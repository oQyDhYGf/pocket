package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The block light recorded over each column, and how drawn map images keep it. */
final class SurfaceLightTest {
    private static final int MIN_Y = -64;
    private static final int HEIGHT = 384;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static int id(Block block) {
        return Block.getId(block.defaultBlockState());
    }

    @Test
    void lightRidesAlongsideTheFloor() {
        int floor = SurfaceData.packFloor(12, id(Blocks.SAND));
        int lit = SurfaceData.withLight(floor, 14);
        assertEquals(12, SurfaceData.floorDepth(lit));
        assertEquals(id(Blocks.SAND), SurfaceData.floorState(lit));
        assertEquals(14, SurfaceData.floorLight(lit));
        assertEquals(floor, SurfaceData.withLight(lit, 0), "Unlit, the word is the plain floor");

        int deepest = SurfaceData.withLight(SurfaceData.packFloor(64, 0), 15);
        assertEquals(64, SurfaceData.floorDepth(deepest));
        assertEquals(15, SurfaceData.floorLight(deepest));

        int noFloor = SurfaceData.withLight(0, 7);
        assertEquals(0, SurfaceData.floorDepth(noFloor), "Light alone is no floor");
        assertEquals(0, SurfaceData.floorState(noFloor));
        assertEquals(7, SurfaceData.floorLight(noFloor));
        assertEquals(15, SurfaceData.floorLight(SurfaceData.withLight(0, 99)));
    }

    /** One chunk whose columns along z = 0 hold {@code blocks} and {@code light} by (x, y). */
    private static int[] sampleFloors(Map<Long, BlockState> blocks, Map<Long, Integer> light) {
        SimpleBitStorage ws = new SimpleBitStorage(Mth.ceillog2(HEIGHT + 1), 256);
        for (long key : blocks.keySet()) {
            int x = (int) (key >> 32);
            int y = (int) key;
            ws.set(x, Math.max(ws.get(x), y - MIN_Y + 1));
        }
        SurfaceData.BlockColorAt lookup =
                new SurfaceData.BlockColorAt() {
                    private BlockState at(int lx, int y, int lz) {
                        if (lz != 0) return Blocks.AIR.defaultBlockState();
                        return blocks.getOrDefault(xy(lx, y), Blocks.AIR.defaultBlockState());
                    }

                    @Override
                    public int colorId(int lx, int y, int lz) {
                        return at(lx, y, lz)
                                .getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                                .id;
                    }

                    @Override
                    public int stateId(int lx, int y, int lz) {
                        return Block.getId(at(lx, y, lz));
                    }

                    @Override
                    public int blockLight(int lx, int y, int lz) {
                        return lz != 0 ? 0 : light.getOrDefault(xy(lx, y), 0);
                    }
                };
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blockWords = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        SurfaceData.sampleFromStorage(
                ws.getRaw(),
                ws.getRaw(),
                ws.getRaw(),
                MIN_Y,
                HEIGHT,
                false,
                HEIGHT,
                lookup,
                colors,
                0,
                heights,
                0,
                blockWords,
                floors,
                0);
        return floors;
    }

    private static long xy(int x, int y) {
        return ((long) x << 32) | (y & 0xFFFFFFFFL);
    }

    @Test
    void columnsRecordTheBrighterOfTheirSurfaceAndTheBlockAbove() {
        Map<Long, BlockState> blocks = new HashMap<>();
        Map<Long, Integer> light = new HashMap<>();
        // 0: stone lit from above. 1: glowstone, brighter itself than the air over it.
        blocks.put(xy(0, 64), Blocks.STONE.defaultBlockState());
        light.put(xy(0, 65), 13);
        blocks.put(xy(1, 64), Blocks.GLOWSTONE.defaultBlockState());
        light.put(xy(1, 64), 15);
        light.put(xy(1, 65), 14);
        // 2: water over sand, lit over its surface; its floor stays as it was.
        blocks.put(xy(2, 60), Blocks.SAND.defaultBlockState());
        blocks.put(xy(2, 61), Blocks.WATER.defaultBlockState());
        blocks.put(xy(2, 62), Blocks.WATER.defaultBlockState());
        light.put(xy(2, 62), 9);
        light.put(xy(2, 63), 10);
        // 3: grass in the dark, with light deep below it that it does not see.
        blocks.put(xy(3, 64), Blocks.GRASS_BLOCK.defaultBlockState());
        light.put(xy(3, 40), 15);

        int[] floors = sampleFloors(blocks, light);
        assertEquals(13, SurfaceData.floorLight(floors[0]));
        assertEquals(0, SurfaceData.floorDepth(floors[0]));
        assertEquals(15, SurfaceData.floorLight(floors[1]));
        assertEquals(10, SurfaceData.floorLight(floors[2]));
        assertEquals(2, SurfaceData.floorDepth(floors[2]));
        assertEquals(id(Blocks.SAND), SurfaceData.floorState(floors[2]));
        assertEquals(0, floors[3]);
        assertEquals(0, floors[4], "Empty columns record nothing");
    }

    @Test
    void savedTilesKeepTheLight(@TempDir Path dir) throws Exception {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        Arrays.fill(colors, SurfaceData.packColor(MapColor.STONE.id, (short) 64, (short) 64));
        Arrays.fill(heights, (short) 64);
        Arrays.fill(blocks, SurfaceData.packBlock(id(Blocks.STONE), -1));
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int floor = i % 3 == 0 ? SurfaceData.packFloor(1 + i % 64, id(Blocks.SAND)) : 0;
            floors[i] = SurfaceData.withLight(floor, i % 16);
        }
        MapTile tile = new MapTile(0, 0);
        tile.putChunk(0, colors, 0, heights, 0, blocks, floors, 0, 5L, true);
        Path file = dir.resolve("tile.umap");
        MapTile.writeFile(file, tile.snapshot());

        MapTile loaded = MapTile.readFile(file, 0, 0);
        int off = loaded.chunkDataOffset(0);
        assertArrayEquals(
                floors, Arrays.copyOfRange(loaded.floorsArray(), off, off + SurfaceData.COLUMNS));
        assertEquals(tile.hash(0), loaded.hash(0));
    }

    @Test
    void lightGlowsLikeTheGame() {
        assertEquals(0.0f, SurfaceData.lightGlow(0));
        assertEquals(1.0f, SurfaceData.lightGlow(15), 1e-6f);
        for (int level = 1; level <= 15; level++) {
            assertTrue(SurfaceData.lightGlow(level) > SurfaceData.lightGlow(level - 1));
        }
        assertEquals(128, SurfaceData.lightAlpha(0));
        assertEquals(255, SurfaceData.lightAlpha(15));
    }

    @Test
    void drawnImagesKeepTheLightInTheirAlpha() {
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        Arrays.fill(colors, SurfaceData.packColor(MapColor.GRASS.id, (short) 64, (short) 64));
        Arrays.fill(heights, (short) 64);
        floors[5] = SurfaceData.withLight(0, 15);
        floors[6] = SurfaceData.withLight(0, 8);
        colors[7] = 0;
        heights[7] = SurfaceData.NO_HEIGHT;
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        SurfaceData.copyIntoWindows(heights, 0, null, floors, 0, 0, 0, surface, floor);
        int[] out = new int[SurfaceData.COLUMNS];
        SurfaceData.rasterizeChunkArgb(
                colors,
                0,
                null,
                floors,
                0,
                surface,
                floor,
                out,
                0,
                0,
                SurfaceData.CHUNK_SIDE,
                0,
                0,
                SurfaceData.MAP_COLORS);
        assertEquals(SurfaceData.lightAlpha(0), out[0] >>> 24);
        assertEquals(255, out[5] >>> 24);
        assertEquals(SurfaceData.lightAlpha(8), out[6] >>> 24);
        assertEquals(0, out[7], "Empty columns stay transparent");
        assertEquals(out[0] & 0xFFFFFF, out[5] & 0xFFFFFF, "The light is drawn, not baked in");
    }

    @Test
    void downsamplingAveragesTheLightOfWhatIsThere() {
        int unlit = SurfaceData.lightAlpha(0) << 24 | 0x204060;
        int lit = 0xFF << 24 | 0x204060;
        int[] src = {unlit, lit, 0, unlit};
        int[] dst = new int[1];
        SurfaceData.downsample2x2(src, 2, dst, 0, 0, 1);
        assertEquals((128 + 255 + 128) / 3, dst[0] >>> 24);
        assertEquals(0x204060, dst[0] & 0xFFFFFF);
    }
}
