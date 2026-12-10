package io.github.oqydhygf.pocket.client.screen;

import java.util.Arrays;

/**
 * One chunk's close-up block layer (see {@link MapDetailLayer}): textured quads in blocks from the
 * chunk's north-west corner, built once and drawn wherever the view puts the chunk ({@link
 * MapDetailBatch}). Its colors are drawn at full strength: the layer's fade applies as it is drawn.
 *
 * <p>Corners come in fours, in the GUI's front-face order: first those of every column, then (from
 * {@link #columnsEnd}) the top faces hanging over the columns beside them, which are drawn after
 * every chunk's columns.
 */
final class MapDetailMesh {
    private static final int MIN_VERTICES = 64;

    private float[] xy = new float[MIN_VERTICES * 2];
    private float[] uv = new float[MIN_VERTICES * 2];
    private int[] colors = new int[MIN_VERTICES];
    private int vertices;
    private int columnsEnd = -1;

    // What it was built from (see MapDetailLayer#current): the darkness, the tile object and the
    // chunk's version in it, the tile's revision, and the edge revisions of the tiles around it
    // touches.
    float darkness;
    long tileId;
    int chunkVersion;
    long tileRevision;
    final long[] aroundEdges = new long[8];
    long lastUsedFrame;

    /** Adds one corner at {@code (x, y)} blocks from the chunk's corner. */
    void vertex(float x, float y, float u, float v, int argb) {
        if (vertices == colors.length) {
            xy = Arrays.copyOf(xy, xy.length * 2);
            uv = Arrays.copyOf(uv, uv.length * 2);
            colors = Arrays.copyOf(colors, colors.length * 2);
        }
        xy[vertices * 2] = x;
        xy[vertices * 2 + 1] = y;
        uv[vertices * 2] = u;
        uv[vertices * 2 + 1] = v;
        colors[vertices] = argb;
        vertices++;
    }

    /** An axis-aligned rectangle showing the uv rectangle {@code u0,v0 - u1,v1}. */
    void rect(
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float v0,
            float u1,
            float v1,
            int argb) {
        vertex(x0, y0, u0, v0, argb);
        vertex(x0, y1, u0, v1, argb);
        vertex(x1, y1, u1, v1, argb);
        vertex(x1, y0, u1, v0, argb);
    }

    /** Ends the columns: what is added from here on hangs over the columns beside its own. */
    void endColumns() {
        columnsEnd = vertices;
    }

    /** Gives back the room the arrays have beyond what the mesh holds, once it is built. */
    void trim() {
        if (columnsEnd < 0) columnsEnd = vertices;
        if (colors.length > vertices) {
            xy = Arrays.copyOf(xy, vertices * 2);
            uv = Arrays.copyOf(uv, vertices * 2);
            colors = Arrays.copyOf(colors, vertices);
        }
    }

    int vertices() {
        return vertices;
    }

    int columnsEnd() {
        return columnsEnd < 0 ? vertices : columnsEnd;
    }

    float x(int vertex) {
        return xy[vertex * 2];
    }

    float y(int vertex) {
        return xy[vertex * 2 + 1];
    }

    float u(int vertex) {
        return uv[vertex * 2];
    }

    float v(int vertex) {
        return uv[vertex * 2 + 1];
    }

    int color(int vertex) {
        return colors[vertex];
    }

    /** Roughly how many bytes it takes. */
    int bytes() {
        return 64 + colors.length * 20;
    }
}
