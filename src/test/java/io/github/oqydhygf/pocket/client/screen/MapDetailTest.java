package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapDetailTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** The corners a batch hands over: where they land on screen, and their color. */
    private static final class Corners implements VertexConsumer {
        final List<float[]> at = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            at.add(new float[] {x, y});
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            colors.add(a << 24 | r << 16 | g << 8 | b);
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            colors.add(argb);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }

    private static MapDetailBatch batch(float scale, int alpha) {
        MapDetailBatch batch = new MapDetailBatch();
        batch.begin(TextureSetup.noTexture(), new ScreenRectangle(0, 0, 100, 100), scale, alpha);
        return batch;
    }

    @Test
    void meshesInBlocksArePlacedAndScaledOnlyWhenDrawn() {
        // A block one column in and two down from its chunk's corner, built once.
        MapDetailMesh mesh = new MapDetailMesh();
        mesh.rect(1, 2, 2, 3, 0, 0, 1, 1, 0xFF336699);
        mesh.trim();
        for (float scale : new float[] {8, 12.5f}) {
            MapDetailBatch batch = batch(scale, 255);
            batch.add(mesh, 40, -10);
            Corners corners = new Corners();
            batch.buildVertices(corners);
            assertEquals(4, corners.at.size());
            assertArrayEquals(new float[] {40 + scale, -10 + 2 * scale}, corners.at.get(0), 1e-4f);
            assertArrayEquals(
                    new float[] {40 + 2 * scale, -10 + 3 * scale}, corners.at.get(2), 1e-4f);
            assertEquals(0xFF336699, (int) corners.colors.get(0));
        }
    }

    @Test
    void theFadeAppliesAsTheyAreDrawn() {
        MapDetailMesh mesh = new MapDetailMesh();
        mesh.rect(0, 0, 1, 1, 0, 0, 1, 1, 0xFF112233);
        mesh.rect(0, 0, 1, 1, 0, 0, 1, 1, 0x80112233); // water half over it
        mesh.trim();
        MapDetailBatch batch = batch(10, 128);
        batch.add(mesh, 0, 0);
        Corners corners = new Corners();
        batch.buildVertices(corners);
        assertEquals(0x80112233, (int) corners.colors.get(0));
        assertEquals(0x40112233, (int) corners.colors.get(4));
    }

    @Test
    void everyChunksColumnsComeBeforeWhatHangsOverThem() {
        MapDetailMesh first = new MapDetailMesh();
        first.rect(0, 0, 1, 1, 0, 0, 1, 1, 0xFF000001);
        first.endColumns();
        first.rect(-0.5f, 0, 1, 1, 0, 0, 1, 1, 0xFF000002); // a piston arm over the next column
        first.trim();
        MapDetailMesh second = new MapDetailMesh();
        second.rect(0, 0, 1, 1, 0, 0, 1, 1, 0xFF000003);
        second.trim();
        MapDetailBatch batch = batch(4, 255);
        batch.add(first, 0, 0);
        batch.add(second, 64, 0);
        Corners corners = new Corners();
        batch.buildVertices(corners);
        assertEquals(12, corners.at.size());
        assertEquals(0xFF000001, (int) corners.colors.get(0));
        assertEquals(0xFF000003, (int) corners.colors.get(4));
        assertEquals(0xFF000002, (int) corners.colors.get(8), "drawn after both chunks' columns");
        assertFalse(batch.isEmpty());
        batch.release();
        assertTrue(batch.isEmpty());
    }

    @Test
    void chunksAreBuiltFromTheCenterOut() {
        // Chunks -2..2 across and 0..1 down, the view centered on chunk (1, 0).
        long[] order = MapDetailLayer.chunksNearestFirst(-2, 2, 0, 1, 24, 8);
        assertEquals(10, order.length);
        assertEquals(MapDetailLayer.chunkKey(1, 0), order[0]);
        assertEquals(MapDetailLayer.chunkKey(-2, 1), order[order.length - 1]);
    }

    @Test
    void texturesFadeInWithZoomAndOnBigScreens() {
        assertEquals(0.0, MapDetailLayer.detailFade(2.9, 1000));
        assertEquals(1.0, MapDetailLayer.detailFade(3.6, 1000));
        assertEquals(1.0, MapDetailLayer.detailFade(4.0, 40_000));
        // A screen showing too many columns fades them in as the view narrows, not all at once.
        assertEquals(0.0, MapDetailLayer.detailFade(4.0, 52_000));
        double half = MapDetailLayer.detailFade(4.0, 46_000);
        assertTrue(half > 0.4 && half < 0.6, "half way: " + half);
    }

    @Test
    void evictingAnOffScreenNeighborDoesNotInvalidateBorderMeshes(@TempDir Path tempDir)
            throws Exception {
        String dim = "minecraft:overworld";
        byte[] grass = new byte[SurfaceData.COLUMNS];
        byte[] stone = new byte[SurfaceData.COLUMNS];
        Arrays.fill(grass, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        Arrays.fill(stone, MapColor.STONE.getPackedId(MapColor.Brightness.NORMAL));
        short[] h64 = new short[SurfaceData.COLUMNS];
        Arrays.fill(h64, (short) 64);
        try (MapTileStore store =
                new MapTileStore(
                        tempDir,
                        "singleplayer:/tmp/detail-edges",
                        4L * 1024 * 1024,
                        msg -> fail(msg))) {
            // Border chunk (31, 0) in tile (0, 0) borders east neighbor tile (1, 0) at chunk (32,
            // 0).
            store.putChunk(dim, 31, 0, grass, 0, h64, 0, 1L);
            store.putChunk(dim, 32, 0, grass, 0, h64, 0, 1L);
            awaitTile(store, dim, 0, 0);
            awaitTile(store, dim, 1, 0);

            long[] recorded = new long[8];
            MapDetailLayer.aroundEdges(store, dim, 31, 0, recorded);
            assertFalse(MapDetailLayer.aroundEdgesChanged(store, dim, 31, 0, recorded));

            // Evict neighbor tile (1, 0) from RAM while keeping (0, 0) pinned.
            store.saveDirtyAsync(Integer.MAX_VALUE);
            for (int i = 2; i <= 250 && store.peekLoadedTile(dim, 1, 0) != null; i++) {
                store.advanceEpoch();
                store.advanceEpoch();
                store.getLoadedTile(dim, 0, 0); // pin (0, 0)
                store.putChunk(dim, i * 32, 64, grass, 0, h64, 0, 1L);
                awaitTile(store, dim, i, 2);
            }
            assertNull(store.peekLoadedTile(dim, 1, 0), "neighbor evicted");
            assertFalse(
                    MapDetailLayer.aroundEdgesChanged(store, dim, 31, 0, recorded),
                    "evicted neighbor keeps already-baked border relief");

            // Reload neighbor unchanged: still valid.
            store.flush();
            awaitTile(store, dim, 1, 0);
            assertFalse(MapDetailLayer.aroundEdgesChanged(store, dim, 31, 0, recorded));

            // Change neighbor's bordering edge chunk: now invalidated.
            store.putChunk(dim, 32, 0, stone, 0, h64, 0, 2L);
            assertTrue(MapDetailLayer.aroundEdgesChanged(store, dim, 31, 0, recorded));
        }
    }

    @Test
    void meshEvictionCapsTiedFramesWithoutDroppingCurrentFrame() {
        Long2ObjectOpenHashMap<MapDetailMesh> cache = new Long2ObjectOpenHashMap<>();
        for (int i = 0; i < 10; i++) {
            MapDetailMesh mesh = new MapDetailMesh();
            mesh.lastUsedFrame = 1;
            cache.put(MapDetailLayer.chunkKey(i, 0), mesh);
        }
        for (int i = 0; i < 3; i++) {
            MapDetailMesh mesh = new MapDetailMesh();
            mesh.lastUsedFrame = 2;
            cache.put(MapDetailLayer.chunkKey(i, 1), mesh);
        }
        MapDetailLayer.evictMeshes(cache, 8, 2);
        assertEquals(8, cache.size(), "trimmed cleanly to cap even when older frames tie");
        for (int i = 0; i < 3; i++) {
            assertNotNull(
                    cache.get(MapDetailLayer.chunkKey(i, 1)), "current frame meshes never evicted");
        }
    }

    private static void awaitTile(MapTileStore store, String dim, int tx, int tz)
            throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (store.getLoadedTile(dim, tx, tz) == null && System.nanoTime() < deadline) {
            store.requestTileAsync(dim, 0, tx, tz);
            store.drainCompleted();
            Thread.sleep(2);
        }
        assertNotNull(store.peekLoadedTile(dim, tx, tz));
    }
}
