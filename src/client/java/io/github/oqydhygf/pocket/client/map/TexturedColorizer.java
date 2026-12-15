package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.map.SurfaceData;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

/**
 * Colors 2D map chunks with block textures: each column takes its top face's average texture color
 * from the active resource packs, multiplied by its biome tint and the map's {@link
 * SurfaceData#relief} shading (never above 1, so the same multiplier works as a vertex color over
 * the texture itself). Where a chunk holds several biomes, tints are averaged over the columns
 * within two blocks in that chunk; each chunk is colored on its own, so tints still change in a
 * step at chunk borders between biomes (unlike the game's biome blend).
 *
 * <p>A column is drawn from the bottom up, from the layers recorded under its surface ({@link
 * SurfaceData#packLayer}) to the surface itself, each over the ones under it: built blocks fill
 * their column with their own color, however little of it they cover (fences, walls, iron bars),
 * glass-like ones (glass, panes, ice) let what lies under them show through as much as their
 * texture is see-through, and decorations (flowers, petals, torches, rails...) mix their color over
 * what they stand on, grass and ferns showing as the ground they grow on. Water between them covers
 * what lies under it more the deeper it is, and darkens as it deepens. Nothing is guessed: what was
 * not recorded is not drawn, and a column that ends in nothing (the void) is drawn over darkness.
 * Columns without a known block keep the classic map color. Thread-safe: tile and LOD threads call
 * it concurrently.
 */
public final class TexturedColorizer implements SurfaceData.Colorizer {
    /** Bumped whenever columns are drawn differently from the same blocks. */
    private static final int DRAWING_VERSION = 9;

    /** How much of the relief of the ground under glass shows through it (0 to 1). */
    private static final float RELIEF_THROUGH_GLASS = 0.5f;

    private static final int WATER = Block.getId(Blocks.WATER.defaultBlockState());

    private static final int[] WATER_SHADE_LEVEL = new int[SurfaceData.MAX_WATER_DEPTH + 1];
    private static final float[] WATER_COVER_LUT = new float[SurfaceData.MAX_WATER_DEPTH + 1];
    // Matches resolve()'s 1.0f - (1.0f - total) / 1.0f when above == 0.0f bit-for-bit.
    private static final float[] WATER_COVER_TOP = new float[SurfaceData.MAX_WATER_DEPTH + 1];

    static {
        for (int d = 0; d <= SurfaceData.MAX_WATER_DEPTH; d++) {
            WATER_SHADE_LEVEL[d] = Math.clamp(Math.round(SurfaceData.waterShade(d) * 255), 0, 255);
            float cov = d == 0 ? 0.0f : SurfaceData.waterCover(d);
            WATER_COVER_LUT[d] = cov;
            WATER_COVER_TOP[d] = d == 0 ? 0.0f : 1.0f - (1.0f - cov);
        }
    }

    // Per-state flags precomputed once per TexturedColorizer from BlockAppearance + SurfaceData.
    private static final byte F_OPAQUE_TOP = 1;
    private static final byte F_ENDS = 1 << 1;
    private static final byte F_HOLDS_WATER = 1 << 2;
    private static final byte F_WATER_PLANT = 1 << 3;
    private static final byte F_IS_WATER = 1 << 4;
    private static final byte F_IS_GLASS = 1 << 5;

    /** What a column that ends in nothing (the void) shows under its layers. */
    public static final int VOID = 0xFF101215;

    private static final int BLEND_RADIUS = 2;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** A block filling its column with its own color, or seen through its gaps up close. */
    public static final byte BLOCK = 0;

    /** A glass-like block, letting what lies under it show through its texture. */
    public static final byte GLASS = 1;

    /** A decoration mixed over what it stands on (a flower, a torch, a rail...). */
    public static final byte DECORATION = 2;

    /** A plant or decoration under water (kelp, seagrass, a coral fan...). */
    public static final byte SUBMERGED = 3;

    /**
     * What each column of a chunk draws, resolved by {@link #resolve}: its steps, bottom first,
     * each drawn over the ones before it, with the water lying over it.
     */
    public static final class Columns {
        /** Most steps one column draws: its surface and every layer under it. */
        public static final int MAX_STEPS = SurfaceData.MAX_LAYERS + 1;

        /** How many steps each column draws, from {@code column * MAX_STEPS}; 0 for none. */
        public final int[] count = new int[SurfaceData.COLUMNS];

        /**
         * Whether a column's bottom step lies on nothing (the void, or deeper than was recorded),
         * so its {@link #under} color is drawn under it.
         */
        public final boolean[] open = new boolean[SurfaceData.COLUMNS];

        /**
         * What an {@link #open} column's bottom step lies on: {@link #VOID}, or, in a column read
         * from an older version that did not record what lies that deep, its water or its classic
         * color.
         */
        public final int[] under = new int[SurfaceData.COLUMNS];

        /** Each step's block state. */
        public final int[] state = new int[SurfaceData.COLUMNS * MAX_STEPS];

        /**
         * Each step's kind: {@link #BLOCK}, {@link #GLASS}, {@link #DECORATION} or {@link
         * #SUBMERGED}.
         */
        public final byte[] kind = new byte[SurfaceData.COLUMNS * MAX_STEPS];

        /** Biome tint of each step's tinted faces (opaque ARGB, white when untinted). */
        public final int[] tint = new int[SurfaceData.COLUMNS * MAX_STEPS];

        /** How much of each step's own color shows over what lies under it, zoomed out (0 to 1). */
        public final float[] weight = new float[SurfaceData.COLUMNS * MAX_STEPS];

        /**
         * How much of the water's color covers each step and what lies under it (0 to 1): the water
         * lying between it and the step above it (or the surface).
         */
        public final float[] water = new float[SurfaceData.COLUMNS * MAX_STEPS];

        /**
         * Whether a step is the column's surface, shaded by its relief rather than the ground's.
         */
        public final boolean[] surface = new boolean[SurfaceData.COLUMNS * MAX_STEPS];

        /** The color of a column's water, darker the deeper it is (opaque ARGB). */
        public final int[] waterColor = new int[SurfaceData.COLUMNS];

        /** Relief shading of the surface as an opaque gray multiplier. */
        public final int[] shade = new int[SurfaceData.COLUMNS];

        /**
         * Relief shading of what lies under the surface as an opaque gray multiplier, softened
         * under glass ({@link #throughGlass}).
         */
        public final int[] floorShade = new int[SurfaceData.COLUMNS];

        /** Whether a column's surface is glass-like, softening the relief of what lies under it. */
        public final boolean[] underGlass = new boolean[SurfaceData.COLUMNS];

        /**
         * Whether a column is water as deep as was recorded, with nothing under it to draw: drawn
         * as its {@link #waterColor} alone.
         */
        public final boolean[] deepWater = new boolean[SurfaceData.COLUMNS];
    }

    private static final class Scratch {
        private static final int SMALL_CACHE = 16;

        final int[] biomes = new int[SurfaceData.COLUMNS];
        // Dense per-chunk biome indexing and separable 5×5 uniformity map for mixed-biome chunks.
        final int[] uniqueBiomes = new int[SurfaceData.COLUMNS];
        final int[] biomeIdx = new int[SurfaceData.COLUMNS];
        final int[] rowBiome = new int[SurfaceData.COLUMNS];
        final int[] boxBiome = new int[SurfaceData.COLUMNS];
        int uniqueBiomeCount;

        // Per-chunk flat tint caches (avoids clearing/probing Long2IntOpenHashMap on typical
        // chunks).
        final int[] uniformKeys = new int[SMALL_CACHE];
        final int[] uniformVals = new int[SMALL_CACHE];
        int uniformCount;
        final int[] mixedKeys = new int[SMALL_CACHE];
        final int[][] mixedTints = new int[SMALL_CACHE][];
        final boolean[] mixedAllEqual = new boolean[SMALL_CACHE];
        int mixedCount;
        boolean usedFallbackMap;

        // One column's states and depths, top first: its surface, then its layers.
        final int[] states = new int[Columns.MAX_STEPS];
        final int[] depths = new int[Columns.MAX_STEPS];
        // Water over each of them, in blocks.
        final int[] waterOver = new int[Columns.MAX_STEPS];
        // Per-step working arrays for colorChunk without populating Columns.
        final int[] stepWater = new int[Columns.MAX_STEPS];
        final int[] stepState = new int[Columns.MAX_STEPS];
        final int[] stepColor = new int[Columns.MAX_STEPS];
        final float[] stepWeight = new float[Columns.MAX_STEPS];
        final boolean[] stepSurface = new boolean[Columns.MAX_STEPS];
        final Long2IntOpenHashMap tints = new Long2IntOpenHashMap();

        void resetChunk() {
            uniformCount = 0;
            mixedCount = 0;
            uniqueBiomeCount = 0;
            if (usedFallbackMap) {
                tints.clear();
                usedFallbackMap = false;
            }
        }

        void prepareMixedBiomes() {
            int unique = 0;
            int lastBiome = Integer.MIN_VALUE;
            int lastIdx = -1;
            for (int i = 0; i < SurfaceData.COLUMNS; i++) {
                int b = biomes[i];
                if (b < 0) {
                    biomeIdx[i] = -1;
                    continue;
                }
                if (b == lastBiome) {
                    biomeIdx[i] = lastIdx;
                    continue;
                }
                int idx = -1;
                for (int u = 0; u < unique; u++) {
                    if (uniqueBiomes[u] == b) {
                        idx = u;
                        break;
                    }
                }
                if (idx < 0) {
                    idx = unique++;
                    uniqueBiomes[idx] = b;
                }
                biomeIdx[i] = idx;
                lastBiome = b;
                lastIdx = idx;
            }
            uniqueBiomeCount = unique;

            // Separable 5×5 box uniformity: >=0 is the unique biome index in the window,
            // -2 means every cell in the window has no biome, -1 means multiple biomes meet.
            for (int z = 0; z < 16; z++) {
                int row = z << 4;
                for (int x = 0; x < 16; x++) {
                    int x0 = Math.max(0, x - BLEND_RADIUS);
                    int x1 = Math.min(15, x + BLEND_RADIUS);
                    int seen = -2;
                    for (int xx = x0; xx <= x1; xx++) {
                        int bi = biomeIdx[row | xx];
                        if (bi < 0) continue;
                        if (seen == -2) seen = bi;
                        else if (seen != bi) {
                            seen = -1;
                            break;
                        }
                    }
                    rowBiome[row | x] = seen;
                }
            }
            for (int z = 0; z < 16; z++) {
                int z0 = Math.max(0, z - BLEND_RADIUS);
                int z1 = Math.min(15, z + BLEND_RADIUS);
                int row = z << 4;
                for (int x = 0; x < 16; x++) {
                    int seen = -2;
                    for (int zz = z0; zz <= z1; zz++) {
                        int rb = rowBiome[(zz << 4) | x];
                        if (rb == -2) continue;
                        if (rb == -1) {
                            seen = -1;
                            break;
                        }
                        if (seen == -2) seen = rb;
                        else if (seen != rb) {
                            seen = -1;
                            break;
                        }
                    }
                    boxBiome[row | x] = seen;
                }
            }
        }
    }

    private final BlockAppearance look;
    private final int stateCount;
    private final byte[] stateFlags;
    private final byte[] tintIdx;
    private final int[] dryColor;
    private final int[] wetColor;
    private final float[] dryWeight;
    private final float[] wetWeight;
    private final int waterTopColor;
    private final int waterTintIndex;

    public TexturedColorizer(BlockAppearance look) {
        this.look = look;
        int n = look.stateCount();
        this.stateCount = n;
        this.stateFlags = new byte[n];
        this.tintIdx = new byte[n];
        this.dryColor = new int[n];
        this.wetColor = new int[n];
        this.dryWeight = new float[n];
        this.wetWeight = new float[n];
        this.waterTopColor = look.topColor(WATER);
        this.waterTintIndex = look.topTintIndex(WATER);
        if (n > 0) this.tintIdx[0] = -1;
        for (int id = 1; id < n; id++) {
            boolean ends = SurfaceData.endsColumn(id);
            boolean holdsWater = SurfaceData.holdsWater(id);
            boolean waterPlant = SurfaceData.isWaterPlant(id);
            boolean noHitbox = SurfaceData.hasNoHitbox(id);
            boolean isWater = look.isFluid(id) && holdsWater;
            boolean isGlass = look.isGlass(id);
            boolean onGround = look.onGround(id);
            int top = look.topColor(id);
            this.tintIdx[id] = (byte) look.topTintIndex(id);
            int f = 0;
            if (ends) f |= F_ENDS;
            if (holdsWater) f |= F_HOLDS_WATER;
            if (waterPlant) f |= F_WATER_PLANT;
            if (isWater) f |= F_IS_WATER;
            if (isGlass) f |= F_IS_GLASS;
            if (!isWater
                    && !isGlass
                    && !onGround
                    && !waterPlant
                    && !(holdsWater && noHitbox)
                    && top != 0) {
                f |= F_OPAQUE_TOP;
            }
            this.stateFlags[id] = (byte) f;

            byte dryKind = isGlass ? GLASS : (onGround || waterPlant) ? DECORATION : BLOCK;
            byte wetKind =
                    isGlass ? GLASS : (onGround || waterPlant || noHitbox) ? SUBMERGED : BLOCK;
            this.dryWeight[id] = weight(id, dryKind);
            this.wetWeight[id] = weight(id, wetKind);
            this.dryColor[id] =
                    dryKind == GLASS
                            ? look.glassColor(id)
                            : dryKind == DECORATION ? look.accentColor(id) : top;
            this.wetColor[id] =
                    wetKind == GLASS
                            ? look.glassColor(id)
                            : wetKind == SUBMERGED ? look.accentColor(id) : top;
        }
    }

    public BlockAppearance appearance() {
        return look;
    }

    @Override
    public int signature() {
        // Mixed with a drawing version, so saved zoomed-out images redraw when the drawing changes.
        return look.signature() * 31 + DRAWING_VERSION;
    }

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
        if (blocks == null) {
            SurfaceData.MAP_COLORS.colorChunk(
                    packed,
                    null,
                    columns,
                    layers,
                    blockOff,
                    shade,
                    floorShade,
                    originX,
                    originZ,
                    out);
            return;
        }
        Scratch s = SCRATCH.get();
        s.resetChunk();
        int[] biomes = s.biomes;
        int firstBiome = Integer.MIN_VALUE;
        boolean mixedBiomes = false;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int word = packed[i] == 0 ? 0 : blocks[blockOff + i];
            int b = word == 0 ? -1 : SurfaceData.blockBiome(word);
            biomes[i] = b;
            if (b >= 0) {
                if (firstBiome == Integer.MIN_VALUE) firstBiome = b;
                else if (b != firstBiome) mixedBiomes = true;
            }
        }
        if (mixedBiomes) s.prepareMixedBiomes();
        int cx = originX + 8;
        int cz = originZ + 8;
        byte[] sf = this.stateFlags;
        byte[] tiArr = this.tintIdx;
        int[] dryCol = this.dryColor;
        int[] wetCol = this.wetColor;
        float[] dryW = this.dryWeight;
        float[] wetW = this.wetWeight;
        int sc = this.stateCount;
        int at = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int layerCount =
                    columns == null || layers == null
                            ? 0
                            : SurfaceData.layerCount(columns[blockOff + i]);
            int first = at;
            at += layerCount;
            byte p = packed[i];
            if (p == 0) {
                out[i] = 0;
                continue;
            }
            int surface = SurfaceData.blockState(blocks[blockOff + i]);
            int surfSh = Math.max(0, Math.min(255, shade[i]));
            if (surface == 0) {
                out[i] = multiplyGray(SurfaceData.baseArgb(p), surfSh);
                continue;
            }
            int surfFlags = surface < sc ? sf[surface] : 0;
            // Fast path 1: opaque non-glass, non-water, non-decoration surface (including tree
            // canopies/leaves and built blocks with layers below them) covers its column at
            // weight 1.0 with zero water above it, so deeper layers never affect the 2D color.
            if ((surfFlags & F_OPAQUE_TOP) != 0) {
                int base = dryCol[surface];
                int tintIndex = tiArr[surface];
                if (tintIndex < 0) {
                    out[i] = multiplyGray(base, surfSh);
                } else {
                    int tint = tintAt(s, surface, tintIndex, i, firstBiome, cx, cz, mixedBiomes);
                    out[i] = multiplyTintedGray(base, tint, surfSh);
                }
                continue;
            }
            // Fast path 2: water over nothing (deep water) or over a single opaque ending seabed.
            if ((surfFlags & F_IS_WATER) != 0 && (surfFlags & F_ENDS) == 0) {
                if (layerCount == 0) {
                    int waterTint =
                            waterTintIndex < 0
                                    ? 0xFFFFFFFF
                                    : tintAt(
                                            s,
                                            WATER,
                                            waterTintIndex,
                                            i,
                                            firstBiome,
                                            cx,
                                            cz,
                                            mixedBiomes);
                    int ws = WATER_SHADE_LEVEL[SurfaceData.MAX_WATER_DEPTH];
                    out[i] =
                            waterTint == 0xFFFFFFFF
                                    ? multiplyGray(waterTopColor, ws)
                                    : multiplyTintedGray(waterTopColor, waterTint, ws);
                    continue;
                }
                if (layerCount == 1) {
                    int layerWord = layers[first];
                    int floorState = SurfaceData.layerState(layerWord);
                    int floorFlags = floorState > 0 && floorState < sc ? sf[floorState] : 0;
                    if ((floorFlags & (F_OPAQUE_TOP | F_ENDS)) == (F_OPAQUE_TOP | F_ENDS)) {
                        int depth =
                                Math.min(
                                        SurfaceData.layerDepth(layerWord),
                                        SurfaceData.MAX_WATER_DEPTH);
                        int waterTint =
                                waterTintIndex < 0
                                        ? 0xFFFFFFFF
                                        : tintAt(
                                                s,
                                                WATER,
                                                waterTintIndex,
                                                i,
                                                firstBiome,
                                                cx,
                                                cz,
                                                mixedBiomes);
                        int ws = WATER_SHADE_LEVEL[depth];
                        int waterColor =
                                waterTint == 0xFFFFFFFF
                                        ? multiplyGray(waterTopColor, ws)
                                        : multiplyTintedGray(waterTopColor, waterTint, ws);
                        int flrSh = Math.max(0, Math.min(255, floorShade[i]));
                        // Under water: a seabed without a hitbox shows its accent color.
                        int floorBase = wetCol[floorState];
                        int floorTi = tiArr[floorState];
                        int floorOwn;
                        if (floorTi < 0) {
                            floorOwn = multiplyGray(floorBase, flrSh);
                        } else {
                            int ft =
                                    tintAt(
                                            s,
                                            floorState,
                                            floorTi,
                                            i,
                                            firstBiome,
                                            cx,
                                            cz,
                                            mixedBiomes);
                            floorOwn = multiplyTintedGray(floorBase, ft, flrSh);
                        }
                        out[i] = mix(floorOwn, waterColor, WATER_COVER_TOP[depth]);
                        continue;
                    }
                }
            }
            int n = 0;
            s.states[n] = surface;
            s.depths[n++] = 0;
            for (int k = first; k < first + layerCount; k++) {
                s.states[n] = SurfaceData.layerState(layers[k]);
                s.depths[n++] = SurfaceData.layerDepth(layers[k]);
            }
            int deepestState = s.states[n - 1];
            boolean open =
                    deepestState <= 0 || deepestState >= sc || (sf[deepestState] & F_ENDS) == 0;
            int water = 0;
            for (int k = 0; k < n; k++) {
                int st = s.states[k];
                int f = st > 0 && st < sc ? sf[st] : 0;
                s.waterOver[k] = water == 0 && (f & F_WATER_PLANT) != 0 ? 1 : water;
                if ((f & F_HOLDS_WATER) != 0 && (k + 1 < n || open)) {
                    int below =
                            k + 1 < n ? s.depths[k + 1] : s.depths[k] + SurfaceData.MAX_WATER_DEPTH;
                    water += below - s.depths[k];
                }
            }
            // Scan top-down and stop at the first weight-1.0 step, since anything deeper is
            // completely overwritten when mixing bottom-up.
            int count = 0;
            boolean needWaterColor = false;
            for (int k = 0; k < n; k++) {
                int st = s.states[k];
                int f = st > 0 && st < sc ? sf[st] : 0;
                if ((f & F_IS_WATER) != 0) continue;
                boolean wet = s.waterOver[k] > 0 || (f & F_HOLDS_WATER) != 0;
                float weight = st > 0 && st < sc ? (wet ? wetW[st] : dryW[st]) : 0.0f;
                if (weight <= 0.0f) continue;
                float effWeight = k == n - 1 && !open ? 1.0f : weight;
                s.stepState[count] = st;
                s.stepColor[count] = wet ? wetCol[st] : dryCol[st];
                s.stepWeight[count] = effWeight;
                s.stepWater[count] = s.waterOver[k];
                s.stepSurface[count] = k == 0;
                if (s.waterOver[k] > 0) needWaterColor = true;
                count++;
                if (effWeight >= 1.0f) break;
            }
            int waterColor = 0;
            if (water > 0 && (count == 0 || needWaterColor || s.stepWeight[count - 1] < 1.0f)) {
                int waterTint =
                        waterTintIndex < 0
                                ? 0xFFFFFFFF
                                : tintAt(
                                        s,
                                        WATER,
                                        waterTintIndex,
                                        i,
                                        firstBiome,
                                        cx,
                                        cz,
                                        mixedBiomes);
                int ws = WATER_SHADE_LEVEL[Math.min(water, SurfaceData.MAX_WATER_DEPTH)];
                waterColor =
                        waterTint == 0xFFFFFFFF
                                ? multiplyGray(waterTopColor, ws)
                                : multiplyTintedGray(waterTopColor, waterTint, ws);
            }
            if (count == 0) {
                out[i] = water > 0 ? waterColor : multiplyGray(SurfaceData.baseArgb(p), surfSh);
                continue;
            }
            int flrSh =
                    (surfFlags & F_IS_GLASS) != 0
                            ? Math.max(0, Math.min(255, throughGlass(floorShade[i], shade[i])))
                            : Math.max(0, Math.min(255, floorShade[i]));
            int deepestIdx = count - 1;
            int color = 0;
            if (s.stepWeight[deepestIdx] < 1.0f) {
                if (columns != null && SurfaceData.isUnknownBelow(columns[blockOff + i])) {
                    color = water > 0 ? waterColor : multiplyGray(SurfaceData.baseArgb(p), flrSh);
                } else {
                    color = VOID;
                }
            }
            // Mix bottom-up (from deepestIdx down to 0, since steps were collected top-down).
            for (int j = deepestIdx; j >= 0; j--) {
                int st = s.stepState[j];
                int base = s.stepColor[j];
                int tintIndex = tiArr[st];
                int stepSh = s.stepSurface[j] ? surfSh : flrSh;
                int own;
                if (tintIndex < 0) {
                    own = multiplyGray(base, stepSh);
                } else {
                    int tint = tintAt(s, st, tintIndex, i, firstBiome, cx, cz, mixedBiomes);
                    own = multiplyTintedGray(base, tint, stepSh);
                }
                color = mix(color, own, s.stepWeight[j]);
                int wDepth = s.stepWater[j];
                if (wDepth > 0) {
                    float total = WATER_COVER_LUT[Math.min(wDepth, SurfaceData.MAX_WATER_DEPTH)];
                    int aboveDepth = j > 0 ? s.stepWater[j - 1] : 0;
                    float above =
                            aboveDepth > 0
                                    ? WATER_COVER_LUT[
                                            Math.min(aboveDepth, SurfaceData.MAX_WATER_DEPTH)]
                                    : 0.0f;
                    if (total > above) {
                        float w = 1.0f - (1.0f - total) / (1.0f - above);
                        color = mix(color, waterColor, w);
                    }
                }
            }
            out[i] = color;
        }
    }

    /**
     * Works out, per column, the steps to draw from its surface and the layers under it ({@link
     * Columns}), their biome tints, the water over them and the shading ({@code shade} and {@code
     * floorShade} from {@link SurfaceData#relief}).
     */
    public void resolve(
            byte[] packed,
            int[] blocks,
            int @Nullable [] columns,
            int @Nullable [] layers,
            int blockOff,
            int[] shade,
            int[] floorShade,
            int originX,
            int originZ,
            Columns out) {
        Scratch s = SCRATCH.get();
        s.resetChunk();
        int[] biomes = s.biomes;
        int firstBiome = Integer.MIN_VALUE;
        boolean mixedBiomes = false;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int word = packed[i] == 0 ? 0 : blocks[blockOff + i];
            biomes[i] = word == 0 ? -1 : SurfaceData.blockBiome(word);
            if (biomes[i] >= 0) {
                if (firstBiome == Integer.MIN_VALUE) firstBiome = biomes[i];
                else if (biomes[i] != firstBiome) mixedBiomes = true;
            }
        }
        if (mixedBiomes) s.prepareMixedBiomes();
        int cx = originX + 8;
        int cz = originZ + 8;
        int at = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int layerCount =
                    columns == null || layers == null
                            ? 0
                            : SurfaceData.layerCount(columns[blockOff + i]);
            int first = at;
            at += layerCount;
            out.count[i] = 0;
            out.open[i] = false;
            out.under[i] = VOID;
            out.shade[i] = gray(shade[i]);
            out.floorShade[i] = gray(floorShade[i]);
            out.underGlass[i] = false;
            out.deepWater[i] = false;
            out.waterColor[i] = 0;
            int surface = SurfaceData.blockState(blocks[blockOff + i]);
            if (packed[i] == 0 || surface == 0) continue;
            // The column top first: its surface, then each layer under it.
            int n = 0;
            s.states[n] = surface;
            s.depths[n++] = 0;
            for (int k = first; k < first + layerCount; k++) {
                s.states[n] = SurfaceData.layerState(layers[k]);
                s.depths[n++] = SurfaceData.layerDepth(layers[k]);
            }
            boolean open = !SurfaceData.endsColumn(s.states[n - 1]);
            // The water over each of them: the runs of water, and of what holds water, above it.
            // Water deeper than was recorded is as deep as it looks.
            int water = 0;
            for (int k = 0; k < n; k++) {
                // A water plant lies under the water of its own block, even at the surface.
                s.waterOver[k] = water == 0 && SurfaceData.isWaterPlant(s.states[k]) ? 1 : water;
                if (SurfaceData.holdsWater(s.states[k]) && (k + 1 < n || open)) {
                    int below =
                            k + 1 < n ? s.depths[k + 1] : s.depths[k] + SurfaceData.MAX_WATER_DEPTH;
                    water += below - s.depths[k];
                }
            }
            if (water > 0) {
                int waterTintIndex = look.topTintIndex(WATER);
                int waterTint =
                        waterTintIndex < 0
                                ? 0xFFFFFFFF
                                : tintAt(
                                        s,
                                        WATER,
                                        waterTintIndex,
                                        i,
                                        firstBiome,
                                        cx,
                                        cz,
                                        mixedBiomes);
                out.waterColor[i] =
                        multiply(
                                look.topColor(WATER),
                                multiply(
                                        waterTint,
                                        gray(Math.round(SurfaceData.waterShade(water) * 255))));
            }
            boolean underGlass = look.isGlass(surface);
            out.underGlass[i] = underGlass;
            if (underGlass) out.floorShade[i] = gray(throughGlass(floorShade[i], shade[i]));
            // Bottom first: the steps that draw something, the deepest first. Water itself is not
            // one: it lies over the steps under it.
            int base = i * Columns.MAX_STEPS;
            int count = 0;
            for (int k = n - 1; k >= 0; k--) {
                int state = s.states[k];
                if (isWater(state)) continue;
                byte kind = kind(state, s.waterOver[k] > 0 || SurfaceData.holdsWater(state));
                float weight = weight(state, kind);
                if (weight <= 0.0f) continue;
                int step = base + count++;
                out.state[step] = state;
                out.kind[step] = kind;
                int tintIndex = look.topTintIndex(state);
                out.tint[step] =
                        tintIndex < 0
                                ? 0xFFFFFFFF
                                : tintAt(s, state, tintIndex, i, firstBiome, cx, cz, mixedBiomes);
                // The block that ends the column hides what lies under it.
                out.weight[step] = k == n - 1 && !open ? 1.0f : weight;
                out.surface[step] = k == 0;
                s.stepWater[count - 1] = s.waterOver[k];
            }
            out.count[i] = count;
            // Under its deepest step a column shows the void, unless that step hides it.
            out.open[i] = count == 0 || out.weight[base] < 1.0f;
            out.deepWater[i] = count == 0 && water > 0;
            // An older version recorded one block under the surface at most: under it lies the
            // water, or what the classic color shows, rather than the void.
            if (columns != null && SurfaceData.isUnknownBelow(columns[blockOff + i])) {
                out.under[i] =
                        water > 0
                                ? out.waterColor[i]
                                : multiply(SurfaceData.baseArgb(packed[i]), out.floorShade[i]);
            }
            // The water over each step: a step is seen through all the water above it, so each
            // step's share takes over from the share over the step above it.
            for (int j = 0; j < count; j++) {
                float total = coverOf(s.stepWater[j]);
                float above = j + 1 < count ? coverOf(s.stepWater[j + 1]) : 0.0f;
                out.water[base + j] =
                        total <= above ? 0.0f : 1.0f - (1.0f - total) / (1.0f - above);
            }
        }
    }

    /** How much of the water's color covers what lies under {@code depth} blocks of it. */
    private static float coverOf(int depth) {
        return depth <= 0 ? 0.0f : SurfaceData.waterCover(depth);
    }

    private boolean isWater(int state) {
        return look.isFluid(state) && SurfaceData.holdsWater(state);
    }

    /**
     * How a state draws in a column: glass-like, a decoration (under water when {@code wet}, as is
     * anything there without a hitbox), or a built block.
     */
    private byte kind(int state, boolean wet) {
        if (look.isGlass(state)) return GLASS;
        if (look.onGround(state) || SurfaceData.isWaterPlant(state)) {
            return wet ? SUBMERGED : DECORATION;
        }
        // Under water, anything without a hitbox grows there, like a plant (coral fans).
        if (wet && SurfaceData.hasNoHitbox(state)) return SUBMERGED;
        return BLOCK;
    }

    /** How much of a state's own color shows over what lies under it, zoomed out (0 to 1). */
    private float weight(int state, byte kind) {
        if (look.topColor(state) == 0) return 0.0f;
        return switch (kind) {
            case GLASS -> look.glassAlpha(state);
            // Zoomed out, a plant under water fills its column: kelp forests and seagrass meadows
            // read as such, not as a faint tint of deep water.
            case SUBMERGED -> SurfaceData.isWaterPlant(state) ? 1.0f : look.decorationWeight(state);
            // Grass and ferns show as the ground they grow on, so the two read as one color.
            case DECORATION -> growsLikeGrass(state) ? 0.0f : look.decorationWeight(state);
            default -> 1.0f;
        };
    }

    /**
     * Whether a decoration is grass or a fern: tinted, cross-shaped and able to grow on more than
     * one block. The map shows only the grass block under it, so the two read as one color.
     */
    private boolean growsLikeGrass(int state) {
        return look.topTintIndex(state) >= 0
                && look.coverage(state) == 0.0f
                && !look.petals(state)
                && look.requiredGround(state) == 0;
    }

    private int tintAt(
            Scratch s,
            int state,
            int tintIndex,
            int column,
            int firstBiome,
            int cx,
            int cz,
            boolean mixedBiomes) {
        if (!mixedBiomes) {
            int biome = s.biomes[column];
            if (biome != firstBiome) return tintMap(s, state, tintIndex, biome, cx, cz);
            int key = (state << 8) | (tintIndex & 0xFF);
            int[] keys = s.uniformKeys;
            int count = s.uniformCount;
            for (int k = 0; k < count; k++) {
                if (keys[k] == key) return s.uniformVals[k];
            }
            int tint = look.tintColor(state, tintIndex, biome, cx, 64, cz) | 0xFF000000;
            if (count < keys.length) {
                keys[count] = key;
                s.uniformVals[count] = tint;
                s.uniformCount = count + 1;
            }
            return tint;
        }
        int key = (state << 8) | (tintIndex & 0xFF);
        int[] keys = s.mixedKeys;
        int count = s.mixedCount;
        int slot = -1;
        for (int k = 0; k < count; k++) {
            if (keys[k] == key) {
                slot = k;
                break;
            }
        }
        if (slot < 0) {
            if (count >= keys.length) return blendedTint(s, state, tintIndex, column, cx, cz);
            slot = count;
            int unique = s.uniqueBiomeCount;
            int[] tints = s.mixedTints[slot];
            if (tints == null || tints.length < unique) {
                tints = new int[Math.max(unique, 4)];
                s.mixedTints[slot] = tints;
            }
            int first =
                    look.tintColor(state, tintIndex, s.uniqueBiomes[0], cx, 64, cz) | 0xFF000000;
            tints[0] = first;
            boolean allEqual = true;
            for (int u = 1; u < unique; u++) {
                int t =
                        look.tintColor(state, tintIndex, s.uniqueBiomes[u], cx, 64, cz)
                                | 0xFF000000;
                tints[u] = t;
                if (t != first) allEqual = false;
            }
            keys[slot] = key;
            s.mixedAllEqual[slot] = allEqual;
            s.mixedCount = count + 1;
        }
        int[] tints = s.mixedTints[slot];
        int box = s.boxBiome[column];
        if (box >= 0) return tints[box];
        if (box == -2) return tintMap(s, state, tintIndex, s.biomes[column], cx, cz);
        if (s.mixedAllEqual[slot]) return tints[0];
        int lx = column & 15;
        int lz = column >>> 4;
        int z0 = Math.max(0, lz - BLEND_RADIUS);
        int z1 = Math.min(15, lz + BLEND_RADIUS);
        int x0 = Math.max(0, lx - BLEND_RADIUS);
        int x1 = Math.min(15, lx + BLEND_RADIUS);
        int[] biomeIdx = s.biomeIdx;
        int r = 0, g = 0, b = 0, n = 0;
        for (int z = z0; z <= z1; z++) {
            int row = z << 4;
            for (int x = x0; x <= x1; x++) {
                int bi = biomeIdx[row | x];
                if (bi < 0) continue;
                int c = tints[bi];
                r += (c >>> 16) & 0xFF;
                g += (c >>> 8) & 0xFF;
                b += c & 0xFF;
                n++;
            }
        }
        return 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
    }

    private int blendedTint(Scratch s, int state, int tintIndex, int column, int cx, int cz) {
        int lx = column & 15;
        int lz = column >>> 4;
        int r = 0, g = 0, b = 0, n = 0;
        for (int z = Math.max(0, lz - BLEND_RADIUS); z <= Math.min(15, lz + BLEND_RADIUS); z++) {
            for (int x = Math.max(0, lx - BLEND_RADIUS);
                    x <= Math.min(15, lx + BLEND_RADIUS);
                    x++) {
                int biome = s.biomes[(z << 4) | x];
                if (biome < 0) continue;
                int c = tintMap(s, state, tintIndex, biome, cx, cz);
                r += (c >>> 16) & 0xFF;
                g += (c >>> 8) & 0xFF;
                b += c & 0xFF;
                n++;
            }
        }
        if (n == 0) return tintMap(s, state, tintIndex, s.biomes[column], cx, cz);
        return 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
    }

    private int tintMap(Scratch s, int state, int tintIndex, int biome, int x, int z) {
        long key = ((long) state << 32) | ((long) ((biome + 1) & 0xFFFF) << 8) | (tintIndex & 0xFF);
        int cached = s.usedFallbackMap ? s.tints.getOrDefault(key, 0) : 0;
        if (cached != 0) return cached;
        int tint = look.tintColor(state, tintIndex, biome, x, 64, z) | 0xFF000000;
        s.usedFallbackMap = true;
        s.tints.put(key, tint);
        return tint;
    }

    private static int multiplyGray(int base, int s) {
        int r = (((base >>> 16) & 0xFF) * s * 0x8081) >>> 23;
        int g = (((base >>> 8) & 0xFF) * s * 0x8081) >>> 23;
        int b = ((base & 0xFF) * s * 0x8081) >>> 23;
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    private static int multiplyTintedGray(int base, int tint, int s) {
        int tr = (((tint >>> 16) & 0xFF) * s * 0x8081) >>> 23;
        int tg = (((tint >>> 8) & 0xFF) * s * 0x8081) >>> 23;
        int tb = ((tint & 0xFF) * s * 0x8081) >>> 23;
        int r = (((base >>> 16) & 0xFF) * tr * 0x8081) >>> 23;
        int g = (((base >>> 8) & 0xFF) * tg * 0x8081) >>> 23;
        int b = ((base & 0xFF) * tb * 0x8081) >>> 23;
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    /** Multiplies two opaque ARGB colors channel by channel. */
    public static int multiply(int a, int b) {
        int r = ((a >>> 16) & 0xFF) * ((b >>> 16) & 0xFF) / 255;
        int g = ((a >>> 8) & 0xFF) * ((b >>> 8) & 0xFF) / 255;
        int bl = (a & 0xFF) * (b & 0xFF) / 255;
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    static int mix(int a, int b, float t) {
        if (t <= 0.0f) return a;
        if (t >= 1.0f) return b | 0xFF000000;
        float u = 1.0f - t;
        int r = Math.round(((a >>> 16) & 0xFF) * u + ((b >>> 16) & 0xFF) * t);
        int g = Math.round(((a >>> 8) & 0xFF) * u + ((b >>> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * u + (b & 0xFF) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    /**
     * The brightness (0 to 255) of ground of relief shade {@code ground} seen through glass shaded
     * {@code glass} (level, see {@link SurfaceData#levelGlass}): glass blurs what lies under it, so
     * only part of its relief shows, and a glass roof reads as one pane over the ground.
     */
    public static int throughGlass(int ground, int glass) {
        return Math.round(glass + (ground - glass) * RELIEF_THROUGH_GLASS);
    }

    private static int gray(int level) {
        int v = Math.clamp(level, 0, 255);
        return 0xFF000000 | v << 16 | v << 8 | v;
    }
}
