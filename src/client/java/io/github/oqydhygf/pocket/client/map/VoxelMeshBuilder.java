package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.VoxelChunkData;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Off-thread voxel mesh builder producing exact {@code DefaultVertexFormat.POSITION_TEX_COLOR}
 * vertex bytes (24 bytes/vertex, 96 bytes/quad).
 *
 * <p>Every block contributes its real model quads (so stairs, slabs, plants and fences keep their
 * shapes), tinted by its biome and shaded per face like vanilla, with the game's per-position model
 * variants and plant offsets. Faces against occluding neighbors are culled with the same rule the
 * game uses, including across section boundaries and adjacent chunks when present. Fluids are
 * tesselated like vanilla's fluid renderer: per-corner surface heights from their neighbors, full
 * height under the same fluid, flowing textures turned along the flow, and waterlogged blocks hold
 * water.
 *
 * <p>Quads are grouped into batches by texture and render layer (solid, cutout, translucent), one
 * after another in the vertex bytes. The see-through quads of the block atlas come with what it
 * takes to draw them back to front from any side ({@link BuiltMesh#translucent}).
 */
public final class VoxelMeshBuilder {
    public static final int VERTEX_BYTES = 24; // 3 floats + 2 floats + RGBA
    public static final int QUAD_BYTES = VERTEX_BYTES * 4;

    /**
     * Most quads one chunk may produce (24 MiB of vertices): many times what real terrain or builds
     * need, so only pathological chunks (e.g. a 3D checkerboard) hit it and give {@link
     * BuiltMesh#TOO_LARGE} instead of hundreds of megabytes.
     */
    public static final int MAX_QUADS = 1 << 18;

    /** Vertex capacity a mesh thread keeps between chunks; more is released after the build. */
    private static final long MAX_RETAINED_SCRATCH_BYTES = 16L * 1024 * 1024;

    private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

    /** Face indices follow {@code Direction.ordinal()}. */
    public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;

    /** Render layers, like vanilla's chunk section layers. */
    public static final int LAYER_SOLID = 0, LAYER_CUTOUT = 1, LAYER_TRANSLUCENT = 2;

    public static final int LAYERS = 3;

    private static final float[] FACE_SHADE = {0.5f, 1.0f, 0.8f, 0.8f, 0.6f, 0.6f};
    private static final int[] OPPOSITE = {UP, DOWN, SOUTH, NORTH, EAST, WEST};

    /**
     * How much light each of the up to four blocks around a face corner takes from it with ambient
     * occlusion: a bit gentler than the game's, so terrain steps read without going murky.
     */
    private static final float AO_STRENGTH = 0.17f;

    // Per face: the axis the face looks along (0 = x, 1 = y, 2 = z), its sign, and the two axes
    // across the face.
    private static final int[] FACE_AXIS = {1, 1, 2, 2, 0, 0};
    private static final int[] FACE_SIGN = {-1, 1, -1, 1, -1, 1};
    private static final int[] FACE_U = {0, 0, 0, 0, 2, 2};
    private static final int[] FACE_V = {2, 2, 1, 1, 1, 1};

    /** Height of a fluid source surface (8/9), as vanilla. */
    private static final float MAX_FLUID_HEIGHT = 0.8888889f;

    private static final float FLUID_INSET = 0.001f;

    /** Tint layer id used in the tint cache for a state's fluid. */
    private static final int FLUID_TINT = 0xFE;

    /**
     * One model quad in block-local coordinates: {@code pos} holds four xyz vertices, {@code uv}
     * four uv pairs in the {@code texture}'s space. {@code cullFace} is the face it hides against
     * (-1 never culled). {@code color} multiplies the quad (ARGB, -1 for none).
     */
    public record Quad(
            float[] pos,
            float[] uv,
            int tintIndex,
            boolean shade,
            int direction,
            int cullFace,
            int layer,
            int texture,
            int color) {
        /** A solid block-atlas quad. */
        public Quad(
                float[] pos,
                float[] uv,
                int tintIndex,
                boolean shade,
                int direction,
                int cullFace) {
            this(pos, uv, tintIndex, shade, direction, cullFace, LAYER_SOLID, 0, -1);
        }
    }

    public static final Quad[] NO_QUADS = new Quad[0];

    /**
     * How a fluid draws: its kind ({@code type}, equal for the same fluid), its own surface height
     * (level / 9), and atlas uv rectangles {@code {u0, v0, u1, v1}} of its still, flowing and
     * overlay (sides against glass and leaves, may be null) sprites.
     */
    public record Fluid(
            int type,
            float ownHeight,
            float[] still,
            float[] flowing,
            float @Nullable [] overlay,
            int layer) {}

    /** How block states look; implemented from the client's models and textures. */
    public interface Appearance {
        /** Model quads of a block state, or {@link #NO_QUADS} when it draws nothing. */
        Quad[] quads(int stateId);

        /** Model quads of a block state at a world position (random model variants). */
        default Quad[] quads(int stateId, int x, int y, int z) {
            return quads(stateId);
        }

        /**
         * Called on the render thread for every state of a chunk before it is meshed, so looks that
         * can only be computed there (block entity models) are ready.
         */
        default void prepare(int stateId) {}

        /** The fluid a state holds (liquids and waterlogged blocks), or {@code null}. */
        @Nullable Fluid fluid(int stateId);

        /** Whether {@code face} of {@code stateId} shows against {@code neighborId} (0 = air). */
        boolean faceVisible(int stateId, int neighborId, int face);

        /**
         * Whether a fluid face pointing along {@code face}, {@code height} tall, is hidden by the
         * block {@code stateId} next to it (vanilla's fluid face occlusion).
         */
        default boolean fluidFaceOccluded(int stateId, int face, float height) {
            if (stateId <= 0 || fluid(stateId) != null) return false;
            return face != UP || height >= 1.0f;
        }

        /** Whether a state is solid, for fluid surface heights next to it. */
        default boolean solid(int stateId) {
            return stateId > 0 && fluid(stateId) == null;
        }

        /** Whether a state blocks motion, for the direction fluids flow next to it. */
        default boolean blocksMotion(int stateId) {
            return solid(stateId);
        }

        /** Whether fluid sides against this state use the fluid's overlay sprite. */
        default boolean fluidOverlay(int stateId) {
            return false;
        }

        /** Whether a state's cutout quads draw opaque (leaves with the game's opaque leaves). */
        default boolean forceOpaque(int stateId) {
            return false;
        }

        /**
         * Whether a state shades the faces around it with ambient occlusion, like the game's smooth
         * lighting does for full solid blocks.
         */
        default boolean ambientOccluder(int stateId) {
            return false;
        }

        /**
         * Whether a state's own faces take ambient occlusion: not light sources or models that turn
         * it off, like the game.
         */
        default boolean ambientOcclusion(int stateId) {
            return true;
        }

        /**
         * Writes a state's model offset at a world position into {@code out} and returns {@code
         * true}, or returns {@code false} when it has none.
         */
        default boolean offset(int stateId, int x, int y, int z, float[] out) {
            return false;
        }

        /** ARGB tint for a tinted quad of {@code stateId} in {@code biomeId} (-1 unknown). */
        int tint(int stateId, int tintIndex, int biomeId, int x, int y, int z);

        /** ARGB tint of the fluid in {@code stateId}. */
        default int fluidTint(int stateId, int biomeId, int x, int y, int z) {
            return 0xFFFFFFFF;
        }

        /**
         * Atlas uv rectangle of a state's face for coarse previews, or {@code null} when unknown.
         */
        float @Nullable [] faceUv(int stateId, int face);

        /** Tint layer of a state's face for coarse previews, or -1. */
        int faceTintIndex(int stateId, int face);

        /** Atlas uv rectangle of a near-white sprite used to draw untextured fallback colors. */
        float[] plainUv();
    }

    /**
     * Built chunk geometry. {@code batches} holds {@code (key, quadCount)} pairs in the order their
     * quads appear in {@code vertexBytes}; see {@link #batchKey}. {@code translucent} orders the
     * quads of the {@link #SORTED_KEY} batch, or is {@code null} when their order does not matter.
     */
    public record BuiltMesh(
            byte[] vertexBytes,
            int quadCount,
            int[] batches,
            @Nullable TranslucentQuads translucent) {
        public static final BuiltMesh EMPTY = new BuiltMesh(new byte[0], 0, new int[0], null);

        /** Returned (by identity) for a chunk with more than {@link #MAX_QUADS} quads. */
        public static final BuiltMesh TOO_LARGE = new BuiltMesh(new byte[0], 0, new int[0], null);

        /** Quads drawn in {@code layer}, over all textures. */
        public int layerQuads(int layer) {
            int sum = 0;
            for (int i = 0; i < batches.length; i += 2) {
                if (batchLayer(batches[i]) == layer) sum += batches[i + 1];
            }
            return sum;
        }
    }

    /** Batch key of a texture slot and render layer; batches are stored in ascending key order. */
    public static int batchKey(int texture, int layer) {
        return texture * LAYERS + layer;
    }

    public static int batchTexture(int key) {
        return key / LAYERS;
    }

    public static int batchLayer(int key) {
        return key % LAYERS;
    }

    /** The batch drawn back to front: see-through quads on the block atlas (texture slot 0). */
    public static final int SORTED_KEY = batchKey(0, LAYER_TRANSLUCENT);

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** Thrown (preallocated, no stack trace) to stop a build at {@link #MAX_QUADS}. */
    private static final class TooLarge extends RuntimeException {
        static final TooLarge INSTANCE = new TooLarge();

        private TooLarge() {
            super(null, null, false, false);
        }
    }

    private static final class Batch {
        byte[] out = new byte[16 * 1024];
        int len;
        // The block cell of each quad (see TranslucentQuads.cell).
        int[] cells = new int[64];
        int quads;
    }

    private static final class Scratch {
        final int[] cur = new int[VoxelChunkData.SECTION_BLOCKS];
        final Long2IntOpenHashMap tints = new Long2IntOpenHashMap();
        final float[] offset = new float[3];
        final float[] weighted = new float[2];
        final float[] ao = new float[4];
        Batch[] batches = new Batch[8];
        int totalQuads;
        // Neighborhood of the chunk being built.
        VoxelChunkData chunk;
        @Nullable VoxelChunkData[] around = new VoxelChunkData[9];
        int curSectionY;

        void reset() {
            for (Batch b : batches) {
                if (b != null) {
                    b.len = 0;
                    b.quads = 0;
                }
            }
            totalQuads = 0;
            tints.clear();
        }

        /** Drops buffers grown by an unusually large chunk instead of keeping them forever. */
        void releaseIfOversized() {
            long retained = 0;
            for (Batch b : batches) {
                if (b != null) retained += b.out.length + 4L * b.cells.length;
            }
            if (retained > MAX_RETAINED_SCRATCH_BYTES) batches = new Batch[8];
        }

        Batch batch(int key) {
            if (key >= batches.length) batches = Arrays.copyOf(batches, Math.max(key + 1, 16));
            Batch b = batches[key];
            if (b == null) batches[key] = b = new Batch();
            return b;
        }

        void putVertex(Batch b, float x, float y, float z, float u, float v, int rgba) {
            int p = b.len;
            if (p + VERTEX_BYTES > b.out.length) b.out = Arrays.copyOf(b.out, b.out.length * 2);
            byte[] out = b.out;
            putFloat(out, p, x);
            putFloat(out, p + 4, y);
            putFloat(out, p + 8, z);
            putFloat(out, p + 12, u);
            putFloat(out, p + 16, v);
            out[p + 20] = (byte) rgba;
            out[p + 21] = (byte) (rgba >>> 8);
            out[p + 22] = (byte) (rgba >>> 16);
            out[p + 23] = (byte) (rgba >>> 24);
            b.len = p + VERTEX_BYTES;
        }

        /** Ends a quad of four vertices made by the block at chunk-local {@code (x, y, z)}. */
        void endQuad(Batch b, int x, int y, int z) {
            if (++totalQuads > MAX_QUADS) throw TooLarge.INSTANCE;
            if (b.quads == b.cells.length) b.cells = Arrays.copyOf(b.cells, b.cells.length * 2);
            b.cells[b.quads++] = TranslucentQuads.cell(x, y, z);
        }

        private static void putFloat(byte[] dst, int pos, float v) {
            int bits = Float.floatToRawIntBits(v);
            if (LITTLE_ENDIAN) {
                dst[pos] = (byte) bits;
                dst[pos + 1] = (byte) (bits >>> 8);
                dst[pos + 2] = (byte) (bits >>> 16);
                dst[pos + 3] = (byte) (bits >>> 24);
            } else {
                dst[pos] = (byte) (bits >>> 24);
                dst[pos + 1] = (byte) (bits >>> 16);
                dst[pos + 2] = (byte) (bits >>> 8);
                dst[pos + 3] = (byte) bits;
            }
        }

        BuiltMesh finish() {
            int bytes = 0;
            int count = 0;
            for (Batch b : batches) {
                if (b != null && b.quads > 0) {
                    bytes += b.len;
                    count++;
                }
            }
            if (count == 0) return BuiltMesh.EMPTY;
            byte[] out = new byte[bytes];
            int[] keys = new int[count * 2];
            TranslucentQuads translucent = null;
            int p = 0;
            int k = 0;
            for (int key = 0; key < batches.length; key++) {
                Batch b = batches[key];
                if (b == null || b.quads == 0) continue;
                if (key == SORTED_KEY) translucent = TranslucentQuads.of(b.out, b.cells, b.quads);
                System.arraycopy(b.out, 0, out, p, b.len);
                p += b.len;
                keys[k++] = key;
                keys[k++] = b.quads;
            }
            return new BuiltMesh(out, bytes / QUAD_BYTES, keys, translucent);
        }

        /**
         * State at chunk-local {@code (x, z)} in {@code [-1, 16]} and world {@code y}, looking into
         * neighboring chunks; 0 (air) when unknown.
         */
        int at(int x, int y, int z) {
            int sy = y >> 4;
            int dx = x < 0 ? -1 : x > 15 ? 1 : 0;
            int dz = z < 0 ? -1 : z > 15 ? 1 : 0;
            if (dx == 0 && dz == 0) {
                if (sy == curSectionY) return cur[((y & 15) << 8) | (z << 4) | x];
                return chunk.stateAt(x, y, z);
            }
            VoxelChunkData data = around[(dz + 1) * 3 + dx + 1];
            return data == null ? 0 : data.stateAt(x & 15, y, z & 15);
        }
    }

    private VoxelMeshBuilder() {}

    /** Packs a tint and face shade into the little-endian RGBA vertex color. */
    static int vertexColor(int argb, float shade) {
        int r = Math.min(255, Math.round(((argb >>> 16) & 0xFF) * shade));
        int g = Math.min(255, Math.round(((argb >>> 8) & 0xFF) * shade));
        int b = Math.min(255, Math.round((argb & 0xFF) * shade));
        return r | (g << 8) | (b << 16) | 0xFF000000;
    }

    private static int multiply(int a, int b) {
        if (a == -1) return b;
        if (b == -1) return a;
        return TexturedColorizer.multiply(a, b);
    }

    private static int cachedTint(
            Scratch s,
            Appearance look,
            int stateId,
            int tintIndex,
            int biome,
            int x,
            int y,
            int z) {
        // By column too: a swamp's grass changes color from place to place within the biome.
        long key =
                ((long) stateId << 32)
                        | ((long) (z & 15) << 28)
                        | ((long) (x & 15) << 24)
                        | ((long) ((biome + 1) & 0xFFFF) << 8)
                        | (tintIndex & 0xFF);
        int tint = s.tints.getOrDefault(key, 0);
        if (tint == 0) {
            tint =
                    (tintIndex == FLUID_TINT
                                    ? look.fluidTint(stateId, biome, x, y, z)
                                    : look.tint(stateId, tintIndex, biome, x, y, z))
                            | 0xFF000000;
            s.tints.put(key, tint);
        }
        return tint;
    }

    /** Index of a neighboring chunk in the 3×3 {@code around} array. */
    public static int aroundIndex(int dx, int dz) {
        return (dz + 1) * 3 + dx + 1;
    }

    /**
     * Builds a chunk mesh relative to chunk-local X/Z {@code [0..16]} and world Y. Optional
     * horizontal neighbors ({@code north=-Z, south=+Z, east=+X, west=-X}) cull shared chunk
     * boundary faces when available.
     */
    public static BuiltMesh build(
            VoxelChunkData chunk,
            @Nullable VoxelChunkData north,
            @Nullable VoxelChunkData south,
            @Nullable VoxelChunkData east,
            @Nullable VoxelChunkData west,
            Appearance look) {
        VoxelChunkData[] around = new VoxelChunkData[9];
        around[aroundIndex(0, -1)] = north;
        around[aroundIndex(0, 1)] = south;
        around[aroundIndex(1, 0)] = east;
        around[aroundIndex(-1, 0)] = west;
        return build(chunk, around, 0, 0, look);
    }

    /**
     * Builds a chunk mesh at block origin {@code (originX, originZ)} with its neighbors in {@code
     * around} (3×3, see {@link #aroundIndex}; the center entry is ignored, missing ones are null).
     * Returns {@link BuiltMesh#TOO_LARGE} when the chunk would need more than {@link #MAX_QUADS}.
     */
    public static BuiltMesh build(
            VoxelChunkData chunk,
            @Nullable VoxelChunkData @Nullable [] around,
            int originX,
            int originZ,
            Appearance look) {
        if (chunk == null || chunk.nonEmptySectionCount() == 0) return BuiltMesh.EMPTY;
        Scratch s = SCRATCH.get();
        s.reset();
        s.chunk = chunk;
        Arrays.fill(s.around, null);
        if (around != null) {
            for (int i = 0; i < Math.min(9, around.length); i++) {
                if (i != 4) s.around[i] = around[i];
            }
        }
        int[] cur = s.cur;
        try {
            for (int sIdx = 0; sIdx < chunk.sectionCount; sIdx++) {
                VoxelChunkData.Section sec = chunk.sectionByIndex(sIdx);
                if (sec == null) continue;
                sec.unpackTo(cur);
                s.curSectionY = sec.sectionY;
                buildSection(s, look, sec, sIdx, originX, originZ);
            }
            return s.finish();
        } catch (TooLarge tooLarge) {
            return BuiltMesh.TOO_LARGE;
        } finally {
            s.chunk = null;
            Arrays.fill(s.around, null);
            s.releaseIfOversized();
        }
    }

    private static VoxelChunkData.@Nullable Section sideSection(
            Scratch s, int dx, int dz, int sectionY) {
        VoxelChunkData data = s.around[aroundIndex(dx, dz)];
        return data == null ? null : data.sectionAtY(sectionY);
    }

    private static void buildSection(
            Scratch s,
            Appearance look,
            VoxelChunkData.Section sec,
            int sIdx,
            int originX,
            int originZ) {
        int[] cur = s.cur;
        VoxelChunkData chunk = s.chunk;
        int baseY = sec.sectionY << 4;
        VoxelChunkData.Section above = chunk.sectionByIndex(sIdx + 1);
        VoxelChunkData.Section below = chunk.sectionByIndex(sIdx - 1);
        VoxelChunkData.Section nSec = sideSection(s, 0, -1, sec.sectionY);
        VoxelChunkData.Section sSec = sideSection(s, 0, 1, sec.sectionY);
        VoxelChunkData.Section eSec = sideSection(s, 1, 0, sec.sectionY);
        VoxelChunkData.Section wSec = sideSection(s, -1, 0, sec.sectionY);
        float[] offset = s.offset;
        for (int y = 0; y < 16; y++) {
            int wy = baseY + y;
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int id = cur[(y << 8) | (z << 4) | x];
                    if (id == 0) continue;
                    int biome = sec.biomeAt(x, y, z);
                    Fluid fluid = look.fluid(id);
                    if (fluid != null)
                        emitFluid(s, look, id, fluid, biome, x, wy, z, originX, originZ);
                    Quad[] quads = look.quads(id, originX + x, wy, originZ + z);
                    if (quads.length == 0) continue;
                    boolean opaque = look.forceOpaque(id);
                    float ox = x, oy = wy, oz = z;
                    if (look.offset(id, originX + x, wy, originZ + z, offset)) {
                        ox += offset[0];
                        oy += offset[1];
                        oz += offset[2];
                    }
                    boolean occlusion = look.ambientOcclusion(id);
                    int known = 0, visible = 0;
                    for (Quad quad : quads) {
                        int cull = quad.cullFace;
                        if (cull >= 0) {
                            int bit = 1 << cull;
                            if ((known & bit) == 0) {
                                known |= bit;
                                int nb =
                                        neighbor(
                                                cur, cull, x, y, z, above, below, nSec, sSec, eSec,
                                                wSec);
                                if (look.faceVisible(id, nb, cull)) visible |= bit;
                            }
                            if ((visible & bit) == 0) continue;
                        }
                        int argb =
                                quad.tintIndex >= 0
                                        ? cachedTint(
                                                s,
                                                look,
                                                id,
                                                quad.tintIndex,
                                                biome,
                                                originX + x,
                                                wy,
                                                originZ + z)
                                        : 0xFFFFFFFF;
                        int color = multiply(argb, quad.color);
                        float shade = quad.shade ? FACE_SHADE[quad.direction] : 1.0f;
                        int layer = opaque ? LAYER_SOLID : quad.layer;
                        Batch b = s.batch(batchKey(quad.texture, layer));
                        float[] p = quad.pos;
                        float[] uv = quad.uv;
                        float[] ao = s.ao;
                        boolean occluded =
                                occlusion
                                        && quad.direction >= 0
                                        && ambientOcclusion(
                                                s, look, quad.direction, p, x, wy, z, ao);
                        // Split an occluded quad along its brighter diagonal, so one dark corner
                        // shades its own corner instead of streaking across the face.
                        int first = occluded && ao[0] + ao[2] < ao[1] + ao[3] ? 1 : 0;
                        int flat = occluded ? 0 : vertexColor(color, shade);
                        for (int k = 0; k < 4; k++) {
                            int v = (first + k) & 3;
                            s.putVertex(
                                    b,
                                    ox + p[v * 3],
                                    oy + p[v * 3 + 1],
                                    oz + p[v * 3 + 2],
                                    uv[v * 2],
                                    uv[v * 2 + 1],
                                    occluded ? vertexColor(color, shade * ao[v]) : flat);
                        }
                        s.endQuad(b, x, wy, z);
                    }
                }
            }
        }
    }

    /** State next to {@code (x, y, z)} across {@code face}, or 0 (air) when unknown. */
    private static int neighbor(
            int[] cur,
            int face,
            int x,
            int y,
            int z,
            VoxelChunkData.@Nullable Section above,
            VoxelChunkData.@Nullable Section below,
            VoxelChunkData.@Nullable Section nSec,
            VoxelChunkData.@Nullable Section sSec,
            VoxelChunkData.@Nullable Section eSec,
            VoxelChunkData.@Nullable Section wSec) {
        switch (face) {
            case UP:
                if (y < 15) return cur[((y + 1) << 8) | (z << 4) | x];
                return above == null ? 0 : above.stateAt(x, 0, z);
            case DOWN:
                if (y > 0) return cur[((y - 1) << 8) | (z << 4) | x];
                return below == null ? 0 : below.stateAt(x, 15, z);
            case NORTH:
                if (z > 0) return cur[(y << 8) | ((z - 1) << 4) | x];
                return nSec == null ? 0 : nSec.stateAt(x, y, 15);
            case SOUTH:
                if (z < 15) return cur[(y << 8) | ((z + 1) << 4) | x];
                return sSec == null ? 0 : sSec.stateAt(x, y, 0);
            case WEST:
                if (x > 0) return cur[(y << 8) | (z << 4) | (x - 1)];
                return wSec == null ? 0 : wSec.stateAt(15, y, z);
            case EAST:
                if (x < 15) return cur[(y << 8) | (z << 4) | (x + 1)];
                return eSec == null ? 0 : eSec.stateAt(0, y, z);
            default:
                return 0;
        }
    }

    // ---------------------------------------------------------------------------------------
    // Ambient occlusion (the game's smooth lighting, without light levels)
    // ---------------------------------------------------------------------------------------

    /**
     * Ambient occlusion of each vertex of a quad facing {@code face} on the block at chunk-local
     * {@code (x, z)} and world {@code y}, into {@code out} (1 = unshaded). Like the game's smooth
     * lighting, each corner of the face darkens for the occluding blocks beside and diagonal to it
     * in the layer the face looks into: the next layer for faces on the block's side, the block's
     * own layer for faces inside it (slab tops, stair steps). Returns false, leaving {@code out}
     * alone, when nothing shades the quad or it does not lie flat across {@code face}'s axis.
     */
    private static boolean ambientOcclusion(
            Scratch s, Appearance look, int face, float[] p, int x, int y, int z, float[] out) {
        int axis = FACE_AXIS[face];
        float plane = p[axis];
        for (int v = 1; v < 4; v++) {
            if (Math.abs(p[v * 3 + axis] - plane) > 1e-4f) return false;
        }
        int sign = FACE_SIGN[face];
        int bx = x, by = y, bz = z;
        if (Math.abs(plane - (sign > 0 ? 1.0f : 0.0f)) < 1e-4f) {
            if (axis == 0) bx += sign;
            else if (axis == 1) by += sign;
            else bz += sign;
        }
        int ua = FACE_U[face], va = FACE_V[face];
        int mask = 0;
        for (int dv = -1; dv <= 1; dv++) {
            for (int du = -1; du <= 1; du++) {
                int nx = bx + (ua == 0 ? du : 0) + (va == 0 ? dv : 0);
                int ny = by + (ua == 1 ? du : 0) + (va == 1 ? dv : 0);
                int nz = bz + (ua == 2 ? du : 0) + (va == 2 ? dv : 0);
                if (look.ambientOccluder(s.at(nx, ny, nz))) mask |= aoBit(du, dv);
            }
        }
        if (mask == 0) return false;
        float c00 = aoCorner(mask, -1, -1);
        float c10 = aoCorner(mask, 1, -1);
        float c01 = aoCorner(mask, -1, 1);
        float c11 = aoCorner(mask, 1, 1);
        for (int v = 0; v < 4; v++) {
            // Faces smaller than the block (stair steps, slabs) take the shade where they are.
            float a = Math.clamp(p[v * 3 + ua], 0.0f, 1.0f);
            float b = Math.clamp(p[v * 3 + va], 0.0f, 1.0f);
            out[v] = (c00 * (1 - a) + c10 * a) * (1 - b) + (c01 * (1 - a) + c11 * a) * b;
        }
        return true;
    }

    /** Bit of an ambient occlusion mask for the neighbor at {@code (du, dv)} across a face. */
    private static int aoBit(int du, int dv) {
        return 1 << ((dv + 1) * 3 + du + 1);
    }

    /**
     * Light left at the face corner toward {@code (du, dv)}: less for each occluding block beside
     * it, diagonal to it (hidden when both sides occlude, like the game) and straight across.
     */
    private static float aoCorner(int mask, int du, int dv) {
        boolean side1 = (mask & aoBit(du, 0)) != 0;
        boolean side2 = (mask & aoBit(0, dv)) != 0;
        boolean corner = (side1 && side2) || (mask & aoBit(du, dv)) != 0;
        boolean center = (mask & aoBit(0, 0)) != 0;
        int count = (side1 ? 1 : 0) + (side2 ? 1 : 0) + (corner ? 1 : 0) + (center ? 1 : 0);
        return 1.0f - AO_STRENGTH * count;
    }

    // ---------------------------------------------------------------------------------------
    // Fluids (vanilla's FluidRenderer)
    // ---------------------------------------------------------------------------------------

    private static boolean sameFluid(Appearance look, Fluid fluid, int stateId) {
        if (stateId <= 0) return false;
        Fluid other = look.fluid(stateId);
        return other != null && other.type() == fluid.type();
    }

    /** Fluid surface height at a neighbor: 1 under the same fluid, -1 against solid blocks. */
    private static float fluidHeight(
            Scratch s, Appearance look, Fluid fluid, int stateId, int x, int y, int z) {
        Fluid other = stateId <= 0 ? null : look.fluid(stateId);
        if (other != null && other.type() == fluid.type()) {
            return sameFluid(look, fluid, s.at(x, y + 1, z)) ? 1.0f : other.ownHeight();
        }
        return look.solid(stateId) ? -1.0f : 0.0f;
    }

    /** Vanilla's averaged corner height of a fluid surface. */
    private static float cornerHeight(
            Scratch s,
            Appearance look,
            Fluid fluid,
            float self,
            float a,
            float b,
            int cx,
            int y,
            int cz) {
        if (a >= 1.0f || b >= 1.0f) return 1.0f;
        float[] acc = s.weighted;
        acc[0] = 0.0f;
        acc[1] = 0.0f;
        if (a > 0.0f || b > 0.0f) {
            float corner = fluidHeight(s, look, fluid, s.at(cx, y, cz), cx, y, cz);
            if (corner >= 1.0f) return 1.0f;
            addWeighted(acc, corner);
        }
        addWeighted(acc, self);
        addWeighted(acc, a);
        addWeighted(acc, b);
        return acc[1] == 0.0f ? 0.0f : acc[0] / acc[1];
    }

    private static void addWeighted(float[] acc, float height) {
        if (height >= 0.8f) {
            acc[0] += height * 10.0f;
            acc[1] += 10.0f;
        } else if (height >= 0.0f) {
            acc[0] += height;
            acc[1]++;
        }
    }

    private static float u(float[] rect, float f) {
        return rect[0] + (rect[2] - rect[0]) * f;
    }

    private static float v(float[] rect, float f) {
        return rect[1] + (rect[3] - rect[1]) * f;
    }

    private static void emitFluid(
            Scratch s,
            Appearance look,
            int id,
            Fluid fluid,
            int biome,
            int x,
            int y,
            int z,
            int originX,
            int originZ) {
        int up = s.at(x, y + 1, z);
        int down = s.at(x, y - 1, z);
        int north = s.at(x, y, z - 1);
        int south = s.at(x, y, z + 1);
        int west = s.at(x - 1, y, z);
        int east = s.at(x + 1, y, z);
        boolean renderUp = !sameFluid(look, fluid, up);
        boolean renderDown =
                !sameFluid(look, fluid, down)
                        && !look.fluidFaceOccluded(id, UP, 1.0f)
                        && !look.fluidFaceOccluded(down, DOWN, MAX_FLUID_HEIGHT);
        boolean renderNorth = sideShows(look, fluid, id, north, NORTH);
        boolean renderSouth = sideShows(look, fluid, id, south, SOUTH);
        boolean renderWest = sideShows(look, fluid, id, west, WEST);
        boolean renderEast = sideShows(look, fluid, id, east, EAST);
        if (!renderUp
                && !renderDown
                && !renderNorth
                && !renderSouth
                && !renderWest
                && !renderEast) {
            return;
        }
        int argb = cachedTint(s, look, id, FLUID_TINT, biome, originX + x, y, originZ + z);
        Batch batch = s.batch(batchKey(0, fluid.layer()));
        boolean translucent = fluid.layer() == LAYER_TRANSLUCENT;

        float self = sameFluid(look, fluid, up) ? 1.0f : fluid.ownHeight();
        float hNW, hNE, hSW, hSE;
        if (self >= 1.0f) {
            hNW = hNE = hSW = hSE = 1.0f;
        } else {
            float hN = fluidHeight(s, look, fluid, north, x, y, z - 1);
            float hS = fluidHeight(s, look, fluid, south, x, y, z + 1);
            float hE = fluidHeight(s, look, fluid, east, x + 1, y, z);
            float hW = fluidHeight(s, look, fluid, west, x - 1, y, z);
            hNE = cornerHeight(s, look, fluid, self, hN, hE, x + 1, y, z - 1);
            hNW = cornerHeight(s, look, fluid, self, hN, hW, x - 1, y, z - 1);
            hSE = cornerHeight(s, look, fluid, self, hS, hE, x + 1, y, z + 1);
            hSW = cornerHeight(s, look, fluid, self, hS, hW, x - 1, y, z + 1);
        }
        float bottom = renderDown ? FLUID_INSET : 0.0f;

        if (renderUp
                && !look.fluidFaceOccluded(
                        up, UP, Math.min(Math.min(hNW, hSW), Math.min(hSE, hNE)))) {
            hNW -= FLUID_INSET;
            hSW -= FLUID_INSET;
            hSE -= FLUID_INSET;
            hNE -= FLUID_INSET;
            float u00, v00, u01, v01, u10, v10, u11, v11;
            float flowX = 0.0f, flowZ = 0.0f;
            for (int face = NORTH; face <= EAST; face++) {
                int nx = x + (face == EAST ? 1 : face == WEST ? -1 : 0);
                int nz = z + (face == SOUTH ? 1 : face == NORTH ? -1 : 0);
                int nb = face == NORTH ? north : face == SOUTH ? south : face == WEST ? west : east;
                float distance = flowDistance(s, look, fluid, nb, nx, y, nz);
                if (distance != 0.0f) {
                    flowX += (nx - x) * distance;
                    flowZ += (nz - z) * distance;
                }
            }
            if (flowX == 0.0f && flowZ == 0.0f) {
                float[] still = fluid.still();
                u00 = still[0];
                v00 = still[1];
                u01 = u00;
                v01 = still[3];
                u10 = still[2];
                v10 = v01;
                u11 = u10;
                v11 = v00;
            } else {
                float angle = (float) Math.atan2(flowZ, flowX) - (float) (Math.PI / 2);
                float sin = (float) Math.sin(angle) * 0.25f;
                float cos = (float) Math.cos(angle) * 0.25f;
                float[] flow = fluid.flowing();
                u00 = u(flow, 0.5f + (-cos - sin));
                v00 = v(flow, 0.5f + (-cos + sin));
                u01 = u(flow, 0.5f + (-cos + sin));
                v01 = v(flow, 0.5f + (cos + sin));
                u10 = u(flow, 0.5f + (cos + sin));
                v10 = v(flow, 0.5f + (cos - sin));
                u11 = u(flow, 0.5f + (cos - sin));
                v11 = v(flow, 0.5f + (-cos - sin));
            }
            int rgba = vertexColor(argb, FACE_SHADE[UP]);
            s.putVertex(batch, x, y + hNW, z, u00, v00, rgba);
            s.putVertex(batch, x, y + hSW, z + 1, u01, v01, rgba);
            s.putVertex(batch, x + 1, y + hSE, z + 1, u10, v10, rgba);
            s.putVertex(batch, x + 1, y + hNE, z, u11, v11, rgba);
            s.endQuad(batch, x, y, z);
        }

        if (renderDown) {
            float[] still = fluid.still();
            int rgba = vertexColor(argb, FACE_SHADE[DOWN]);
            float by = y + bottom;
            s.putVertex(batch, x, by, z, still[0], still[1], rgba);
            s.putVertex(batch, x + 1, by, z, still[2], still[1], rgba);
            s.putVertex(batch, x + 1, by, z + 1, still[2], still[3], rgba);
            s.putVertex(batch, x, by, z + 1, still[0], still[3], rgba);
            s.endQuad(batch, x, y, z);
        }

        for (int face = NORTH; face <= EAST; face++) {
            float hh0, hh1, x0, z0, x1, z1;
            boolean render;
            int nb;
            switch (face) {
                case NORTH -> {
                    hh0 = hNW;
                    hh1 = hNE;
                    x0 = x;
                    x1 = x + 1;
                    z0 = z1 = z + FLUID_INSET;
                    render = renderNorth;
                    nb = north;
                }
                case SOUTH -> {
                    hh0 = hSE;
                    hh1 = hSW;
                    x0 = x + 1;
                    x1 = x;
                    z0 = z1 = z + 1 - FLUID_INSET;
                    render = renderSouth;
                    nb = south;
                }
                case WEST -> {
                    hh0 = hSW;
                    hh1 = hNW;
                    x0 = x1 = x + FLUID_INSET;
                    z0 = z + 1;
                    z1 = z;
                    render = renderWest;
                    nb = west;
                }
                default -> {
                    hh0 = hNE;
                    hh1 = hSE;
                    x0 = x1 = x + 1 - FLUID_INSET;
                    z0 = z;
                    z1 = z + 1;
                    render = renderEast;
                    nb = east;
                }
            }
            if (!render || look.fluidFaceOccluded(nb, face, Math.max(hh0, hh1))) continue;
            float[] sprite = fluid.flowing();
            boolean overlay = false;
            if (fluid.overlay() != null && look.fluidOverlay(nb)) {
                sprite = fluid.overlay();
                overlay = true;
            }
            float u0 = u(sprite, 0.0f);
            float u1 = u(sprite, 0.5f);
            float v01 = v(sprite, (1.0f - hh0) * 0.5f);
            float v02 = v(sprite, (1.0f - hh1) * 0.5f);
            float v1 = v(sprite, 0.5f);
            int rgba = vertexColor(argb, FACE_SHADE[face]);
            s.putVertex(batch, x0, y + hh0, z0, u0, v01, rgba);
            s.putVertex(batch, x1, y + hh1, z1, u1, v02, rgba);
            s.putVertex(batch, x1, y + bottom, z1, u1, v1, rgba);
            s.putVertex(batch, x0, y + bottom, z0, u0, v1, rgba);
            s.endQuad(batch, x, y, z);
            if (!overlay && translucent) {
                // The far side of see-through fluid shows through its near side.
                s.putVertex(batch, x0, y + hh0, z0, u0, v01, rgba);
                s.putVertex(batch, x0, y + bottom, z0, u0, v1, rgba);
                s.putVertex(batch, x1, y + bottom, z1, u1, v1, rgba);
                s.putVertex(batch, x1, y + hh1, z1, u1, v02, rgba);
                s.endQuad(batch, x, y, z);
            }
        }
    }

    private static boolean sideShows(Appearance look, Fluid fluid, int id, int neighbor, int face) {
        return !sameFluid(look, fluid, neighbor)
                && !look.fluidFaceOccluded(id, OPPOSITE[face], 1.0f);
    }

    /** One neighbor's contribution to the direction a fluid flows (vanilla's getFlow). */
    private static float flowDistance(
            Scratch s, Appearance look, Fluid fluid, int neighbor, int x, int y, int z) {
        Fluid other = neighbor <= 0 ? null : look.fluid(neighbor);
        if (other != null && other.type() != fluid.type()) return 0.0f;
        float height = other == null ? 0.0f : other.ownHeight();
        if (height == 0.0f) {
            if (look.blocksMotion(neighbor)) return 0.0f;
            int below = s.at(x, y - 1, z);
            Fluid under = below <= 0 ? null : look.fluid(below);
            if (under != null && under.type() != fluid.type()) return 0.0f;
            float belowHeight = under == null ? 0.0f : under.ownHeight();
            return belowHeight > 0.0f ? fluid.ownHeight() - (belowHeight - MAX_FLUID_HEIGHT) : 0.0f;
        }
        return fluid.ownHeight() - height;
    }

    // ---------------------------------------------------------------------------------------
    // Coarse previews from the 2D surface
    // ---------------------------------------------------------------------------------------

    /** Emits one axis-aligned box face with the full {@code uv} rectangle, CCW from outside. */
    private static void emitBoxFace(
            Scratch s,
            Batch b,
            int face,
            float x0,
            float y0,
            float z0,
            float x1,
            float y1,
            float z1,
            float[] uv,
            int rgba) {
        float u0 = uv[0], v0 = uv[1], u1 = uv[2], v1 = uv[3];
        switch (face) {
            case UP -> {
                s.putVertex(b, x0, y1, z0, u0, v0, rgba);
                s.putVertex(b, x0, y1, z1, u0, v1, rgba);
                s.putVertex(b, x1, y1, z1, u1, v1, rgba);
                s.putVertex(b, x1, y1, z0, u1, v0, rgba);
            }
            case DOWN -> {
                s.putVertex(b, x0, y0, z1, u0, v1, rgba);
                s.putVertex(b, x0, y0, z0, u0, v0, rgba);
                s.putVertex(b, x1, y0, z0, u1, v0, rgba);
                s.putVertex(b, x1, y0, z1, u1, v1, rgba);
            }
            case NORTH -> {
                s.putVertex(b, x1, y1, z0, u0, v0, rgba);
                s.putVertex(b, x1, y0, z0, u0, v1, rgba);
                s.putVertex(b, x0, y0, z0, u1, v1, rgba);
                s.putVertex(b, x0, y1, z0, u1, v0, rgba);
            }
            case SOUTH -> {
                s.putVertex(b, x0, y1, z1, u0, v0, rgba);
                s.putVertex(b, x0, y0, z1, u0, v1, rgba);
                s.putVertex(b, x1, y0, z1, u1, v1, rgba);
                s.putVertex(b, x1, y1, z1, u1, v0, rgba);
            }
            case WEST -> {
                s.putVertex(b, x0, y1, z0, u0, v0, rgba);
                s.putVertex(b, x0, y0, z0, u0, v1, rgba);
                s.putVertex(b, x0, y0, z1, u1, v1, rgba);
                s.putVertex(b, x0, y1, z1, u1, v0, rgba);
            }
            default -> {
                s.putVertex(b, x1, y1, z1, u0, v0, rgba);
                s.putVertex(b, x1, y0, z1, u0, v1, rgba);
                s.putVertex(b, x1, y0, z0, u1, v1, rgba);
                s.putVertex(b, x1, y1, z0, u1, v0, rgba);
            }
        }
        s.endQuad(b, (int) x0, (int) Math.floor(y0), (int) z0);
    }

    /** Depth of the walls hanging below a preview column at chunk borders, hiding seams. */
    private static final int PREVIEW_SKIRT_BLOCKS = 3;

    /**
     * Builds a coarse terrain preview from 2D map surface data (packed map colors, top block
     * heights and block words, as stored in map tiles): one textured top face per column plus walls
     * down to lower neighbors. Shown in the 3D view until the chunk's real voxel mesh is available,
     * so the view is never empty while streaming. Previews are opaque.
     */
    public static BuiltMesh buildSurfacePreview(
            byte[] packedColors,
            int colorOff,
            short[] heights,
            int heightOff,
            int @Nullable [] blocks,
            int blockOff,
            int originX,
            int originZ,
            Appearance look) {
        Scratch s = SCRATCH.get();
        s.reset();
        Batch batch = s.batch(batchKey(0, LAYER_SOLID));
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = (z << 4) | x;
                int mapColor = (packedColors[colorOff + i] & 0xFF) >> 2;
                int h = heights[heightOff + i];
                if (mapColor <= 0 || mapColor >= 64 || h == Short.MIN_VALUE) continue;
                int word = blocks == null ? 0 : blocks[blockOff + i];
                int stateId = SurfaceData.blockState(word);
                int biome = SurfaceData.blockBiome(word);
                Fluid fluid = stateId == 0 ? null : look.fluid(stateId);
                boolean drawFluid = fluid != null && look.quads(stateId).length == 0;
                float top = h + 1;
                for (int face = 0; face < 6; face++) {
                    if (face == DOWN) continue;
                    float bottom;
                    if (face == UP) {
                        bottom = top;
                    } else {
                        int nx = x + (face == EAST ? 1 : face == WEST ? -1 : 0);
                        int nz = z + (face == SOUTH ? 1 : face == NORTH ? -1 : 0);
                        bottom =
                                previewFloor(packedColors, colorOff, heights, heightOff, nx, nz, h);
                        if (bottom >= top) continue;
                    }
                    float[] uv = drawFluid ? fluid.still() : null;
                    int tintIndex = drawFluid ? FLUID_TINT : -1;
                    if (uv == null && stateId != 0) {
                        uv = look.faceUv(stateId, face);
                        tintIndex = look.faceTintIndex(stateId, face);
                    }
                    int argb;
                    if (uv == null) {
                        uv = look.plainUv();
                        argb = SurfaceData.argb((byte) ((mapColor << 2) | 1));
                    } else {
                        argb =
                                tintIndex >= 0
                                        ? cachedTint(
                                                s,
                                                look,
                                                stateId,
                                                tintIndex,
                                                biome,
                                                originX + x,
                                                h,
                                                originZ + z)
                                        : 0xFFFFFFFF;
                    }
                    int rgba = vertexColor(argb, FACE_SHADE[face]);
                    if (face == UP) {
                        int mask =
                                previewOcclusion(
                                        packedColors, colorOff, heights, heightOff, x, z, h);
                        if (mask == 0) {
                            emitBoxFace(s, batch, UP, x, top - 1, z, x + 1, top, z + 1, uv, rgba);
                        } else {
                            emitPreviewTop(s, batch, x, top, z, uv, argb, mask);
                        }
                    } else {
                        // One block-tall segment at a time so textures are never stretched.
                        for (float segTop = top; segTop > bottom; segTop -= 1.0f) {
                            float segBottom = Math.max(bottom, segTop - 1.0f);
                            emitBoxFace(
                                    s, batch, face, x, segBottom, z, x + 1, segTop, z + 1, uv,
                                    rgba);
                        }
                    }
                }
            }
        }
        return s.finish();
    }

    /**
     * Ambient occlusion mask (see {@link #aoBit}) of a preview column's top: the columns around it
     * in this chunk that rise above it.
     */
    private static int previewOcclusion(
            byte[] packedColors,
            int colorOff,
            short[] heights,
            int heightOff,
            int x,
            int z,
            int h) {
        int mask = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, nz = z + dz;
                if ((dx == 0 && dz == 0) || nx < 0 || nx > 15 || nz < 0 || nz > 15) continue;
                int i = (nz << 4) | nx;
                int nh = heights[heightOff + i];
                if (nh != Short.MIN_VALUE
                        && (packedColors[colorOff + i] & 0xFF) >> 2 != 0
                        && nh > h) {
                    mask |= aoBit(dx, dz);
                }
            }
        }
        return mask;
    }

    /** A preview column's top face, shaded per corner by the columns rising around it. */
    private static void emitPreviewTop(
            Scratch s, Batch b, int x, float top, int z, float[] uv, int argb, int mask) {
        float a00 = aoCorner(mask, -1, -1);
        float a01 = aoCorner(mask, -1, 1);
        float a11 = aoCorner(mask, 1, 1);
        float a10 = aoCorner(mask, 1, -1);
        float u0 = uv[0], v0 = uv[1], u1 = uv[2], v1 = uv[3];
        // Same corners as emitBoxFace's top, split along the brighter diagonal.
        float[] xs = {x, x, x + 1, x + 1};
        float[] zs = {z, z + 1, z + 1, z};
        float[] us = {u0, u0, u1, u1};
        float[] vs = {v0, v1, v1, v0};
        float[] ao = {a00, a01, a11, a10};
        int first = ao[0] + ao[2] < ao[1] + ao[3] ? 1 : 0;
        for (int k = 0; k < 4; k++) {
            int v = (first + k) & 3;
            s.putVertex(b, xs[v], top, zs[v], us[v], vs[v], vertexColor(argb, ao[v]));
        }
        s.endQuad(b, x, (int) Math.floor(top) - 1, z);
    }

    /** Bottom Y of the wall a preview column needs toward neighbor {@code (x, z)}. */
    private static float previewFloor(
            byte[] packedColors,
            int colorOff,
            short[] heights,
            int heightOff,
            int x,
            int z,
            int h) {
        if (x < 0 || x > 15 || z < 0 || z > 15) return h + 1 - PREVIEW_SKIRT_BLOCKS;
        int i = (z << 4) | x;
        int nh = heights[heightOff + i];
        if (nh == Short.MIN_VALUE || (packedColors[colorOff + i] & 0xFF) >> 2 == 0) {
            return h + 1 - PREVIEW_SKIRT_BLOCKS;
        }
        return Math.max(nh + 1, h + 1 - 24);
    }
}
