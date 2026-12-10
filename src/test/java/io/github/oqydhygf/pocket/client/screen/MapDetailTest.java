package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import org.junit.jupiter.api.Test;

class MapDetailTest {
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
}
