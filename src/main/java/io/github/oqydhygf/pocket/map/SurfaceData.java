package io.github.oqydhygf.pocket.map;

import com.google.common.hash.Hashing;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import net.fabricmc.fabric.api.event.registry.RegistryIdRemapCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Single shared surface definition used by both client and server so both sides produce
 * byte-identical surface data and identical hashes for any chunk.
 *
 * <p>Surface choice (open-sky dimensions): scans down from the highest of the {@code
 * WORLD_SURFACE}, {@code MOTION_BLOCKING} and {@code MOTION_BLOCKING_NO_LEAVES} heightmaps (synced
 * to clients and persisted in region files) to the first block that draws anything, skipping only
 * invisible ones (barriers, light blocks, structure voids). That block is the column's surface. Its
 * {@link MapColor} is the column's color, unless it has none ({@link #isClear}: clear glass, panes,
 * torches...), in which case the color is that of the first colored block below it, so the classic
 * map still shows what lies under it.
 *
 * <p>Ceiling dimensions (such as The Nether) are sampled the same way by default, so their map
 * shows the roof and anything built on it. Sampled "under the roof" instead (the map's cavern view,
 * kept as its own map), a column is scanned downward from {@code minY + logicalHeight - 1} past the
 * solid roof into the first open air/non-colored space, then to the first non-{@code NONE} floor
 * block (falling back to the roof block if the column is solid all the way down). Both client and
 * server use the exact same rules, keeping canonical hashes byte-identical.
 *
 * <p>Under a surface that does not hide what lies below it (water, glass, panes, fences, leaves,
 * plants, rails...), a column also records its layers: every block under it that draws anything,
 * top first, each as its block state and how deep under the surface it lies ({@link #packLayer}),
 * down to the first one that hides everything under it ({@link #endsColumn}: a full opaque block, a
 * slab or carpet covering its whole block, lava) however far down that is, so the map can draw each
 * of them through the ones above. A run of one block (a pool of water, a stack of glass, a kelp
 * stalk) is one layer, as the game draws it as one; at most {@value #MAX_LAYERS} are kept.
 *
 * <p>Every column also records its block light (vanilla's light from torches, lava, glowstone...),
 * the brighter of the surface block's own and that of the block above it, so the map can show what
 * is lit. It rides in the column's word ({@link #packColumn}) beside how many layers it has.
 *
 * <p>Canonical encoding (column order {@code (lz << 4) | lx}): 256 packed color bytes ({@code
 * (mapColorId << 2) | brightnessId}, 0 for {@code MapColor.NONE}), 256 signed big-endian 16-bit
 * heights ({@link #NO_HEIGHT} for empty columns), 256 big-endian 32-bit block words ({@link
 * #packBlock}: the surface block state's global ID plus its biome, 0 when unknown), 256 big-endian
 * 32-bit column words, then every column's layer words in column order, big-endian 32-bit too.
 * Shading is strictly intra-chunk (comparing each column's height to {@code lz - 1}, with {@code lz
 * == 0} using {@code NORMAL}) so a chunk's canonical bytes never depend on neighboring chunks. The
 * drawn map shades by {@link #relief} instead, which also looks at neighboring chunks.
 *
 * <p>Block state IDs are the same on both sides of a connection (chunk packets rely on them) and
 * biome IDs follow the synchronized biome registry, so the block words hash identically too. Map
 * colors stay alongside them as the classic palette and as the fallback for unknown blocks.
 */
public final class SurfaceData {
    public static final int CHUNK_SIDE = 16;
    public static final int COLUMNS = 256;
    public static final short NO_HEIGHT = Short.MIN_VALUE;

    /** Most layers recorded under one column's surface. */
    public static final int MAX_LAYERS = 8;

    /** Most layer words one chunk holds. */
    public static final int MAX_CHUNK_LAYERS = COLUMNS * MAX_LAYERS;

    /** Longest canonical encoding of a chunk, with every column's layers. */
    public static final int MAX_CANONICAL_BYTES =
            COLUMNS + COLUMNS * 2 + COLUMNS * 4 + COLUMNS * 4 + MAX_CHUNK_LAYERS * 4;

    /** Low bits of a block word: the global block state ID (0 = unknown). */
    public static final int STATE_BITS = 20;

    public static final int STATE_MASK = (1 << STATE_BITS) - 1;
    private static final int BIOME_FIELD_MAX = (1 << (32 - STATE_BITS)) - 1;

    /**
     * Bumped whenever the same chunk samples to different surface data, so clients and servers (and
     * saved tiles) of different versions never compare hashes of differently sampled chunks.
     */
    public static final int FORMAT = 6;

    /**
     * Bumped whenever the same surface data draws differently ({@link #relief}, the classic colors,
     * the light in the images' alpha), so saved zoomed-out images are redrawn.
     */
    public static final int DRAWING = 6;

    /** Deepest a layer may lie under its column's surface, deeper than any world is tall. */
    public static final int MAX_DEPTH = (1 << (32 - STATE_BITS)) - 1;

    /**
     * Water deeper than this looks as deep as this: its color covers all but a hint of the floor.
     */
    public static final int MAX_WATER_DEPTH = 64;

    // A column word: how many layers lie under the column's surface in its low bits, the column's
    // block light (0 to 15) above them, then whether what lies under its layers is unknown.
    private static final int COUNT_MASK = 0xF;
    private static final int LIGHT_SHIFT = 4;
    private static final int LIGHT_MASK = 0xF;
    private static final int UNKNOWN_BELOW = 1 << 8;

    /** The brightest block light, next to a torch, glowstone or lava. */
    public static final int MAX_LIGHT = 15;

    // Drawn images keep each pixel's light in its alpha: from LIT_ALPHA (unlit) up to 255 (fully
    // lit). Lower alpha is where an image fades out at the edge of what was explored.
    private static final int LIT_ALPHA = 128;
    private static final float[] LIGHT_GLOW = new float[MAX_LIGHT + 1];
    private static final int[] LIGHT_ALPHA = new int[MAX_LIGHT + 1];

    static {
        for (int level = 0; level <= MAX_LIGHT; level++) {
            // The game's brightness for a block light level, at its default brightness setting.
            float f = level / (float) MAX_LIGHT;
            float lit = f / (4.0f - 3.0f * f);
            float lifted = 1.0f - (float) Math.pow(1.0f - lit, 4);
            LIGHT_GLOW[level] = 0.5f * lit + 0.5f * lifted;
            LIGHT_ALPHA[level] = LIT_ALPHA + Math.round((255 - LIT_ALPHA) * LIGHT_GLOW[level]);
        }
    }

    private static final int WATER_COLOR = MapColor.WATER.id;

    /** Side of the height windows {@link #relief} reads: a chunk plus one column all around. */
    public static final int WINDOW = CHUNK_SIDE + 2;

    public static final int WINDOW_CELLS = WINDOW * WINDOW;

    /** Brightness of flat ground at sea level (out of 255), like the classic map's normal shade. */
    public static final int FLAT_SHADE = 220;

    // Relief shading: how much brighter ground facing the light (north-west) gets per block of
    // slope, and how much darker the foot (or brighter the brow) of a step gets per block of it.
    private static final float LIGHT_PER_BLOCK = 0.05f;
    private static final float FOOT_PER_BLOCK = 0.045f;
    private static final float BROW_PER_BLOCK = 0.02f;
    private static final int MAX_STEP = 2;

    // On stairs, how much brighter even steps are than odd ones.
    private static final float STAIR_BANDING = 0.03f;

    // Height shading: how much brighter ground is per block above the overworld's sea level, up to
    // HEIGHT_ABOVE blocks above it. Ground below it is left as it is: water already darkens with
    // depth, and superflat worlds, far below it, would otherwise all turn dark.
    private static final int SEA_LEVEL = 63;
    private static final float HEIGHT_PER_BLOCK = 0.0007f;
    private static final int HEIGHT_ABOVE = 128;
    // Precomputed relief base shade for every (2*around, 2*facing) pair (49×17 = 833 floats,
    // L1-fit).
    private static final int AROUND2_MIN = -24;
    private static final int AROUND2_SPAN = 49;
    private static final int FACING2_MIN = -8;
    private static final int FACING2_SPAN = 17;
    private static final float[] BASE_SHADE_LUT = new float[AROUND2_SPAN * FACING2_SPAN];
    // Relief brightness of flat ground at each height above sea level, clamped to 0..HEIGHT_ABOVE.
    private static final int[] FLAT_HEIGHT_LEVEL = new int[HEIGHT_ABOVE + 1];

    static {
        for (int a2 = AROUND2_MIN; a2 <= -AROUND2_MIN; a2++) {
            float around = 0.5f * a2;
            float slopeTerm = (around > 0 ? FOOT_PER_BLOCK : BROW_PER_BLOCK) * around;
            int row = (a2 - AROUND2_MIN) * FACING2_SPAN;
            for (int f2 = FACING2_MIN; f2 <= -FACING2_MIN; f2++) {
                float facing = 0.5f * f2;
                BASE_SHADE_LUT[row + (f2 - FACING2_MIN)] =
                        FLAT_SHADE / 255.0f + LIGHT_PER_BLOCK * facing - slopeTerm;
            }
        }
        for (int dy = 0; dy <= HEIGHT_ABOVE; dy++) {
            FLAT_HEIGHT_LEVEL[dy] = level(FLAT_SHADE / 255.0f + HEIGHT_PER_BLOCK * dy);
        }
    }

    // Water over what lies under it, per depth: how much of the water color covers that, and how
    // dark
    // the water itself gets.
    private static final float[] WATER_COVER = new float[MAX_WATER_DEPTH + 1];
    private static final float[] WATER_SHADE = new float[MAX_WATER_DEPTH + 1];

    static {
        for (int depth = 0; depth <= MAX_WATER_DEPTH; depth++) {
            WATER_COVER[depth] = (float) (0.3 + 0.6 * (1.0 - Math.exp(-depth / 6.0)));
            WATER_SHADE[depth] = (float) (1.0 - 0.45 * (1.0 - Math.exp(-depth / 16.0)));
        }
    }

    public static final byte STATUS_ABSENT = 0;
    public static final byte STATUS_PRESENT = 1;
    public static final byte STATUS_NOT_GENERATED = 2;
    public static final byte STATUS_UNAVAILABLE = 3;

    private static final int BRIGHTNESS_LOW = 0;
    private static final int BRIGHTNESS_NORMAL = 1;
    private static final int BRIGHTNESS_HIGH = 2;

    /** Precomputed 0xAARRGGBB lookup table for all 256 packed color+shade bytes. */
    private static final int[] ARGB_LUT = new int[256];

    // Precomputed classic map colors × relief shade (128..255) and classic water depth shading.
    private static final int[] SHADED_MAP_LUT = new int[64 * 128];
    private static final int[] WATER_DEEP_ARGB = new int[MAX_WATER_DEPTH + 1];
    private static final float[] WATER_COVER_INV = new float[MAX_WATER_DEPTH + 1];
    private static final float[] WATER_DEEP_R_T = new float[MAX_WATER_DEPTH + 1];
    private static final float[] WATER_DEEP_G_T = new float[MAX_WATER_DEPTH + 1];
    private static final float[] WATER_DEEP_B_T = new float[MAX_WATER_DEPTH + 1];

    static {
        for (int i = 0; i < 256; i++) ARGB_LUT[i] = MapColor.getColorFromPackedId(i);
        for (int c = 0; c < 64; c++) {
            int base = ARGB_LUT[(c << 2) | BRIGHTNESS_HIGH];
            int row = c << 7;
            for (int sh = 128; sh <= 255; sh++) {
                SHADED_MAP_LUT[row | (sh - 128)] = multiply(base, sh);
            }
        }
        int waterBase = ARGB_LUT[(WATER_COLOR << 2) | BRIGHTNESS_HIGH];
        for (int d = 0; d <= MAX_WATER_DEPTH; d++) {
            int deep = scale(waterBase, WATER_SHADE[d]);
            float t = WATER_COVER[d];
            WATER_DEEP_ARGB[d] = deep;
            WATER_COVER_INV[d] = 1.0f - t;
            WATER_DEEP_R_T[d] = ((deep >>> 16) & 0xFF) * t;
            WATER_DEEP_G_T[d] = ((deep >>> 8) & 0xFF) * t;
            WATER_DEEP_B_T[d] = (deep & 0xFF) * t;
        }
    }

    /** Per-thread reusable scratch buffers to avoid allocations in hot sampling/encoding paths. */
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final byte[] baseColors = new byte[COLUMNS];
        final byte[] canonical = new byte[MAX_CANONICAL_BYTES];
        final int[] layers = new int[MAX_CHUNK_LAYERS];
        final byte[] deflateBuf = new byte[4096];
        final int[] blockPalette = new int[COLUMNS];
        final LoadedLookup loaded = new LoadedLookup();
        final byte[] blockIndices = new byte[COLUMNS];
        final byte[] packedColors = new byte[COLUMNS];
        final int[] shade = new int[COLUMNS];
        final int[] floorShade = new int[COLUMNS];
        final int[] chunkPixels = new int[COLUMNS];
        final Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        // Made on first use: only the map server's threads answering fast syncs need one.
        Deflater fastDeflater;
        final Inflater inflater = new Inflater();
    }

    private SurfaceData() {}

    public static int argb(byte packedColor) {
        return ARGB_LUT[packedColor & 0xFF];
    }

    /**
     * Packs a surface block into one word: the global block state ID in the low {@value
     * #STATE_BITS} bits and {@code biomeId + 1} above them (0 when the biome is unknown). Returns 0
     * (unknown block) when the state ID does not fit.
     */
    public static int packBlock(int stateId, int biomeId) {
        if (stateId <= 0 || stateId > STATE_MASK) return 0;
        int biomeField = biomeId < 0 || biomeId >= BIOME_FIELD_MAX ? 0 : biomeId + 1;
        return (biomeField << STATE_BITS) | stateId;
    }

    /** Global block state ID of a block word, or 0 when unknown. */
    public static int blockState(int block) {
        return block & STATE_MASK;
    }

    /** Biome registry ID of a block word, or -1 when unknown. */
    public static int blockBiome(int block) {
        return (block >>> STATE_BITS) - 1;
    }

    /**
     * Packs a column's word: how many layers lie under its surface (0 to {@value #MAX_LAYERS}) and
     * its block light (0 to 15).
     */
    public static int packColumn(int layers, int light) {
        return Math.clamp(light, 0, MAX_LIGHT) << LIGHT_SHIFT | Math.clamp(layers, 0, MAX_LAYERS);
    }

    /** How many layers lie under a column's surface, from its column word. */
    public static int layerCount(int column) {
        return column & COUNT_MASK;
    }

    /** A column word with its block light set to {@code light} (0 to 15). */
    public static int withLight(int column, int light) {
        return (column & ~(LIGHT_MASK << LIGHT_SHIFT))
                | Math.clamp(light, 0, MAX_LIGHT) << LIGHT_SHIFT;
    }

    /** The block light over a column (0 to 15), from its column word. */
    public static int columnLight(int column) {
        return (column >>> LIGHT_SHIFT) & LIGHT_MASK;
    }

    /**
     * A column word marked as read from an older version, which recorded one block under a column's
     * surface at most: what lies under its layers is unknown, not the void.
     */
    public static int withUnknownBelow(int column) {
        return column | UNKNOWN_BELOW;
    }

    /** Whether what lies under a column's layers is unknown ({@link #withUnknownBelow}). */
    public static boolean isUnknownBelow(int column) {
        return (column & UNKNOWN_BELOW) != 0;
    }

    /**
     * Packs a layer: the global block state ID of a block under a column's surface (0 when unknown)
     * above how many blocks under the surface it lies (1 to {@value #MAX_DEPTH}).
     */
    public static int packLayer(int depth, int stateId) {
        int d = Math.clamp(depth, 1, MAX_DEPTH);
        return (d << STATE_BITS) | (stateId > 0 && stateId <= STATE_MASK ? stateId : 0);
    }

    /** How many blocks under its column's surface a layer lies. */
    public static int layerDepth(int layer) {
        return layer >>> STATE_BITS;
    }

    /** Global block state ID of a layer, or 0 when unknown. */
    public static int layerState(int layer) {
        return layer & STATE_MASK;
    }

    /**
     * Where the layers of column {@code column} start in its chunk's layer words: how many the
     * columns before it have, from their column words at {@code off}.
     */
    public static int layerStart(int[] columns, int off, int column) {
        int start = 0;
        for (int i = 0; i < column; i++) start += layerCount(columns[off + i]);
        return start;
    }

    /** How many layer words a chunk holds, from its column words at {@code off}. */
    public static int layerTotal(int[] columns, int off) {
        return layerStart(columns, off, COLUMNS);
    }

    /**
     * How brightly a block light level lights what it shines on, 0 (unlit) to 1 (full): the game's
     * own brightness curve at its default brightness setting.
     */
    public static float lightGlow(int light) {
        return LIGHT_GLOW[Math.clamp(light, 0, MAX_LIGHT)];
    }

    /**
     * The alpha a drawn map image keeps a pixel's block light in (see {@link #rasterizeChunkArgb}):
     * {@value #LIT_ALPHA} when unlit, up to 255 when fully lit.
     */
    public static int lightAlpha(int light) {
        return LIGHT_ALPHA[Math.clamp(light, 0, MAX_LIGHT)];
    }

    /** Colors one chunk of surface data; installed by the client to draw with block textures. */
    public interface Colorizer {
        /**
         * Writes 256 ARGB pixels ({@code (lz << 4) | lx} order) for one chunk whose north-west
         * column is at world {@code (originX, originZ)}. {@code packed} holds the map colors,
         * {@code blocks} and {@code columns} the block and column words from {@code blockOff} (or
         * {@code null} when none were recorded), {@code layers} the chunk's layer words, {@code
         * shade} each column's {@link #relief} brightness and {@code floorShade} that of the ground
         * under water or a see-through surface.
         */
        void colorChunk(
                byte[] packed,
                int @Nullable [] blocks,
                int @Nullable [] columns,
                int @Nullable [] layers,
                int blockOff,
                int[] shade,
                int[] floorShade,
                int originX,
                int originZ,
                int[] out);

        /** Changes whenever the produced colors change, so cached images can be rebuilt. */
        int signature();
    }

    /** The classic in-game map palette. */
    public static final Colorizer MAP_COLORS =
            new Colorizer() {
                @Override
                public void colorChunk(
                        byte[] packed,
                        int @Nullable [] blocks,
                        int @Nullable [] columns,
                        int @Nullable [] layers,
                        int blockOff,
                        int[] shade,
                        int[] floorShade,
                        int originX,
                        int originZ,
                        int[] out) {
                    if (columns == null || layers == null || layers.length == 0) {
                        for (int i = 0; i < COLUMNS; i++) {
                            byte p = packed[i];
                            if (p == 0) {
                                out[i] = 0;
                                continue;
                            }
                            if ((p & 0xFF) >> 2 == WATER_COLOR) {
                                out[i] = WATER_DEEP_ARGB[MAX_WATER_DEPTH];
                                continue;
                            }
                            int sh = shade[i];
                            out[i] =
                                    sh >= 128 && sh <= 255
                                            ? SHADED_MAP_LUT[((p & 0xFC) << 5) | (sh - 128)]
                                            : multiply(baseArgb(p), sh);
                        }
                        return;
                    }
                    short @Nullable [] flags = null;
                    int @Nullable [] mapColors = null;
                    int at = 0;
                    for (int i = 0; i < COLUMNS; i++) {
                        int count = layerCount(columns[blockOff + i]);
                        int first = at;
                        at += count;
                        byte p = packed[i];
                        if (p == 0) {
                            out[i] = 0;
                            continue;
                        }
                        if ((p & 0xFF) >> 2 == WATER_COLOR) {
                            // Water over the first colored thing under it (a plant, the seabed).
                            int under = 0;
                            int depth = MAX_WATER_DEPTH;
                            for (int k = first; k < first + count; k++) {
                                int state = layerState(layers[k]);
                                if (state <= 0) continue;
                                if (mapColors == null) {
                                    StateTable table = stateTable();
                                    flags = table.flags;
                                    mapColors = table.mapColors;
                                }
                                int ground = state < mapColors.length ? mapColors[state] : 0;
                                if (ground == 0) continue;
                                int fsh = floorShade[i];
                                under =
                                        (fsh & ~0xFF) == 0
                                                ? multiply255(ground, fsh)
                                                : multiply(ground, fsh);
                                depth = layerDepth(layers[k]);
                                break;
                            }
                            out[i] = overClassicWater(under, depth);
                            continue;
                        }
                        // A clear surface (glass, a torch...) shows the color of what lies under
                        // it, so it shades like that too.
                        int sh = shade[i];
                        if (count > 0 && blocks != null) {
                            int surfaceState = blockState(blocks[blockOff + i]);
                            if (surfaceState > 0) {
                                if (flags == null) {
                                    StateTable table = stateTable();
                                    flags = table.flags;
                                    mapColors = table.mapColors;
                                }
                                if (surfaceState < flags.length
                                        && (flags[surfaceState] & CLEAR) != 0) {
                                    sh = floorShade[i];
                                }
                            }
                        }
                        out[i] =
                                sh >= 128 && sh <= 255
                                        ? SHADED_MAP_LUT[((p & 0xFC) << 5) | (sh - 128)]
                                        : multiply(baseArgb(p), sh);
                    }
                }

                @Override
                public int signature() {
                    return 0x4D415031; // "MAP1"
                }
            };

    /** The full-brightness classic color of a packed map color, ignoring its stored shade. */
    public static int baseArgb(byte packedColor) {
        return ARGB_LUT[(packedColor & 0xFC) | BRIGHTNESS_HIGH];
    }

    /** Fast path for {@link #overWater} with classic map water color. */
    private static int overClassicWater(int floor, int depth) {
        int d = Math.clamp(depth, 0, MAX_WATER_DEPTH);
        if (floor == 0) return WATER_DEEP_ARGB[d];
        float u = WATER_COVER_INV[d];
        int r = (int) (((floor >>> 16) & 0xFF) * u + WATER_DEEP_R_T[d] + 0.5f);
        int g = (int) (((floor >>> 8) & 0xFF) * u + WATER_DEEP_G_T[d] + 0.5f);
        int b = (int) ((floor & 0xFF) * u + WATER_DEEP_B_T[d] + 0.5f);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    /** Exact {@link #multiply(int, int)} for {@code shade} in {@code 0..255}. */
    private static int multiply255(int argb, int shade) {
        int r = (((argb >>> 16) & 0xFF) * shade * 0x8081) >>> 23;
        int g = (((argb >>> 8) & 0xFF) * shade * 0x8081) >>> 23;
        int b = ((argb & 0xFF) * shade * 0x8081) >>> 23;
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    /**
     * The color of water {@code depth} blocks deep over ground of color {@code floor} (0 when
     * unknown): the ground shows through shallow water, and the water darkens as it deepens.
     */
    public static int overWater(int floor, int water, int depth) {
        int d = Math.clamp(depth, 0, MAX_WATER_DEPTH);
        int deep = scale(water, WATER_SHADE[d]);
        return floor == 0 ? deep : mix(floor, deep, WATER_COVER[d]);
    }

    /** How much of the water's own color covers what lies {@code depth} blocks under it, 0 to 1. */
    public static float waterCover(int depth) {
        return WATER_COVER[Math.clamp(depth, 0, MAX_WATER_DEPTH)];
    }

    /** How dark water is at {@code depth}, as a brightness multiplier. */
    public static float waterShade(int depth) {
        return WATER_SHADE[Math.clamp(depth, 0, MAX_WATER_DEPTH)];
    }

    /** Multiplies an opaque color by a brightness of {@code shade}/255. */
    public static int multiply(int argb, int shade) {
        int r = ((argb >>> 16) & 0xFF) * shade / 255;
        int g = ((argb >>> 8) & 0xFF) * shade / 255;
        int b = (argb & 0xFF) * shade / 255;
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    private static int scale(int argb, float factor) {
        return multiply(argb, Math.round(factor * 255));
    }

    private static int mix(int a, int b, float t) {
        float u = 1.0f - t;
        int r = Math.round(((a >>> 16) & 0xFF) * u + ((b >>> 16) & 0xFF) * t);
        int g = Math.round(((a >>> 8) & 0xFF) * u + ((b >>> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * u + (b & 0xFF) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private static volatile Colorizer colorizer = MAP_COLORS;

    public static Colorizer colorizer() {
        return colorizer;
    }

    public static void setColorizer(Colorizer next) {
        colorizer = next == null ? MAP_COLORS : next;
    }

    /** Biome registry ID of a holder, or -1 when it is not registered. */
    public static int biomeId(@Nullable Registry<Biome> biomes, Holder<Biome> holder) {
        if (biomes == null || !holder.isBound()) return -1;
        return biomes.getId(holder.value());
    }

    private static @Nullable Registry<Biome> biomeRegistry(LevelChunk chunk) {
        try {
            return chunk.getLevel().registryAccess().lookupOrThrow(Registries.BIOME);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static final class LoadedLookup implements BlockColorAt {
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private LevelChunkSection[] sections;
        private int minSectionY;
        private @Nullable Registry<Biome> biomes;
        private @Nullable Level level;
        private int originX;
        private int originZ;

        LoadedLookup bind(LevelChunk chunk, @Nullable Registry<Biome> biomes) {
            this.sections = chunk.getSections();
            this.minSectionY = chunk.getMinSectionY();
            this.biomes = biomes;
            this.level = chunk.getLevel();
            this.originX = chunk.getPos().getMinBlockX();
            this.originZ = chunk.getPos().getMinBlockZ();
            return this;
        }

        void release() {
            sections = null;
            biomes = null;
            level = null;
        }

        @Override
        public int blockLight(int lx, int y, int lz) {
            if (level == null) return 0;
            return level.getBrightness(LightLayer.BLOCK, pos.set(originX + lx, y, originZ + lz));
        }

        private @Nullable LevelChunkSection section(int sy) {
            int idx = sy - minSectionY;
            return idx < 0 || idx >= sections.length ? null : sections[idx];
        }

        @Override
        public boolean isSectionEmpty(int sectionY) {
            LevelChunkSection sec = section(sectionY);
            return sec == null || sec.hasOnlyAir();
        }

        @Override
        public int colorId(int lx, int y, int lz) {
            LevelChunkSection sec = section(y >> 4);
            if (sec == null || sec.hasOnlyAir()) return 0;
            return sec.getBlockState(lx, y & 15, lz)
                    .getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                    .id;
        }

        @Override
        public int stateId(int lx, int y, int lz) {
            LevelChunkSection sec = section(y >> 4);
            return sec == null ? 0 : Block.getId(sec.getBlockState(lx, y & 15, lz));
        }

        @Override
        public int biomeId(int lx, int y, int lz) {
            LevelChunkSection sec = section(y >> 4);
            if (sec == null || biomes == null) return -1;
            return SurfaceData.biomeId(
                    biomes,
                    sec.getNoiseBiome(
                            QuartPos.fromBlock(lx) & 3,
                            QuartPos.fromBlock(y) & 3,
                            QuartPos.fromBlock(lz) & 3));
        }
    }

    /** The layer words of a chunk with none. */
    public static final int[] NO_LAYERS = new int[0];

    /**
     * Samples a loaded {@link LevelChunk} into 256-entry arrays, also recording each column's block
     * word into {@code blocksOut} and column word into {@code columnsOut} when they are not {@code
     * null}. {@code underRoof} samples a ceiling dimension's caverns instead of its top.
     *
     * @return the chunk's layer words ({@link #NO_LAYERS} without {@code columnsOut})
     */
    public static int[] sampleLoadedChunk(
            LevelChunk chunk,
            byte[] packedColorsOut,
            int colorOff,
            short[] heightsOut,
            int hOff,
            int @Nullable [] blocksOut,
            int @Nullable [] columnsOut,
            int blockOff,
            boolean underRoof) {
        int minY = chunk.getMinY();
        int maxY = chunk.getMaxY();
        var dimType = chunk.getLevel().dimensionType();
        boolean hasCeiling = underRoof && dimType.hasCeiling();
        int ceilingTop = Math.min(maxY, minY + dimType.logicalHeight() - 1);
        int minSectionY = chunk.getMinSectionY();

        Scratch scratch = SCRATCH.get();
        byte[] baseColors = scratch.baseColors;
        LoadedLookup lookup =
                scratch.loaded.bind(chunk, blocksOut != null ? biomeRegistry(chunk) : null);
        try {
            if (hasCeiling) {
                sampleCeilingChunk(
                        lookup, minSectionY, minY, ceilingTop, baseColors, heightsOut, hOff);
            } else {
                Heightmap ws = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);
                Heightmap mb = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING);
                Heightmap mbnl =
                        chunk.getOrCreateHeightmapUnprimed(
                                Heightmap.Types.MOTION_BLOCKING_NO_LEAVES);
                for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                    int row = lz << 4;
                    for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                        int idx = row | lx;
                        long picked =
                                sampleOpenColumn(
                                        lookup,
                                        minSectionY,
                                        minY,
                                        maxY,
                                        lx,
                                        lz,
                                        ws.getHighestTaken(lx, lz),
                                        mb.getHighestTaken(lx, lz),
                                        mbnl.getHighestTaken(lx, lz));
                        baseColors[idx] = (byte) unpackPickedColor(picked);
                        heightsOut[hOff + idx] = unpackPickedHeight(picked);
                    }
                }
            }
            applyShades(baseColors, heightsOut, hOff, packedColorsOut, colorOff);
            return fillBlockLayers(
                    lookup, minY, baseColors, heightsOut, hOff, blocksOut, columnsOut, blockOff);
        } finally {
            lookup.release();
        }
    }

    /**
     * One column of a chunk sampled on its own ({@link #sampleLoadedColumn}), to update a saved
     * chunk in place ({@code MapTile#updateColumn}).
     */
    public static final class Column {
        /** Its map color ID (0 to 63, before shading), 0 when nothing is drawn. */
        public int color;

        public short height = NO_HEIGHT;

        /** Its block word. */
        public int block;

        /** Its column word: its light and how many of {@link #layers} it has. */
        public int column;

        /** Its layer words, top first. */
        public final int[] layers = new int[MAX_LAYERS];
    }

    /**
     * Samples column {@code (lx, lz)} of a loaded chunk into {@code out}, exactly as {@link
     * #sampleLoadedChunk} samples it with the rest of the chunk, its caverns when {@code
     * underRoof}.
     */
    public static void sampleLoadedColumn(
            LevelChunk chunk, int lx, int lz, boolean underRoof, Column out) {
        int minY = chunk.getMinY();
        int maxY = chunk.getMaxY();
        var dimType = chunk.getLevel().dimensionType();
        int minSectionY = chunk.getMinSectionY();

        LoadedLookup lookup = SCRATCH.get().loaded.bind(chunk, biomeRegistry(chunk));
        try {
            long picked;
            if (underRoof && dimType.hasCeiling()) {
                int ceilingTop = Math.min(maxY, minY + dimType.logicalHeight() - 1);
                picked = sampleCeilingColumn(lookup, minSectionY, minY, ceilingTop, lx, lz);
            } else {
                picked =
                        sampleOpenColumn(
                                lookup,
                                minSectionY,
                                minY,
                                maxY,
                                lx,
                                lz,
                                chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz),
                                chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, lx, lz),
                                chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, lx, lz));
            }
            int c = unpackPickedColor(picked);
            short h = unpackPickedHeight(picked);
            out.color = c;
            out.height = h;
            if (c == 0 || h == NO_HEIGHT) {
                out.block = 0;
                out.column = 0;
                return;
            }
            out.block = packBlock(lookup.stateId(lx, h, lz), lookup.biomeId(lx, h, lz));
            int sampled = sampleLayers(lookup, minY, lx, h, lz, out.layers, 0);
            out.column = withLight(sampled, lightOver(lookup, lx, h, lz));
        } finally {
            lookup.release();
        }
    }

    /**
     * Records the block light of a column of a loaded chunk again, where only its light changed:
     * its surface stays as recorded, and only the light over it is read.
     *
     * @return whether the recorded light changed
     */
    public static boolean updateLoadedLight(
            LevelChunk chunk,
            int lx,
            int lz,
            byte[] packedColors,
            int colorOff,
            short[] heights,
            int hOff,
            int[] columns,
            int blockOff) {
        int idx = (lz << 4) | lx;
        short h = heights[hOff + idx];
        // Columns with nothing drawn record no light (see fillBlockLayers).
        if (h == NO_HEIGHT || ((packedColors[colorOff + idx] & 0xFF) >> 2) == 0) return false;
        LoadedLookup lookup = SCRATCH.get().loaded.bind(chunk, null);
        try {
            int column = columns[blockOff + idx];
            int lit = withLight(column, lightOver(lookup, lx, h, lz));
            if (lit == column) return false;
            columns[blockOff + idx] = lit;
            return true;
        } finally {
            lookup.release();
        }
    }

    private static long packPicked(int colorId, int y) {
        return ((long) (colorId & 0x3F) << 32) | (y & 0xFFFFL);
    }

    private static int unpackPickedColor(long packed) {
        return (int) (packed >>> 32);
    }

    private static short unpackPickedHeight(long packed) {
        return (short) packed;
    }

    private static void sampleCeilingChunk(
            BlockColorAt lookup,
            int minSectionY,
            int minY,
            int ceilingTop,
            byte[] baseColors,
            short[] heightsOut,
            int hOff) {
        for (int lz = 0; lz < CHUNK_SIDE; lz++) {
            int row = lz << 4;
            for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                int idx = row | lx;
                long picked = sampleCeilingColumn(lookup, minSectionY, minY, ceilingTop, lx, lz);
                baseColors[idx] = (byte) unpackPickedColor(picked);
                heightsOut[hOff + idx] = unpackPickedHeight(picked);
            }
        }
    }

    private static long sampleOpenColumn(
            BlockColorAt lookup,
            int minSectionY,
            int minY,
            int maxY,
            int lx,
            int lz,
            int yWs,
            int yMb,
            int yMbnl) {
        // WORLD_SURFACE is the highest of the three; the others only stand in when it is missing.
        int start = Math.min(maxY, Math.max(yWs, Math.max(yMb, yMbnl)));
        if (start < minY) return packPicked(0, NO_HEIGHT);
        // The surface is the first block that draws anything; a clear one (glass, a torch...) takes
        // the color of the first colored block under it.
        int surface = NO_HEIGHT;
        for (int sy = start >> 4; sy >= minSectionY; sy--) {
            if (lookup.isSectionEmpty(sy)) continue;
            int topLy = sy == (start >> 4) ? (start & 15) : 15;
            int botLy = sy == (minY >> 4) ? (minY & 15) : 0;
            for (int ly = topLy; ly >= botLy; ly--) {
                int y = (sy << 4) | ly;
                int c = lookup.colorId(lx, y, lz);
                if (c != 0) return packPicked(c, surface == NO_HEIGHT ? y : surface);
                if (surface == NO_HEIGHT && isClear(lookup.stateId(lx, y, lz))) surface = y;
            }
        }
        return packPicked(0, NO_HEIGHT);
    }

    private static long sampleCeilingColumn(
            BlockColorAt lookup, int minSectionY, int minY, int ceilingTop, int lx, int lz) {
        boolean foundAir = false;
        int roofColor = 0;
        int roofY = NO_HEIGHT;
        for (int sy = (ceilingTop >> 4); sy >= minSectionY; sy--) {
            if (lookup.isSectionEmpty(sy)) {
                foundAir = true;
                continue;
            }
            int topLy = sy == (ceilingTop >> 4) ? (ceilingTop & 15) : 15;
            int botLy = sy == (minY >> 4) ? (minY & 15) : 0;
            for (int ly = topLy; ly >= botLy; ly--) {
                int y = (sy << 4) | ly;
                int c = lookup.colorId(lx, y, lz);
                if (!foundAir) {
                    if (c == 0) {
                        foundAir = true;
                    } else if (roofColor == 0) {
                        roofColor = c;
                        roofY = y;
                    }
                } else if (c != 0) {
                    return packPicked(c, y);
                }
            }
        }
        return roofColor != 0 ? packPicked(roofColor, roofY) : packPicked(0, NO_HEIGHT);
    }

    /**
     * Computes surface data from raw heightmap long arrays and a section color reader, used by the
     * server when reading unloaded chunks from storage without loading them.
     */
    @FunctionalInterface
    public interface BlockColorAt {
        /** Returns {@link MapColor#id} (0..63) at chunk-local {@code (lx, y, lz)}. */
        int colorId(int lx, int y, int lz);

        /**
         * Optional fast-path: returns {@code true} if the entire section has no colored or {@link
         * #isClear clear} blocks.
         */
        default boolean isSectionEmpty(int sectionY) {
            return false;
        }

        /** Global block state ID at chunk-local {@code (lx, y, lz)}, or 0 when unknown. */
        default int stateId(int lx, int y, int lz) {
            return 0;
        }

        /** Biome registry ID at chunk-local {@code (lx, y, lz)}, or -1 when unknown. */
        default int biomeId(int lx, int y, int lz) {
            return -1;
        }

        /** Block light (0 to 15) at chunk-local {@code (lx, y, lz)}, or 0 when unknown. */
        default int blockLight(int lx, int y, int lz) {
            return 0;
        }
    }

    /**
     * Samples a chunk from region storage, recording block words into {@code blocksOut} and column
     * words into {@code columnsOut}. {@code underRoof} samples a ceiling dimension's caverns (and
     * needs no heightmaps); otherwise the heightmaps pick the top.
     *
     * @return the chunk's layer words ({@link #NO_LAYERS} without {@code columnsOut})
     */
    public static int[] sampleFromStorage(
            long[] worldSurfaceRaw,
            long[] motionBlockingRaw,
            long[] motionBlockingNoLeavesRaw,
            int minY,
            int levelHeight,
            boolean underRoof,
            int logicalHeight,
            BlockColorAt colorLookup,
            byte[] packedColorsOut,
            int colorOff,
            short[] heightsOut,
            int hOff,
            int @Nullable [] blocksOut,
            int @Nullable [] columnsOut,
            int blockOff) {
        int maxY = minY + levelHeight - 1;
        int minSectionY = minY >> 4;
        byte[] baseColors = SCRATCH.get().baseColors;
        if (underRoof) {
            int ceilingTop = Math.min(maxY, minY + logicalHeight - 1);
            sampleCeilingChunk(
                    colorLookup, minSectionY, minY, ceilingTop, baseColors, heightsOut, hOff);
        } else {
            int bits = Mth.ceillog2(levelHeight + 1);
            SimpleBitStorage ws = bitStorage(bits, worldSurfaceRaw);
            SimpleBitStorage mb = bitStorage(bits, motionBlockingRaw);
            SimpleBitStorage mbnl = bitStorage(bits, motionBlockingNoLeavesRaw);

            for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                int row = lz << 4;
                for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                    int idx = row | lx;
                    long picked =
                            sampleOpenColumn(
                                    colorLookup,
                                    minSectionY,
                                    minY,
                                    maxY,
                                    lx,
                                    lz,
                                    ws == null ? minY - 1 : ws.get(idx) + minY - 1,
                                    mb == null ? minY - 1 : mb.get(idx) + minY - 1,
                                    mbnl == null ? minY - 1 : mbnl.get(idx) + minY - 1);
                    baseColors[idx] = (byte) unpackPickedColor(picked);
                    heightsOut[hOff + idx] = unpackPickedHeight(picked);
                }
            }
        }
        applyShades(baseColors, heightsOut, hOff, packedColorsOut, colorOff);
        return fillBlockLayers(
                colorLookup, minY, baseColors, heightsOut, hOff, blocksOut, columnsOut, blockOff);
    }

    /** Records each column's block and column words, and returns the chunk's layer words. */
    private static int[] fillBlockLayers(
            BlockColorAt lookup,
            int minY,
            byte[] baseColors,
            short[] heights,
            int hOff,
            int @Nullable [] blocksOut,
            int @Nullable [] columnsOut,
            int blockOff) {
        int[] layers = SCRATCH.get().layers;
        int total = 0;
        for (int idx = 0; idx < COLUMNS; idx++) {
            short y = heights[hOff + idx];
            boolean empty = baseColors[idx] == 0 || y == NO_HEIGHT;
            int lx = idx & 15;
            int lz = idx >>> 4;
            if (blocksOut != null) {
                blocksOut[blockOff + idx] =
                        empty ? 0 : packBlock(lookup.stateId(lx, y, lz), lookup.biomeId(lx, y, lz));
            }
            if (columnsOut != null) {
                if (empty) {
                    columnsOut[blockOff + idx] = 0;
                    continue;
                }
                int sampled = sampleLayers(lookup, minY, lx, y, lz, layers, total);
                total += layerCount(sampled);
                columnsOut[blockOff + idx] = withLight(sampled, lightOver(lookup, lx, y, lz));
            }
        }
        return total == 0 ? NO_LAYERS : Arrays.copyOf(layers, total);
    }

    /**
     * The block light over a column whose surface is at {@code y}: the brighter of the surface
     * block's own (a light source, or water and glass it shines through) and the block above it.
     */
    private static int lightOver(BlockColorAt lookup, int lx, int y, int lz) {
        return Math.max(lookup.blockLight(lx, y, lz), lookup.blockLight(lx, y + 1, lz));
    }

    /**
     * Writes the layers under a column whose surface is at {@code y} into {@code out} from {@code
     * at}: every block under it that draws anything ({@link #isDrawn}), top first, down to the
     * first that ends the column ({@link #endsColumn}) or the bottom of the world, at most {@value
     * #MAX_LAYERS}. A run of one block (the rest of a pool of water, a stack of glass, a plant's
     * lower half) belongs to the layer, or surface, at its top. Nothing is recorded under a surface
     * that ends the column itself.
     *
     * @return the column's word without its light: how many layers it wrote, marked {@link
     *     #withUnknownBelow} when it kept {@value #MAX_LAYERS} with more still under them, so the
     *     column is not taken for one open to the void
     */
    private static int sampleLayers(
            BlockColorAt lookup, int minY, int lx, int y, int lz, int[] out, int at) {
        int above = lookup.stateId(lx, y, lz);
        if (above == 0 || endsColumn(above)) return 0;
        // The lowest block of the run of the layer (or surface) just above.
        int runBottom = y;
        int n = 0;
        for (int fy = y - 1; fy >= minY; fy--) {
            if (lookup.isSectionEmpty(fy >> 4)) {
                // Skip to the top of the section below.
                fy &= ~15;
                continue;
            }
            int state = lookup.stateId(lx, fy, lz);
            if (!isDrawn(state)) continue;
            if (fy == runBottom - 1 && sameRun(state, above)) {
                runBottom = fy;
                continue;
            }
            if (n == MAX_LAYERS) return withUnknownBelow(packColumn(n, 0));
            out[at + n++] = packLayer(y - fy, state);
            above = state;
            runBottom = fy;
            if (endsColumn(state)) break;
        }
        return packColumn(n, 0);
    }

    private static SimpleBitStorage bitStorage(int bits, long[] raw) {
        if (raw == null) return null;
        int valuesPerLong = 64 / bits;
        int expectedLongs = (COLUMNS + valuesPerLong - 1) / valuesPerLong;
        if (raw.length != expectedLongs) return null;
        return new SimpleBitStorage(bits, COLUMNS, raw);
    }

    /** Applies canonical intra-chunk brightness shading to base {@link MapColor} IDs. */
    public static void applyShades(
            byte[] baseColorIds, short[] heights, int hOff, byte[] packedColorsOut, int colorOff) {
        for (int lz = 0; lz < CHUNK_SIDE; lz++) {
            int row = lz << 4;
            for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                int idx = row | lx;
                short northH = lz == 0 ? NO_HEIGHT : heights[hOff + idx - CHUNK_SIDE];
                packedColorsOut[colorOff + idx] =
                        packColor(baseColorIds[idx] & 0x3F, heights[hOff + idx], northH);
            }
        }
    }

    public static byte packColor(int mapColorId, short height, short northHeight) {
        if (mapColorId <= 0 || mapColorId >= 64) return 0;
        int brightness;
        if (northHeight == NO_HEIGHT || height == NO_HEIGHT) {
            brightness = BRIGHTNESS_NORMAL;
        } else if (height > northHeight) {
            brightness = BRIGHTNESS_HIGH;
        } else if (height < northHeight) {
            brightness = BRIGHTNESS_LOW;
        } else {
            brightness = BRIGHTNESS_NORMAL;
        }
        return (byte) ((mapColorId << 2) | brightness);
    }

    /**
     * Writes the canonical representation into {@code out} (at least {@value #MAX_CANONICAL_BYTES}
     * long): 256 colors, 256 big-endian short heights, 256 big-endian block words, 256 big-endian
     * column words ({@code null} ones are zeros), then as many big-endian layer words as the column
     * words count (0 without them).
     *
     * @return how many bytes it wrote
     */
    public static int writeCanonical(
            byte[] packedColors,
            int colorOff,
            short[] heights,
            int hOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            byte[] out) {
        System.arraycopy(packedColors, colorOff, out, 0, COLUMNS);
        int pos = COLUMNS;
        for (int i = 0; i < COLUMNS; i++) {
            short h = heights[hOff + i];
            out[pos++] = (byte) (h >>> 8);
            out[pos++] = (byte) h;
        }
        pos = writeWords(out, pos, blocks, blockOff, COLUMNS);
        pos = writeWords(out, pos, columns, blockOff, COLUMNS);
        int total = columns == null || layers == null ? 0 : layerTotal(columns, blockOff);
        return writeWords(out, pos, layers, 0, total);
    }

    private static int writeWords(byte[] out, int pos, int @Nullable [] words, int off, int n) {
        for (int i = 0; i < n; i++) {
            int w = words == null ? 0 : words[off + i];
            out[pos++] = (byte) (w >>> 24);
            out[pos++] = (byte) (w >>> 16);
            out[pos++] = (byte) (w >>> 8);
            out[pos++] = (byte) w;
        }
        return pos;
    }

    /** A 64-bit fingerprint of a chunk's canonical encoding ({@link #writeCanonical}). */
    public static long hashCanonical(
            byte[] packedColors,
            int colorOff,
            short[] heights,
            int hOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers) {
        byte[] buf = SCRATCH.get().canonical;
        int length =
                writeCanonical(
                        packedColors,
                        colorOff,
                        heights,
                        hOff,
                        blocks,
                        columns,
                        blockOff,
                        layers,
                        buf);
        return Hashing.farmHashFingerprint64().hashBytes(buf, 0, length).asLong();
    }

    /**
     * Compactly encodes one chunk's surface into a stream: PackBits RLE for the 256 packed colors,
     * followed by initial height + zero-run-aware zigzag-varint deltas for the 256 heights.
     */
    public static void writeCompactChunk(
            DataOutputStream out, byte[] colors, int colorOff, short[] heights, int hOff)
            throws IOException {
        writeRle(out, colors, colorOff, COLUMNS);
        short prev = heights[hOff];
        out.writeShort(prev);
        int i = 1;
        while (i < COLUMNS) {
            int zeros = 0;
            while (i + zeros < COLUMNS && heights[hOff + i + zeros] == prev) zeros++;
            if (zeros >= 1) {
                // Tag 0x00 followed by runLength (1..255) encodes a run of identical heights.
                int run = Math.min(zeros, 255);
                out.writeByte(0);
                out.writeByte(run);
                i += run;
            } else {
                short cur = heights[hOff + i];
                int diff = cur - prev;
                int zigzag = (diff << 1) ^ (diff >> 31);
                writeVarInt(out, zigzag);
                prev = cur;
                i++;
            }
        }
    }

    public static void readCompactChunk(
            DataInputStream in, byte[] colors, int colorOff, short[] heights, int hOff)
            throws IOException {
        readRle(in, colors, colorOff, COLUMNS);
        short prev = in.readShort();
        heights[hOff] = prev;
        int i = 1;
        while (i < COLUMNS) {
            int first = in.readUnsignedByte();
            if (first == 0) {
                int run = in.readUnsignedByte();
                if (run <= 0 || i + run > COLUMNS) throw new IOException("Invalid height zero run");
                Arrays.fill(heights, hOff + i, hOff + i + run, prev);
                i += run;
            } else {
                int zigzag = readVarIntTail(in, first);
                int diff = (zigzag >>> 1) ^ -(zigzag & 1);
                prev = (short) (prev + diff);
                heights[hOff + i] = prev;
                i++;
            }
        }
    }

    /**
     * Writes 256 block words as a small palette (varint size, then raw words) followed by
     * bit-packed palette indices. {@code null} or all-zero blocks cost one byte.
     */
    public static void writeBlockLayer(DataOutputStream out, int @Nullable [] blocks, int off)
            throws IOException {
        if (blocks == null) {
            out.writeByte(0);
            return;
        }
        int[] palette = SCRATCH.get().blockPalette;
        byte[] indices = SCRATCH.get().blockIndices;
        int size = 0;
        for (int i = 0; i < COLUMNS; i++) {
            int b = blocks[off + i];
            int p = 0;
            while (p < size && palette[p] != b) p++;
            if (p == size) palette[size++] = b;
            indices[i] = (byte) p;
        }
        if (size == 1 && palette[0] == 0) {
            out.writeByte(0);
            return;
        }
        writeVarInt(out, size);
        for (int i = 0; i < size; i++) out.writeInt(palette[i]);
        if (size == 1) return;
        int bits = Mth.ceillog2(size);
        int acc = 0;
        int accBits = 0;
        for (int i = 0; i < COLUMNS; i++) {
            acc |= (indices[i] & 0xFF) << accBits;
            accBits += bits;
            while (accBits >= 8) {
                out.writeByte(acc & 0xFF);
                acc >>>= 8;
                accBits -= 8;
            }
        }
        if (accBits > 0) out.writeByte(acc & 0xFF);
    }

    /** Reads a block layer written by {@link #writeBlockLayer}; {@code blocks} may be null. */
    public static void readBlockLayer(DataInputStream in, int @Nullable [] blocks, int off)
            throws IOException {
        int size = readVarInt(in);
        if (size < 0 || size > COLUMNS) {
            throw new IOException("Invalid block palette size: " + size);
        }
        if (size == 0) {
            if (blocks != null) Arrays.fill(blocks, off, off + COLUMNS, 0);
            return;
        }
        int[] palette = new int[size];
        for (int i = 0; i < size; i++) palette[i] = in.readInt();
        if (size == 1) {
            if (blocks != null) Arrays.fill(blocks, off, off + COLUMNS, palette[0]);
            return;
        }
        int bits = Mth.ceillog2(size);
        int mask = (1 << bits) - 1;
        int acc = 0;
        int accBits = 0;
        for (int i = 0; i < COLUMNS; i++) {
            while (accBits < bits) {
                acc |= in.readUnsignedByte() << accBits;
                accBits += 8;
            }
            int p = acc & mask;
            acc >>>= bits;
            accBits -= bits;
            if (p >= size) throw new IOException("Block palette index out of range");
            if (blocks != null) blocks[off + i] = palette[p];
        }
    }

    /**
     * Writes a chunk's layer words: how many there are, then each one's block state and depth as
     * varints. Their columns are told by the column words, written before them.
     */
    public static void writeLayers(DataOutputStream out, int @Nullable [] layers, int count)
            throws IOException {
        writeVarInt(out, count);
        for (int i = 0; i < count; i++) {
            writeVarInt(out, layerState(layers[i]));
            writeVarInt(out, layerDepth(layers[i]));
        }
    }

    /**
     * Reads layer words written by {@link #writeLayers}, checking they are as many as the column
     * words at {@code off} count, and each lies under its surface.
     */
    public static int[] readLayers(DataInputStream in, int[] columns, int off) throws IOException {
        int total = layerTotal(columns, off);
        int count = readVarInt(in);
        if (count != total) {
            throw new IOException("Layer count " + count + " does not match its columns");
        }
        if (count == 0) return NO_LAYERS;
        int[] layers = new int[count];
        for (int i = 0; i < count; i++) {
            int state = readVarInt(in);
            int depth = readVarInt(in);
            if (state < 0 || state > STATE_MASK || depth < 1 || depth > MAX_DEPTH) {
                throw new IOException("Invalid layer: state " + state + ", depth " + depth);
            }
            layers[i] = packLayer(depth, state);
        }
        return layers;
    }

    /**
     * Checks a chunk's column words: no column has more than {@value #MAX_LAYERS} layers or a light
     * above {@value #MAX_LIGHT}, and no other bits are set.
     */
    public static void checkColumns(int[] columns, int off) throws IOException {
        for (int i = 0; i < COLUMNS; i++) {
            int column = columns[off + i];
            if ((column & ~(COUNT_MASK | LIGHT_MASK << LIGHT_SHIFT | UNKNOWN_BELOW)) != 0
                    || layerCount(column) > MAX_LAYERS) {
                throw new IOException("Invalid column word: " + Integer.toHexString(column));
            }
        }
    }

    static int readVarInt(DataInputStream in) throws IOException {
        return readVarIntTail(in, in.readUnsignedByte());
    }

    private static void writeRle(DataOutputStream out, byte[] src, int off, int len)
            throws IOException {
        int i = 0;
        while (i < len) {
            int run = 1;
            byte val = src[off + i];
            while (i + run < len && run < 128 && src[off + i + run] == val) run++;
            if (run >= 3) {
                out.writeByte(-(run - 1));
                out.writeByte(val);
                i += run;
            } else {
                int litStart = i;
                int lit = 0;
                while (i + lit < len && lit < 128) {
                    if (i + lit + 2 < len
                            && src[off + i + lit] == src[off + i + lit + 1]
                            && src[off + i + lit] == src[off + i + lit + 2]) break;
                    lit++;
                }
                if (lit == 0) lit = 1;
                out.writeByte(lit - 1);
                out.write(src, off + litStart, lit);
                i += lit;
            }
        }
    }

    private static void readRle(DataInputStream in, byte[] dst, int off, int len)
            throws IOException {
        int i = 0;
        while (i < len) {
            int header = in.readByte();
            if (header < 0) {
                int run = (-header) + 1;
                if (i + run > len) throw new IOException("RLE repeat overflows chunk");
                byte val = in.readByte();
                Arrays.fill(dst, off + i, off + i + run, val);
                i += run;
            } else {
                int lit = header + 1;
                if (i + lit > len) throw new IOException("RLE literal overflows chunk");
                in.readFully(dst, off + i, lit);
                i += lit;
            }
        }
    }

    static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static int readVarIntTail(DataInputStream in, int firstByte) throws IOException {
        int result = firstByte & 0x7F;
        int shift = 7;
        int b = firstByte;
        while ((b & 0x80) != 0) {
            if (shift >= 32) throw new IOException("VarInt overflow");
            b = in.readUnsignedByte();
            // The fifth byte only has room for the top 4 of 32 bits.
            if (shift == 28 && (b & 0xF0) != 0) throw new IOException("VarInt overflow");
            result |= (b & 0x7F) << shift;
            shift += 7;
        }
        return result;
    }

    /** Deflates bytes using the calling thread's reusable {@link Deflater}. */
    public static byte[] deflate(byte[] raw, int len) {
        Scratch scratch = SCRATCH.get();
        return deflate(scratch.deflater, scratch.deflateBuf, raw, len);
    }

    /** Deflates bytes at {@link Deflater#BEST_SPEED} for throughput-sensitive fast map syncs. */
    public static byte[] deflateFast(byte[] raw, int len) {
        Scratch scratch = SCRATCH.get();
        if (scratch.fastDeflater == null) scratch.fastDeflater = new Deflater(Deflater.BEST_SPEED);
        return deflate(scratch.fastDeflater, scratch.deflateBuf, raw, len);
    }

    private static byte[] deflate(Deflater deflater, byte[] buf, byte[] raw, int len) {
        deflater.reset();
        deflater.setInput(raw, 0, len);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, len / 2));
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            if (n > 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /**
     * Inflates bytes with a strict output size cap using the thread's reusable {@link Inflater}.
     */
    public static byte[] inflate(byte[] compressed, int maxOutputBytes) throws IOException {
        Scratch scratch = SCRATCH.get();
        Inflater inflater = scratch.inflater;
        inflater.reset();
        inflater.setInput(compressed);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxOutputBytes, 2048));
        byte[] buf = scratch.deflateBuf;
        int total = 0;
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n > 0) {
                    total += n;
                    if (total > maxOutputBytes)
                        throw new IOException("Compressed map data exceeds byte limit");
                    out.write(buf, 0, n);
                } else if (inflater.needsDictionary() || inflater.needsInput()) {
                    throw new EOFException("Truncated compressed map data");
                }
            }
        } catch (DataFormatException exception) {
            throw new IOException("Corrupt compressed map data", exception);
        }
        return out.toByteArray();
    }

    /**
     * Copies the columns a chunk shares with the chunk at offset {@code (dcx, dcz)} (each -1, 0 or
     * 1) from it into that chunk's relief windows: the whole chunk for {@code (0, 0)}, else the
     * row, column or corner bordering it. {@code surface} gets the height of what plants, torches,
     * lily pads and other things that stand on something stand on (the layer right under them), of
     * what is seen through glass, which casts no relief of its own (the first layer under it that
     * is not glass too: the ground, or the water under ice), and the surface's height elsewhere;
     * {@code floor} gets the height of the ground under the surface (its deepest layer), or the
     * surface's where there is none (see {@link #groundHeight}). Cells nothing is copied into
     * should hold {@link #NO_HEIGHT}.
     */
    public static void copyIntoWindows(
            short[] heights,
            int hOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            int dcx,
            int dcz,
            short[] surface,
            short[] floor) {
        int minX = dcx < 0 ? 15 : 0;
        int maxX = dcx > 0 ? 0 : 15;
        int minZ = dcz < 0 ? 15 : 0;
        int maxZ = dcz > 0 ? 0 : 15;
        boolean hasLayers = columns != null && layers != null;
        // Where the layers of the first column copied start: after those of every column before.
        int first = (minZ << 4) | minX;
        int at = hasLayers ? layerStart(columns, blockOff, first) : 0;
        for (int i = first; i <= ((maxZ << 4) | maxX); i++) {
            int count = hasLayers ? layerCount(columns[blockOff + i]) : 0;
            int lx = i & 15;
            if (lx >= minX && lx <= maxX) {
                int cell = ((i >>> 4) + 1 + dcz * CHUNK_SIDE) * WINDOW + 1 + dcx * CHUNK_SIDE + lx;
                int relief =
                        reliefHeights(
                                heights[hOff + i],
                                blocks == null ? 0 : blocks[blockOff + i],
                                count,
                                layers,
                                at);
                surface[cell] = reliefSurface(relief);
                floor[cell] = reliefFloor(relief);
            }
            at += count;
        }
    }

    /**
     * The heights one column at {@code h} gives the relief windows ({@link #copyIntoWindows}), its
     * {@code count} layers starting at {@code first} in {@code layers}: what it is shaded as, and
     * the ground under it, read back with {@link #reliefSurface} and {@link #reliefFloor}.
     */
    public static int reliefHeights(
            short h, int block, int count, int @Nullable [] layers, int first) {
        if (h == NO_HEIGHT) return NO_HEIGHT << 16 | (NO_HEIGHT & 0xFFFF);
        if (layers == null) count = 0;
        int state = blockState(block);
        int deepest = first + count - 1;
        int groundY = count == 0 ? NO_HEIGHT : groundHeight(h, layers[deepest]);
        int ground;
        if (shadesAsGround(state)) {
            // A plant, a torch, a lily pad... is shaded at the height of what it stands on,
            // not of the ground far under it (the bottom of the pond under a lily pad).
            ground = count == 0 ? h - 1 : groundHeight(h, layers[first]);
        } else if (isGlassy(state) && count > 0) {
            // Glass (ice, slime...) is see-through: it casts no relief of its own.
            int seen = first;
            while (seen < deepest && isGlassy(layerState(layers[seen]))) seen++;
            ground = groundHeight(h, layers[seen]);
        } else {
            ground = h;
        }
        return ground << 16 | ((groundY == NO_HEIGHT ? ground : groundY) & 0xFFFF);
    }

    /** What a column is shaded as, from {@link #reliefHeights}. */
    public static short reliefSurface(int relief) {
        return (short) (relief >> 16);
    }

    /** The ground under a column, from {@link #reliefHeights}. */
    public static short reliefFloor(int relief) {
        return (short) relief;
    }

    /**
     * The height a layer under a column at {@code h} shades at: its own height, or for one standing
     * on the block under it without filling its own (a sea pickle, a rail), that block's.
     */
    private static int groundHeight(int h, int layer) {
        int y = h - layerDepth(layer);
        return (stateFlags(layerState(layer)) & (SLIGHT | NO_HITBOX)) != 0 ? y - 1 : y;
    }

    /**
     * Shades a chunk's columns by the heights around them (a {@link #WINDOW}-square window filled
     * by {@link #copyIntoWindows}), as brightness out of 255. Ground facing the light from the
     * north-west is brighter and ground facing away darker, and every step shows as an edge, dark
     * at its foot and light along its top, so hills and stairs read even when they are all one
     * block. On stairs rising one block per block, where every step looks alike, alternate steps
     * are a little lighter and darker. Ground above sea level also gets gently brighter the higher
     * it lies, so mountain plateaus and valley floors differ even where both are flat. Unknown
     * neighbors count as level with the column.
     */
    public static void relief(short[] window, int[] out) {
        relief(window, WINDOW + 1, WINDOW, true, out);
    }

    /**
     * Like {@link #relief(short[], int[])}, reading a chunk's 16×16 columns starting at {@code
     * origin} inside a grid of row stride {@code stride}. When {@code mayHaveHoles} is false, every
     * cell in the chunk's 18×18 neighborhood is known to hold a valid height, allowing a branchless
     * 3-load sliding stencil.
     */
    static void relief(short[] grid, int origin, int stride, boolean mayHaveHoles, int[] out) {
        if (!mayHaveHoles) {
            for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                reliefRowNoHoles(grid, origin + lz * stride, stride, out, lz << 4);
            }
            return;
        }
        for (int lz = 0; lz < CHUNK_SIDE; lz++) {
            reliefRowWithHoles(grid, origin + lz * stride, stride, out, lz << 4);
        }
    }

    /**
     * Like {@link #relief(short[], int, int, boolean, int[])} for {@code floor}, copying {@code
     * surfaceShade} on rows whose 3-row neighborhood matches {@code surface} (per {@code
     * floorRowMask}). Must be called before {@link #levelGlass} alters {@code surfaceShade}.
     */
    static void reliefFloor(
            short[] floor,
            int origin,
            int stride,
            int floorRowMask,
            boolean mayHaveHoles,
            int[] surfaceShade,
            int[] out) {
        if (floorRowMask == 0) {
            System.arraycopy(surfaceShade, 0, out, 0, COLUMNS);
            return;
        }
        if (!mayHaveHoles) {
            for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                int outRow = lz << 4;
                if ((floorRowMask & (1 << lz)) == 0) {
                    System.arraycopy(surfaceShade, outRow, out, outRow, CHUNK_SIDE);
                } else {
                    reliefRowNoHoles(floor, origin + lz * stride, stride, out, outRow);
                }
            }
            return;
        }
        for (int lz = 0; lz < CHUNK_SIDE; lz++) {
            int outRow = lz << 4;
            if ((floorRowMask & (1 << lz)) == 0) {
                System.arraycopy(surfaceShade, outRow, out, outRow, CHUNK_SIDE);
            } else {
                reliefRowWithHoles(floor, origin + lz * stride, stride, out, outRow);
            }
        }
    }

    private static void reliefRowNoHoles(short[] grid, int row, int stride, int[] out, int outRow) {
        int prev = row - stride;
        int next = row + stride;
        int hNW = grid[prev - 1];
        int hN = grid[prev];
        int hW = grid[row - 1];
        int h = grid[row];
        int hSW = grid[next - 1];
        int hS = grid[next];
        float[] lut = BASE_SHADE_LUT;
        for (int lx = 0; lx < CHUNK_SIDE; lx++) {
            int hNE = grid[prev + lx + 1];
            int hE = grid[row + lx + 1];
            int hSE = grid[next + lx + 1];
            if (((hN ^ h) | (hS ^ h) | (hW ^ h) | (hE ^ h) | (hNW ^ h) | (hNE ^ h) | (hSW ^ h)
                            | (hSE ^ h))
                    == 0) {
                out[outRow + lx] = flatLevel(h);
            } else {
                int n = Math.max(-MAX_STEP, Math.min(MAX_STEP, hN - h));
                int s = Math.max(-MAX_STEP, Math.min(MAX_STEP, hS - h));
                int w = Math.max(-MAX_STEP, Math.min(MAX_STEP, hW - h));
                int e = Math.max(-MAX_STEP, Math.min(MAX_STEP, hE - h));
                int diagonals =
                        Math.max(-MAX_STEP, Math.min(MAX_STEP, hNW - h))
                                + Math.max(-MAX_STEP, Math.min(MAX_STEP, hNE - h))
                                + Math.max(-MAX_STEP, Math.min(MAX_STEP, hSW - h))
                                + Math.max(-MAX_STEP, Math.min(MAX_STEP, hSE - h));
                int around2 = ((n + s + w + e) << 1) + diagonals;
                int facing2 = s - n + e - w;
                float shade = lut[(around2 - AROUND2_MIN) * FACING2_SPAN + (facing2 - FACING2_MIN)];
                if (w * e == -1 || n * s == -1) {
                    shade += (h & 1) == 0 ? STAIR_BANDING : -STAIR_BANDING;
                }
                int dy = Math.max(0, Math.min(HEIGHT_ABOVE, h - SEA_LEVEL));
                out[outRow + lx] = fastLevel(shade + HEIGHT_PER_BLOCK * dy);
            }
            hNW = hN;
            hN = hNE;
            hW = h;
            h = hE;
            hSW = hS;
            hS = hSE;
        }
    }

    private static void reliefRowWithHoles(
            short[] grid, int row, int stride, int[] out, int outRow) {
        int prev = row - stride;
        int next = row + stride;
        int hNW = grid[prev - 1];
        int hN = grid[prev];
        int hW = grid[row - 1];
        int h = grid[row];
        int hSW = grid[next - 1];
        int hS = grid[next];
        float[] lut = BASE_SHADE_LUT;
        for (int lx = 0; lx < CHUNK_SIDE; lx++) {
            int hNE = grid[prev + lx + 1];
            int hE = grid[row + lx + 1];
            int hSE = grid[next + lx + 1];
            if (h == NO_HEIGHT) {
                out[outRow + lx] = FLAT_SHADE;
            } else if (((hN ^ h) | (hS ^ h) | (hW ^ h) | (hE ^ h) | (hNW ^ h) | (hNE ^ h)
                            | (hSW ^ h) | (hSE ^ h))
                    == 0) {
                out[outRow + lx] = flatLevel(h);
            } else {
                int n = step(hN, h);
                int s = step(hS, h);
                int w = step(hW, h);
                int e = step(hE, h);
                int diagonals = step(hNW, h) + step(hNE, h) + step(hSW, h) + step(hSE, h);
                int around2 = ((n + s + w + e) << 1) + diagonals;
                int facing2 = s - n + e - w;
                float shade = lut[(around2 - AROUND2_MIN) * FACING2_SPAN + (facing2 - FACING2_MIN)];
                if (w * e == -1 || n * s == -1) {
                    shade += (h & 1) == 0 ? STAIR_BANDING : -STAIR_BANDING;
                }
                int dy = Math.max(0, Math.min(HEIGHT_ABOVE, h - SEA_LEVEL));
                out[outRow + lx] = fastLevel(shade + HEIGHT_PER_BLOCK * dy);
            }
            hNW = hN;
            hN = hNE;
            hW = h;
            h = hE;
            hSW = hS;
            hS = hSE;
        }
    }

    private static int fastLevel(float shade) {
        float clamped = Math.max(0.5f, Math.min(1.0f, shade));
        return (int) (clamped * 255.0f + 0.5f);
    }

    private static int flatLevel(int h) {
        if (h <= SEA_LEVEL) return FLAT_HEIGHT_LEVEL[0];
        return h >= SEA_LEVEL + HEIGHT_ABOVE
                ? FLAT_HEIGHT_LEVEL[HEIGHT_ABOVE]
                : FLAT_HEIGHT_LEVEL[h - SEA_LEVEL];
    }

    // Order of a column's neighbors in its steps (see columnShade).
    private static final int N = 0, S = 1, W = 2, E = 3, NW = 4, NE = 5, SW = 6, SE = 7;

    /**
     * The {@link #relief} of window cell {@code c} at height {@code h}, as a brightness multiplier,
     * leaving its height steps to its neighbors ({@link #step}) in {@code steps}.
     */
    private static float columnShade(short[] window, int c, int h, int[] steps) {
        steps[N] = step(window[c - WINDOW], h);
        steps[S] = step(window[c + WINDOW], h);
        steps[W] = step(window[c - 1], h);
        steps[E] = step(window[c + 1], h);
        steps[NW] = step(window[c - WINDOW - 1], h);
        steps[NE] = step(window[c - WINDOW + 1], h);
        steps[SW] = step(window[c + WINDOW - 1], h);
        steps[SE] = step(window[c + WINDOW + 1], h);
        int n = steps[N], s = steps[S], w = steps[W], e = steps[E];
        int diagonals = steps[NW] + steps[NE] + steps[SW] + steps[SE];
        // Positive at the foot of a step (higher ground around), negative along its top.
        float around = n + s + w + e + 0.5f * diagonals;
        // Positive where the ground rises to the south-east, so it faces the light.
        float facing = 0.5f * (s - n + e - w);
        float shade =
                FLAT_SHADE / 255.0f
                        + LIGHT_PER_BLOCK * facing
                        - (around > 0 ? FOOT_PER_BLOCK : BROW_PER_BLOCK) * around;
        // Every step of a staircase looks alike, so they alternate a little to tell them apart.
        if (w * e == -1 || n * s == -1) shade += (h & 1) == 0 ? STAIR_BANDING : -STAIR_BANDING;
        return shade + heightShade(h);
    }

    /** How much brighter ground at height {@code h} is for lying above sea level. */
    private static float heightShade(int h) {
        return HEIGHT_PER_BLOCK * Math.clamp(h - SEA_LEVEL, 0, HEIGHT_ABOVE);
    }

    private static int level(float shade) {
        return Math.round(Math.clamp(shade, 0.5f, 1.0f) * 255);
    }

    /**
     * Like {@link #relief}, but per corner of each column, for drawing blocks big enough to show a
     * gradient: {@code out[column * 4 + k]} for the north-west, north-east, south-west and
     * south-east corners. Corners next to higher ground are darker and corners next to lower ground
     * lighter, so each step of a staircase shades from light to dark toward the next one up; the
     * four corners average to the column's {@link #relief} (unless they reach full brightness).
     */
    public static void reliefCorners(short[] window, int[] out) {
        int[] steps = new int[8];
        for (int lz = 0; lz < CHUNK_SIDE; lz++) {
            for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                int c = (lz + 1) * WINDOW + lx + 1;
                int o = ((lz << 4) | lx) * 4;
                int h = window[c];
                if (h == NO_HEIGHT) {
                    Arrays.fill(out, o, o + 4, FLAT_SHADE);
                    continue;
                }
                float shade = columnShade(window, c, h, steps);
                // How much higher the ground around each corner is.
                int nw = steps[N] + steps[W] + steps[NW];
                int ne = steps[N] + steps[E] + steps[NE];
                int sw = steps[S] + steps[W] + steps[SW];
                int se = steps[S] + steps[E] + steps[SE];
                float mean = (nw + ne + sw + se) * 0.25f;
                out[o] = level(shade - FOOT_PER_BLOCK * (nw - mean));
                out[o + 1] = level(shade - FOOT_PER_BLOCK * (ne - mean));
                out[o + 2] = level(shade - FOOT_PER_BLOCK * (sw - mean));
                out[o + 3] = level(shade - FOOT_PER_BLOCK * (se - mean));
            }
        }
    }

    /**
     * Shades a chunk's glass-like surfaces ({@link #isGlassy}) as level panes, in its {@link
     * #relief} {@code shade} and, unless null, its {@link #reliefCorners} {@code corners}: as
     * brightly as level ground at their height in {@code window}. Glass casts no relief of its own
     * ({@link #copyIntoWindows}), so it would otherwise take that of the ground under it, and a
     * flat glass roof would look as uneven as that ground.
     */
    public static void levelGlass(
            short[] window,
            int @Nullable [] blocks,
            int blockOff,
            int[] shade,
            int @Nullable [] corners) {
        levelGlass(window, WINDOW + 1, WINDOW, blocks, blockOff, shade, corners);
    }

    static void levelGlass(
            short[] grid,
            int origin,
            int stride,
            int @Nullable [] blocks,
            int blockOff,
            int[] shade,
            int @Nullable [] corners) {
        if (blocks == null) return;
        short @Nullable [] flags = null;
        for (int i = 0; i < COLUMNS; i++) {
            int state = blockState(blocks[blockOff + i]);
            if (state <= 0) continue;
            if (flags == null) flags = stateTable().flags;
            if (state >= flags.length || (flags[state] & GLASSY) == 0) continue;
            int h = grid[origin + (i >>> 4) * stride + (i & 15)];
            int level = h == NO_HEIGHT ? FLAT_SHADE : flatLevel(h);
            shade[i] = level;
            if (corners != null) Arrays.fill(corners, i * 4, i * 4 + 4, level);
        }
    }

    /**
     * Whether a block state stands on the ground below it without filling its own block: no hitbox
     * and no fluid (plants, torches, rails...).
     */
    public static boolean standsOnGround(int stateId) {
        return (stateFlags(stateId) & STANDS) != 0;
    }

    // Per block state, built once from the registry (the same on both sides of a connection).
    private static final short CLEAR = 1,
            WATER_PLANT = 4,
            STANDS = 8,
            SLIGHT = 16,
            // No hitbox, waterlogged or not (not a bare fluid).
            NO_HITBOX = 32,
            GLASSY = 64,
            DRAWN = 128,
            ENDS = 256,
            WATERY = 512,
            // Covering less than half its block seen from above.
            NARROW = 1024;

    static final short FLAG_GLASSY = GLASSY;
    static final short FLAG_SHADES_AS_GROUND = STANDS | SLIGHT;
    static final short FLAG_GROUND_BELOW = SLIGHT | NO_HITBOX;

    /** What each block state is like, its run of blocks and its opaque classic map color. */
    private record StateTable(short[] flags, int[] runs, int[] mapColors) {}

    private static volatile @Nullable StateTable states;

    /**
     * Whether a block state draws anything from above: it has a map color, or is {@link #isClear
     * clear}. Air and invisible blocks (barriers, light blocks, structure voids) do not.
     */
    public static boolean isDrawn(int stateId) {
        return (stateFlags(stateId) & DRAWN) != 0;
    }

    /**
     * Whether a block state hides everything under it from above, so a column records nothing
     * deeper: a full opaque block, anything else whose opaque shape covers its whole block seen
     * from above (slabs, stairs, carpets, snow, farmland), and any fluid but water (lava).
     */
    public static boolean endsColumn(int stateId) {
        return (stateFlags(stateId) & ENDS) != 0;
    }

    /**
     * Whether a block state holds water: water, a bubble column, a water plant, or anything
     * waterlogged.
     */
    public static boolean holdsWater(int stateId) {
        return (stateFlags(stateId) & WATERY) != 0;
    }

    /**
     * Whether two block states are of the same run: the same block (water and bubble columns count
     * as one), so one directly on top of the other draws as one, the game culling the faces between
     * them.
     */
    public static boolean sameRun(int stateA, int stateB) {
        StateTable table = stateTable();
        int[] runs = table.runs;
        return stateA > 0
                && stateB > 0
                && stateA < runs.length
                && stateB < runs.length
                && runs[stateA] == runs[stateB];
    }

    /**
     * Whether a block state draws something but has no map color (clear glass, panes, torches, iron
     * bars...): the map still records it as a column's surface, colored by what lies under it.
     */
    public static boolean isClear(int stateId) {
        return (stateFlags(stateId) & CLEAR) != 0;
    }

    /**
     * Whether a block state is a plant living in water (kelp, seagrass...): it has the water's map
     * color but draws a model of its own.
     */
    public static boolean isWaterPlant(int stateId) {
        return (stateFlags(stateId) & WATER_PLANT) != 0;
    }

    /**
     * Whether a block state has no hitbox, waterlogged or not (not a bare fluid): plants, coral
     * fans, torches, rails...
     */
    public static boolean hasNoHitbox(int stateId) {
        return (stateFlags(stateId) & NO_HITBOX) != 0;
    }

    /**
     * Whether a block state covers less than half its block seen from above (torches, flowers,
     * fences, walls, lanterns), so most of what lies under it shows past it. Carpets, pressure
     * plates and rails cover it however low they are.
     */
    public static boolean isNarrow(int stateId) {
        return (stateFlags(stateId) & NARROW) != 0;
    }

    /**
     * Whether a block state is shaded as the ground under it rather than as a raised block: it
     * stands on the ground ({@link #standsOnGround}), or it is slight, covering less than half its
     * block seen from above (fences, panes, iron bars, walls, lanterns) or lower than half a block
     * (carpets, pressure plates).
     */
    public static boolean shadesAsGround(int stateId) {
        return (stateFlags(stateId) & (STANDS | SLIGHT)) != 0;
    }

    /**
     * Whether a block state is glass-like (glass, stained and tinted glass, glass panes, ice,
     * slime, honey, copper grates), so the map's relief shades it as what lies under it and the
     * textured map shows its floor through it. Decided by block class alone, so it is the same on
     * both sides of a connection and needs no loaded world.
     */
    public static boolean isGlassy(int stateId) {
        return (stateFlags(stateId) & GLASSY) != 0;
    }

    static short[] stateFlagsArray() {
        return stateTable().flags;
    }

    private static int stateFlags(int stateId) {
        if (stateId <= 0) return 0;
        short[] flags = stateTable().flags;
        return stateId < flags.length ? flags[stateId] : 0;
    }

    private static StateTable stateTable() {
        StateTable table = states;
        return table != null ? table : prepareTable();
    }

    /**
     * Works out what each block state is like for sampling, a tenth of a second or more with every
     * block's shapes to check, so it is done while the game or server starts rather than in the
     * middle of play when the first chunk is sampled.
     */
    public static void prepare() {
        prepareTable();
    }

    /**
     * Forgets what was worked out per block state number, to be worked out again when next needed.
     * Fabric's registry sync numbers the block states anew when the client joins a server whose
     * blocks are numbered differently, and back when it leaves; until then every table by number
     * would describe other states.
     */
    public static void blockStatesRenumbered() {
        states = null;
        VoxelChunkData.blockStatesRenumbered();
    }

    /** Forgets the tables by block state number whenever Fabric renumbers the block states. */
    public static void forgetStatesOnRenumbering() {
        RegistryIdRemapCallback.event(BuiltInRegistries.BLOCK)
                .register(state -> blockStatesRenumbered());
    }

    private static synchronized StateTable prepareTable() {
        StateTable table = states;
        if (table == null) states = table = buildStateTable();
        return table;
    }

    private static StateTable buildStateTable() {
        short[] flags = new short[Block.BLOCK_STATE_REGISTRY.size()];
        int[] runs = new int[flags.length];
        int[] mapColors = new int[flags.length];
        int waterRun = BuiltInRegistries.BLOCK.getId(Blocks.WATER);
        for (int id = 1; id < flags.length; id++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
            if (state == null) continue;
            Block block = state.getBlock();
            runs[id] = BuiltInRegistries.BLOCK.getId(block);
            if (state.isAir()) continue;
            try {
                int f = 0;
                boolean liquid = block instanceof LiquidBlock;
                // By its type, not its tag: tags are not bound yet while the game starts.
                boolean water = state.getFluidState().getType().isSame(Fluids.WATER);
                boolean draws =
                        state.getRenderShape() != RenderShape.INVISIBLE || state.hasBlockEntity();
                MapColor color = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                mapColors[id] = color == MapColor.NONE ? 0 : 0xFF000000 | color.col;
                if (draws && color == MapColor.NONE) f |= CLEAR;
                if (draws || color != MapColor.NONE) f |= DRAWN;
                if (draws && color == MapColor.WATER && !liquid) f |= WATER_PLANT;
                if (water) f |= WATERY;
                // A bubble column is water to look at, so it runs on with the water around it.
                if (water && !liquid && !draws) runs[id] = waterRun;
                if (!liquid
                        && state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                                .isEmpty()) {
                    f |= NO_HITBOX;
                    if (state.getFluidState().isEmpty()) f |= STANDS;
                }
                if (block instanceof HalfTransparentBlock
                        || block instanceof StainedGlassPaneBlock
                        || block == Blocks.GLASS_PANE) {
                    f |= GLASSY;
                }
                VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                int footprint = footprint(shape);
                if (!shape.isEmpty() && footprint < 32) f |= NARROW;
                if (!shape.isEmpty() && (shape.max(Direction.Axis.Y) < 0.5 || footprint < 32)) {
                    f |= SLIGHT;
                }
                if (state.isSolidRender()
                        || (liquid && !water)
                        || (!liquid && state.canOcclude() && footprint == 64)) {
                    f |= ENDS;
                }
                flags[id] = (short) f;
            } catch (RuntimeException exception) {
                // A block whose code needs a level: sampled as a plain opaque block.
                flags[id] = DRAWN | ENDS;
            }
        }
        return new StateTable(flags, runs, mapColors);
    }

    /** How much of its block a shape covers seen from above: cells of an 8x8 grid, 0 to 64. */
    private static int footprint(VoxelShape shape) {
        if (shape.isEmpty()) return 0;
        // Its footprint, on an 8x8 grid of cell centers.
        boolean[] cells = new boolean[64];
        for (AABB box : shape.toAabbs()) {
            for (int z = 0; z < 8; z++) {
                double cz = (z + 0.5) / 8;
                if (cz <= box.minZ || cz >= box.maxZ) continue;
                for (int x = 0; x < 8; x++) {
                    double cx = (x + 0.5) / 8;
                    if (cx > box.minX && cx < box.maxX) cells[(z << 3) | x] = true;
                }
            }
        }
        int covered = 0;
        for (boolean cell : cells) if (cell) covered++;
        return covered;
    }

    private static int step(int neighbor, int h) {
        return neighbor == NO_HEIGHT ? 0 : Math.max(-MAX_STEP, Math.min(MAX_STEP, neighbor - h));
    }

    /**
     * Rasterizes a 16×16 chunk with the installed {@link #colorizer()} into an ARGB pixel buffer,
     * shaded by the {@link #relief} of its windows (see {@link #copyIntoWindows}). {@code
     * originX/Z} is the chunk's north-west world column (used for biome tint noise). Each drawn
     * pixel keeps its column's block light in its alpha ({@link #lightAlpha}), for the map to light
     * when it draws the image; empty columns stay fully transparent.
     */
    public static void rasterizeChunkArgb(
            byte[] colors,
            int colorOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            short[] surfaceWindow,
            short[] floorWindow,
            int[] dstArgb,
            int dstX,
            int dstY,
            int dstStride,
            int originX,
            int originZ) {
        rasterizeChunkArgb(
                colors,
                colorOff,
                blocks,
                columns,
                blockOff,
                layers,
                surfaceWindow,
                floorWindow,
                dstArgb,
                dstX,
                dstY,
                dstStride,
                originX,
                originZ,
                colorizer);
    }

    /** Like the overload above, coloring with {@code with}. */
    public static void rasterizeChunkArgb(
            byte[] colors,
            int colorOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            short[] surfaceWindow,
            short[] floorWindow,
            int[] dstArgb,
            int dstX,
            int dstY,
            int dstStride,
            int originX,
            int originZ,
            Colorizer with) {
        rasterizeChunk(
                colors,
                colorOff,
                blocks,
                columns,
                blockOff,
                layers,
                surfaceWindow,
                floorWindow,
                WINDOW + 1,
                WINDOW,
                0xFFFF,
                true,
                true,
                dstArgb,
                dstX,
                dstY,
                dstStride,
                originX,
                originZ,
                with,
                false);
    }

    /**
     * Rasterizes a 16×16 chunk directly from strided relief grids into ARGB (or ABGR when {@code
     * abgr} is true), skipping floor relief rows and glass leveling when the tile's relief pass
     * already proved they match.
     */
    static void rasterizeChunk(
            byte[] colors,
            int colorOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            short[] surfaceGrid,
            short[] floorGrid,
            int gridOrigin,
            int gridStride,
            int floorRowMask,
            boolean mayHaveHoles,
            boolean hasGlass,
            int[] dst,
            int dstX,
            int dstY,
            int dstStride,
            int originX,
            int originZ,
            Colorizer with,
            boolean abgr) {
        Scratch scratch = SCRATCH.get();
        int[] shade = scratch.shade;
        int[] floorShade = scratch.floorShade;
        relief(surfaceGrid, gridOrigin, gridStride, mayHaveHoles, shade);
        // Compute floorShade from the unleveled surface relief before levelGlass alters shade.
        reliefFloor(
                floorGrid, gridOrigin, gridStride, floorRowMask, mayHaveHoles, shade, floorShade);
        if (hasGlass) {
            levelGlass(surfaceGrid, gridOrigin, gridStride, blocks, blockOff, shade, null);
        }
        if (with == MAP_COLORS) {
            writeClassicMapChunk(
                    colors,
                    colorOff,
                    blocks,
                    columns,
                    blockOff,
                    layers,
                    shade,
                    floorShade,
                    dst,
                    dstX,
                    dstY,
                    dstStride,
                    abgr);
            return;
        }
        byte[] packed = scratch.packedColors;
        System.arraycopy(colors, colorOff, packed, 0, COLUMNS);
        int[] pixels = scratch.chunkPixels;
        with.colorChunk(
                packed,
                blocks,
                columns,
                layers,
                blockOff,
                shade,
                floorShade,
                originX,
                originZ,
                pixels);
        writeLitChunk(pixels, columns, blockOff, dst, dstX, dstY, dstStride, abgr);
    }

    /**
     * Fused classic-palette colorizer + block-light alpha + direct ARGB/ABGR output, skipping the
     * 256-byte packed copy and intermediate pixel buffer.
     */
    private static void writeClassicMapChunk(
            byte[] colors,
            int colorOff,
            int @Nullable [] blocks,
            int @Nullable [] columns,
            int blockOff,
            int @Nullable [] layers,
            int[] shade,
            int[] floorShade,
            int[] dst,
            int dstX,
            int dstY,
            int dstStride,
            boolean abgr) {
        boolean hasLayers = columns != null && layers != null && layers.length > 0;
        short @Nullable [] flags = null;
        int @Nullable [] mapColors = null;
        int unlit = LIGHT_ALPHA[0] << 24;
        int at = 0;
        for (int lz = 0; lz < CHUNK_SIDE; lz++) {
            int row = lz << 4;
            int out = (dstY + lz) * dstStride + dstX;
            for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                int i = row | lx;
                int colWord = columns == null ? 0 : columns[blockOff + i];
                int count = hasLayers ? layerCount(colWord) : 0;
                int first = at;
                at += count;
                byte p = colors[colorOff + i];
                if (p == 0) {
                    dst[out + lx] = 0;
                    continue;
                }
                int rgb;
                if ((p & 0xFF) >> 2 == WATER_COLOR) {
                    int under = 0;
                    int depth = MAX_WATER_DEPTH;
                    if (count > 0) {
                        for (int k = first; k < first + count; k++) {
                            int state = layerState(layers[k]);
                            if (state <= 0) continue;
                            if (mapColors == null) {
                                StateTable table = stateTable();
                                flags = table.flags;
                                mapColors = table.mapColors;
                            }
                            int ground = state < mapColors.length ? mapColors[state] : 0;
                            if (ground == 0) continue;
                            under = multiply255(ground, floorShade[i]);
                            depth = layerDepth(layers[k]);
                            break;
                        }
                    }
                    rgb = overClassicWater(under, depth);
                } else {
                    int sh = shade[i];
                    if (count > 0 && blocks != null) {
                        int surfaceState = blockState(blocks[blockOff + i]);
                        if (surfaceState > 0) {
                            if (flags == null) {
                                StateTable table = stateTable();
                                flags = table.flags;
                                mapColors = table.mapColors;
                            }
                            if (surfaceState < flags.length && (flags[surfaceState] & CLEAR) != 0) {
                                sh = floorShade[i];
                            }
                        }
                    }
                    rgb = SHADED_MAP_LUT[((p & 0xFC) << 5) | (sh - 128)];
                }
                int alpha =
                        columns == null
                                ? unlit
                                : LIGHT_ALPHA[(colWord >>> LIGHT_SHIFT) & LIGHT_MASK] << 24;
                dst[out + lx] =
                        abgr
                                ? alpha
                                        | ((rgb & 0xFF) << 16)
                                        | (rgb & 0xFF00)
                                        | ((rgb >>> 16) & 0xFF)
                                : alpha | (rgb & 0xFFFFFF);
            }
        }
    }

    private static void writeLitChunk(
            int[] pixels,
            int @Nullable [] columns,
            int blockOff,
            int[] dst,
            int dstX,
            int dstY,
            int dstStride,
            boolean abgr) {
        if (!abgr) {
            if (columns == null) {
                int unlit = LIGHT_ALPHA[0] << 24;
                for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                    int src = lz << 4;
                    int out = (dstY + lz) * dstStride + dstX;
                    for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                        int p = pixels[src + lx];
                        dst[out + lx] = (p & 0xFF000000) == 0 ? p : unlit | (p & 0xFFFFFF);
                    }
                }
            } else {
                for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                    int src = lz << 4;
                    int out = (dstY + lz) * dstStride + dstX;
                    int colBase = blockOff + src;
                    for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                        int p = pixels[src + lx];
                        if ((p & 0xFF000000) == 0) {
                            dst[out + lx] = p;
                        } else {
                            int light = (columns[colBase + lx] >>> LIGHT_SHIFT) & LIGHT_MASK;
                            dst[out + lx] = (LIGHT_ALPHA[light] << 24) | (p & 0xFFFFFF);
                        }
                    }
                }
            }
            return;
        }
        if (columns == null) {
            int unlit = LIGHT_ALPHA[0] << 24;
            for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                int src = lz << 4;
                int out = (dstY + lz) * dstStride + dstX;
                for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                    int p = pixels[src + lx];
                    int swapped = ((p & 0xFF) << 16) | (p & 0xFF00) | ((p >>> 16) & 0xFF);
                    dst[out + lx] = (p & 0xFF000000) == 0 ? swapped : unlit | swapped;
                }
            }
        } else {
            for (int lz = 0; lz < CHUNK_SIDE; lz++) {
                int src = lz << 4;
                int out = (dstY + lz) * dstStride + dstX;
                int colBase = blockOff + src;
                for (int lx = 0; lx < CHUNK_SIDE; lx++) {
                    int p = pixels[src + lx];
                    if ((p & 0xFF000000) == 0) {
                        dst[out + lx] = ((p & 0xFF) << 16) | (p & 0xFF00) | ((p >>> 16) & 0xFF);
                    } else {
                        int light = (columns[colBase + lx] >>> LIGHT_SHIFT) & LIGHT_MASK;
                        dst[out + lx] =
                                (LIGHT_ALPHA[light] << 24)
                                        | ((p & 0xFF) << 16)
                                        | (p & 0xFF00)
                                        | ((p >>> 16) & 0xFF);
                    }
                }
            }
        }
    }

    /**
     * Downsamples a {@code srcSize × srcSize} ARGB image by 2×2 into a quadrant of {@code dstArgb},
     * averaging only non-transparent pixels so explored coastlines stay crisp against empty space.
     * Their alpha (the light they keep, see {@link #rasterizeChunkArgb}) is averaged too.
     */
    public static void downsample2x2(
            int[] srcArgb, int srcSize, int[] dstArgb, int dstX, int dstY, int dstStride) {
        int half = srcSize >>> 1;
        for (int y = 0; y < half; y++) {
            int sy0 = (y << 1) * srcSize;
            int sy1 = sy0 + srcSize;
            int dy = (dstY + y) * dstStride + dstX;
            for (int x = 0; x < half; x++) {
                int sx = x << 1;
                int p0 = srcArgb[sy0 + sx];
                int p1 = srcArgb[sy0 + sx + 1];
                int p2 = srcArgb[sy1 + sx];
                int p3 = srcArgb[sy1 + sx + 1];
                int a = 0, r = 0, g = 0, b = 0, count = 0;
                if ((p0 & 0xFF000000) != 0) {
                    a += p0 >>> 24;
                    r += (p0 >>> 16) & 0xFF;
                    g += (p0 >>> 8) & 0xFF;
                    b += p0 & 0xFF;
                    count++;
                }
                if ((p1 & 0xFF000000) != 0) {
                    a += p1 >>> 24;
                    r += (p1 >>> 16) & 0xFF;
                    g += (p1 >>> 8) & 0xFF;
                    b += p1 & 0xFF;
                    count++;
                }
                if ((p2 & 0xFF000000) != 0) {
                    a += p2 >>> 24;
                    r += (p2 >>> 16) & 0xFF;
                    g += (p2 >>> 8) & 0xFF;
                    b += p2 & 0xFF;
                    count++;
                }
                if ((p3 & 0xFF000000) != 0) {
                    a += p3 >>> 24;
                    r += (p3 >>> 16) & 0xFF;
                    g += (p3 >>> 8) & 0xFF;
                    b += p3 & 0xFF;
                    count++;
                }
                dstArgb[dy + x] =
                        count == 0
                                ? 0
                                : (a / count) << 24
                                        | ((r / count) << 16)
                                        | ((g / count) << 8)
                                        | (b / count);
            }
        }
    }
}
