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
        final int[] biomes = new int[SurfaceData.COLUMNS];
        // One column's states and depths, top first: its surface, then its layers.
        final int[] states = new int[Columns.MAX_STEPS];
        final int[] depths = new int[Columns.MAX_STEPS];
        // Water over each of them, in blocks.
        final int[] waterOver = new int[Columns.MAX_STEPS];
        // Water over each step, bottom first.
        final int[] stepWater = new int[Columns.MAX_STEPS];
        final Columns columns = new Columns();
        final Long2IntOpenHashMap tints = new Long2IntOpenHashMap();
    }

    private final BlockAppearance look;

    public TexturedColorizer(BlockAppearance look) {
        this.look = look;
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
        Columns c = SCRATCH.get().columns;
        resolve(packed, blocks, columns, layers, blockOff, shade, floorShade, originX, originZ, c);
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            byte p = packed[i];
            if (p == 0) {
                out[i] = 0;
                continue;
            }
            int count = c.count[i];
            if (c.deepWater[i]) {
                out[i] = c.waterColor[i];
                continue;
            }
            if (count == 0) {
                // Nothing known to draw: the classic color.
                out[i] = multiply(SurfaceData.baseArgb(p), c.shade[i]);
                continue;
            }
            int color = c.open[i] ? c.under[i] : 0;
            for (int k = i * Columns.MAX_STEPS, end = k + count; k < end; k++) {
                int own = stepColor(c, i, k);
                color = mix(color, own, c.weight[k]);
                color = mix(color, c.waterColor[i], c.water[k]);
            }
            out[i] = color;
        }
    }

    /** A step's own color zoomed out: its texture's (or petals') average, tinted and shaded. */
    private int stepColor(Columns c, int column, int step) {
        int state = c.state[step];
        int shade = c.surface[step] ? c.shade[column] : c.floorShade[column];
        int base =
                switch (c.kind[step]) {
                    case GLASS -> look.glassColor(state);
                    case DECORATION, SUBMERGED -> look.accentColor(state);
                    default -> look.topColor(state);
                };
        return multiply(base, multiply(c.tint[step], shade));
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
        s.tints.clear();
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
                int waterTint = tintAt(s, WATER, i, cx, cz, mixedBiomes);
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
                out.tint[step] = tintAt(s, state, i, cx, cz, mixedBiomes);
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

    private int tintAt(Scratch s, int state, int column, int cx, int cz, boolean mixedBiomes) {
        int tintIndex = look.topTintIndex(state);
        if (tintIndex < 0) return 0xFFFFFFFF;
        return mixedBiomes
                ? blendedTint(s, state, tintIndex, column, cx, cz)
                : tint(s, state, tintIndex, s.biomes[column], cx, cz);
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
                int c = tint(s, state, tintIndex, biome, cx, cz);
                r += (c >>> 16) & 0xFF;
                g += (c >>> 8) & 0xFF;
                b += c & 0xFF;
                n++;
            }
        }
        if (n == 0) return tint(s, state, tintIndex, s.biomes[column], cx, cz);
        return 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
    }

    private int tint(Scratch s, int state, int tintIndex, int biome, int x, int z) {
        long key = ((long) state << 32) | ((long) ((biome + 1) & 0xFFFF) << 8) | (tintIndex & 0xFF);
        int cached = s.tints.getOrDefault(key, 0);
        if (cached != 0) return cached;
        int tint = look.tintColor(state, tintIndex, biome, x, 64, z) | 0xFF000000;
        s.tints.put(key, tint);
        return tint;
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
