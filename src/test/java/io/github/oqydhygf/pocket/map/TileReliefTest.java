package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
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

    private static long key(int tx, int tz) {
        return (long) tx << 32 | (tz & 0xFFFFFFFFL);
    }
}
