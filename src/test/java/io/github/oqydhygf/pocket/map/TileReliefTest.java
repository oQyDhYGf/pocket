package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A tile's relief worked out once for all its columns gives every chunk the same windows. */
final class TileReliefTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        TileColumnsTest.bootstrap();
    }

    @Test
    void gridWindowsMatchEachChunksOwnWindows() {
        // A tile with gaps, among neighbors with gaps of their own (and one missing).
        Map<Long, MapTile> tiles = new HashMap<>();
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 1 && dz == -1) continue;
                MapTile tile = TileColumnsTest.randomTile(5 + dx, -2 + dz, 31 * dx + dz, 0.8);
                tiles.put(key(5 + dx, -2 + dz), tile);
            }
        }
        MapTile center = tiles.get(key(5, -2));
        MapTile.Tiles around = (tx, tz) -> tiles.get(key(tx, tz));
        TileRelief live = new TileRelief();
        live.fill(center, around);
        TileRelief detached = new TileRelief();
        detached.fill(center.snapshot(), TileRelief.Border.of(5, -2, around));
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        short[] gridSurface = new short[SurfaceData.WINDOW_CELLS];
        short[] gridFloor = new short[SurfaceData.WINDOW_CELLS];
        int checked = 0;
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            if (center.status(local) != SurfaceData.STATUS_PRESENT) continue;
            center.reliefWindows(local, around, surface, floor);
            for (TileRelief relief : new TileRelief[] {live, detached}) {
                relief.windows(local, gridSurface, gridFloor);
                assertArrayEquals(surface, gridSurface, "surface of chunk " + local);
                assertArrayEquals(floor, gridFloor, "floor of chunk " + local);
            }
            checked++;
        }
        assertTrue(checked > 700, "checked " + checked);
    }

    @Test
    void snapshotsAreDrawnAsBeforeWithoutNeighbors() {
        MapTile tile = TileColumnsTest.randomTile(0, 0, 3, 0.6);
        MapTile.Snapshot snap = tile.snapshot();
        int[] viaGrid = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
        MapTile.rasterizeSnapshotArgb(snap, viaGrid);
        int[] chunkByChunk = new int[viaGrid.length];
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            int off = tile.chunkDataOffset(local);
            if (off < 0) continue;
            tile.reliefWindows(local, null, surface, floor);
            int lcx = local & MapTile.TILE_MASK;
            int lcz = local >>> MapTile.TILE_SHIFT;
            SurfaceData.rasterizeChunkArgb(
                    tile.colorsArray(),
                    off,
                    tile.blockWordsCopy(),
                    tile.columnWordsCopy(),
                    off,
                    tile.layersOf(local),
                    surface,
                    floor,
                    chunkByChunk,
                    lcx << 4,
                    lcz << 4,
                    MapTile.TILE_PIXELS,
                    lcx << 4,
                    lcz << 4);
        }
        assertArrayEquals(chunkByChunk, viaGrid);
    }

    @Test
    void fullTileWithNeighborsMatchesChunkByChunkInArgbAndAbgr() {
        Map<Long, MapTile> tiles = new HashMap<>();
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                tiles.put(
                        key(dx, dz),
                        TileColumnsTest.randomTile(dx, dz, 97 + dx * 13 + dz * 7, 1.0));
            }
        }
        MapTile center = tiles.get(key(0, 0));
        MapTile.Tiles around = (tx, tz) -> tiles.get(key(tx, tz));
        MapTile.Snapshot snap = center.snapshot();
        TileRelief.Border border = TileRelief.Border.of(0, 0, around);

        int[] viaArgb = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
        int[] viaAbgr = new int[viaArgb.length];
        MapTile.rasterizeSnapshotArgb(snap, border, viaArgb, SurfaceData.MAP_COLORS);
        MapTile.rasterizeSnapshotAbgr(snap, border, viaAbgr, SurfaceData.MAP_COLORS);

        int[] chunkByChunk = new int[viaArgb.length];
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
            int off = center.chunkDataOffset(local);
            center.reliefWindows(local, around, surface, floor);
            int lcx = local & MapTile.TILE_MASK;
            int lcz = local >>> MapTile.TILE_SHIFT;
            SurfaceData.rasterizeChunkArgb(
                    center.colorsArray(),
                    off,
                    center.blockWordsCopy(),
                    center.columnWordsCopy(),
                    off,
                    center.layersOf(local),
                    surface,
                    floor,
                    chunkByChunk,
                    lcx << 4,
                    lcz << 4,
                    MapTile.TILE_PIXELS,
                    lcx << 4,
                    lcz << 4,
                    SurfaceData.MAP_COLORS);
        }
        assertArrayEquals(chunkByChunk, viaArgb);
        for (int i = 0; i < viaArgb.length; i++) {
            int p = viaArgb[i];
            int expectedAbgr = (p & 0xFF00FF00) | ((p >>> 16) & 0xFF) | ((p & 0xFF) << 16);
            assertEquals(expectedAbgr, viaAbgr[i], "abgr mismatch at pixel " + i);
        }
    }

    /** Tiles of terrain and of noise, each among eight neighbors like it (one of them missing). */
    private static List<Map<Long, MapTile>> neighborhoods() {
        List<Map<Long, MapTile>> all = new ArrayList<>();
        int[] mixes = {
            TerrainTiles.PLAINS | TerrainTiles.HILLS,
            TerrainTiles.OCEAN | TerrainTiles.KELP | TerrainTiles.HILLS,
            TerrainTiles.MEADOW | TerrainTiles.FOREST | TerrainTiles.RIVER,
            TerrainTiles.BUILT | TerrainTiles.HILLS | TerrainTiles.LIT,
            TerrainTiles.HILLS | TerrainTiles.RIVER | TerrainTiles.HOLES | TerrainTiles.GAPS,
            TerrainTiles.EVERYTHING
        };
        for (int m = 0; m <= mixes.length; m++) {
            Map<Long, MapTile> tiles = new HashMap<>();
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == -1 && dz == 1 && m % 2 == 1) continue;
                    tiles.put(
                            key(dx, dz),
                            m < mixes.length
                                    ? TerrainTiles.tile(dx, dz, 60 + m, mixes[m])
                                    : TileColumnsTest.randomTile(dx, dz, 53 + dx * 5 + dz, 0.9));
                }
            }
            all.add(tiles);
        }
        return all;
    }

    private static void assertSamePixels(int[] expected, int[] actual, String what) {
        for (int i = 0; i < expected.length; i++) {
            if (expected[i] != actual[i]) {
                fail(
                        String.format(
                                "%s: pixel (%d, %d) is %08x, not %08x",
                                what,
                                i % MapTile.TILE_PIXELS,
                                i / MapTile.TILE_PIXELS,
                                actual[i],
                                expected[i]));
            }
        }
    }

    private static int[] argbOf(int[] abgr) {
        int[] argb = new int[abgr.length];
        for (int i = 0; i < abgr.length; i++) {
            int p = abgr[i];
            argb[i] = (p & 0xFF00FF00) | ((p >>> 16) & 0xFF) | ((p & 0xFF) << 16);
        }
        return argb;
    }

    @Test
    void tilesDrawAsTheyDoColumnByColumn() {
        // Any colorizer but MAP_COLORS itself takes the general path, not the fused classic one.
        SurfaceData.Colorizer general =
                new SurfaceData.Colorizer() {
                    @Override
                    public void colorChunk(
                            byte[] packed,
                            int[] blocks,
                            int[] columns,
                            int[] layers,
                            int blockOff,
                            int[] shade,
                            int[] floorShade,
                            int originX,
                            int originZ,
                            int[] out) {
                        SurfaceData.MAP_COLORS.colorChunk(
                                packed,
                                blocks,
                                columns,
                                layers,
                                blockOff,
                                shade,
                                floorShade,
                                originX,
                                originZ,
                                out);
                    }

                    @Override
                    public int signature() {
                        return 0;
                    }
                };
        int[] drawn = new int[MapTile.TILE_PIXELS * MapTile.TILE_PIXELS];
        int n = 0;
        for (Map<Long, MapTile> tiles : neighborhoods()) {
            String what = "neighborhood " + n++;
            MapTile center = tiles.get(key(0, 0));
            MapTile.Tiles around = (tx, tz) -> tiles.get(key(tx, tz));
            MapTile.Snapshot snap = center.snapshot();
            TileRelief.Border border = TileRelief.Border.of(0, 0, around);

            int[] expected = ReliefReference.draw(center, around, null);
            MapTile.rasterizeSnapshotArgb(snap, border, drawn, SurfaceData.MAP_COLORS);
            assertSamePixels(expected, drawn, what + ", classic");
            MapTile.rasterizeSnapshotAbgr(snap, border, drawn, SurfaceData.MAP_COLORS);
            assertSamePixels(expected, argbOf(drawn), what + ", classic as ABGR");
            MapTile.rasterizeSnapshotArgb(snap, border, drawn, general);
            assertSamePixels(expected, drawn, what + ", general");
            MapTile.rasterizeSnapshotAbgr(snap, border, drawn, general);
            assertSamePixels(expected, argbOf(drawn), what + ", general as ABGR");

            // On its own, a tile's edge columns have nothing known beyond them.
            int[] alone = ReliefReference.draw(center, null, null);
            MapTile.rasterizeSnapshotArgb(snap, null, drawn, SurfaceData.MAP_COLORS);
            assertSamePixels(alone, drawn, what + ", alone");
            MapTile.rasterizeSnapshotArgb(snap, null, drawn, general);
            assertSamePixels(alone, drawn, what + ", alone, general");
        }
    }

    @Test
    void chunkFlagsSayExactlyWhatTheirWindowsHold() {
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        int n = 0;
        int holeFree = 0;
        int rowsSkipped = 0;
        for (Map<Long, MapTile> tiles : neighborhoods()) {
            MapTile center = tiles.get(key(0, 0));
            MapTile.Tiles around = (tx, tz) -> tiles.get(key(tx, tz));
            TileRelief live = new TileRelief();
            live.fill(center, around);
            TileRelief detached = new TileRelief();
            detached.fill(center.snapshot(), TileRelief.Border.of(0, 0, around));
            TileRelief alone = new TileRelief();
            alone.fill(center.snapshot(), null);
            for (int local = 0; local < MapTile.CHUNKS_PER_TILE; local++) {
                if (center.status(local) != SurfaceData.STATUS_PRESENT) continue;
                center.chunkWords(local, blocks, columns);
                boolean glass = false;
                for (int block : blocks)
                    glass |= SurfaceData.isGlassy(SurfaceData.blockState(block));
                for (int pass = 0; pass < 3; pass++) {
                    TileRelief relief = pass == 0 ? live : pass == 1 ? detached : alone;
                    center.reliefWindows(local, pass == 2 ? null : around, surface, floor);
                    boolean hole = false;
                    int rows = 0;
                    for (int cell = 0; cell < SurfaceData.WINDOW_CELLS; cell++) {
                        hole |=
                                surface[cell] == SurfaceData.NO_HEIGHT
                                        || floor[cell] == SurfaceData.NO_HEIGHT;
                        if (surface[cell] != floor[cell]) {
                            // A cell shades the chunk rows next to its own window row.
                            int wz = cell / SurfaceData.WINDOW;
                            for (int lz = wz - 2; lz <= wz; lz++) {
                                if (lz >= 0 && lz < SurfaceData.CHUNK_SIDE) rows |= 1 << lz;
                            }
                        }
                    }
                    String what = "neighborhood " + n + ", pass " + pass + ", chunk " + local;
                    assertEquals(hole, relief.mayHaveHoles(local), what + ": holes");
                    assertEquals(rows, relief.floorRowMask(local), what + ": floor rows");
                    assertEquals(glass, relief.hasGlass(local), what + ": glass");
                    if (!hole) holeFree++;
                    rowsSkipped += SurfaceData.CHUNK_SIDE - Integer.bitCount(rows);
                }
            }
            n++;
        }
        // The shortcuts these flags allow are taken, not just allowed.
        assertTrue(holeFree > 5000, "hole-free chunks: " + holeFree);
        assertTrue(rowsSkipped > 100000, "floor rows skipped: " + rowsSkipped);
    }

    private static long key(int tx, int tz) {
        return (long) tx << 32 | (tz & 0xFFFFFFFFL);
    }
}
