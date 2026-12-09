package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.map.SurfaceData;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;

/**
 * Colors 2D map chunks with block textures: each column takes its top face's average texture color
 * from the active resource packs, multiplied by its biome tint and the map's {@link
 * SurfaceData#relief} shading (never above 1, so the same multiplier works as a vertex color over
 * the texture itself). Where a chunk holds several biomes, tints are averaged over the columns
 * within two blocks in that chunk; each chunk is colored on its own, so tints still change in a
 * step at chunk borders between biomes (unlike the game's biome blend). Decorations (flowers,
 * petals, torches...) are mixed over the block under them (or, for data sampled without it, the
 * ground next to them) instead of showing their sprite's average alone, and grass and ferns take
 * the color of the ground they grow on. Built blocks fill their column with their own color,
 * however little of it they cover (fences, walls, iron bars), except glass-like ones (glass, panes,
 * ice), which show what lies under them through their color as much as their texture is
 * see-through, with only part of its relief. Water shows the ground and plants (kelp, seagrass)
 * under it, fading into the water's color as it deepens. Columns without a known block keep the
 * classic map color. Thread-safe: tile and LOD threads call it concurrently.
 */
public final class TexturedColorizer implements SurfaceData.Colorizer {
    /** Bumped whenever columns are drawn differently from the same blocks. */
    private static final int DRAWING_VERSION = 7;

    /** How much of the relief of the ground under glass shows through it (0 to 1). */
    private static final float RELIEF_THROUGH_GLASS = 0.5f;

    private static final int WATER = Block.getId(Blocks.WATER.defaultBlockState());

    private static final int SAND = Block.getId(Blocks.SAND.defaultBlockState());

    private static final int BLEND_RADIUS = 2;

    /** How far (in columns) to look for the ground under a decoration. */
    private static final int GROUND_RADIUS = 3;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** What each column of a chunk draws, resolved by {@link #resolve}. */
    public static final class Columns {
        /** Block drawn as the column's ground (0: unknown, use the classic color). */
        public final int[] ground = new int[SurfaceData.COLUMNS];

        /** Biome tint of the ground's tinted faces (opaque ARGB, white when untinted). */
        public final int[] groundTint = new int[SurfaceData.COLUMNS];

        /** Decoration drawn over the ground (a flower, torch, fence...), or 0. */
        public final int[] top = new int[SurfaceData.COLUMNS];

        /** Biome tint of the decoration's tinted faces. */
        public final int[] topTint = new int[SurfaceData.COLUMNS];

        /**
         * Relief shading as an opaque gray multiplier; for water over a known floor, how dark the
         * water is at its depth.
         */
        public final int[] shade = new int[SurfaceData.COLUMNS];

        /**
         * The block a column's surface stands over, when known: the floor under water, or the block
         * under a see-through surface (glass, a fence, a plant...); else 0.
         */
        public final int[] floor = new int[SurfaceData.COLUMNS];

        /** Biome tint of the floor's tinted faces. */
        public final int[] floorTint = new int[SurfaceData.COLUMNS];

        /**
         * A plant (kelp, seagrass, a flower under glass...) recorded as the floor, drawn over a
         * {@link #floor} guessed from the columns around it; else 0. Under water, {@link
         * #waterCover} is then the water over the plant, and {@link #seabedCover} the rest over the
         * floor.
         */
        public final int[] floorTop = new int[SurfaceData.COLUMNS];

        /**
         * Under a plant under water, how much more of the water's color covers the floor under it
         * (0 to 1), so the floor is as deep in the water as the seabed around it; else 0.
         */
        public final float[] seabedCover = new float[SurfaceData.COLUMNS];

        /** Biome tint of the floor plant's tinted faces. */
        public final int[] floorTopTint = new int[SurfaceData.COLUMNS];

        /**
         * Relief shading of the floor as an opaque gray multiplier, softened under glass ({@link
         * #throughGlass}).
         */
        public final int[] floorShade = new int[SurfaceData.COLUMNS];

        /** Out of water: the column's own surface block as it is in the world, else 0. */
        public final int[] surface = new int[SurfaceData.COLUMNS];

        /** Biome tint of the surface block's tinted faces. */
        public final int[] surfaceTint = new int[SurfaceData.COLUMNS];

        /**
         * For a glass-like surface (glass, panes, ice...), how much of its own color covers what
         * lies under it (its texture's opacity, 0 to 1); else 0.
         */
        public final float[] glassCover = new float[SurfaceData.COLUMNS];

        /**
         * How much of the water's own color covers the floor (0 to 1), or 0 for columns drawn
         * without a floor.
         */
        public final float[] waterCover = new float[SurfaceData.COLUMNS];
    }

    private static final class Scratch {
        final int[] states = new int[SurfaceData.COLUMNS];
        final int[] biomes = new int[SurfaceData.COLUMNS];
        // Water plants reaching the surface, else 0.
        final int[] surfacePlants = new int[SurfaceData.COLUMNS];
        // The recorded floor when it is ground, not a plant (to guess the ground under plants).
        final int[] grounds = new int[SurfaceData.COLUMNS];
        final int[] groundDepths = new int[SurfaceData.COLUMNS];
        // Solid, non-decoration top blocks (to guess the ground under decorations), else 0.
        final int[] solidTops = new int[SurfaceData.COLUMNS];
        // Fluid top blocks (a lily pad out on a lake floats on water), else 0.
        final int[] fluids = new int[SurfaceData.COLUMNS];
        // The distinct values of the ring last searched by nearestRing, and how often each occurs.
        final int[] candidates = new int[(GROUND_RADIUS * 2 + 1) * (GROUND_RADIUS * 2 + 1)];
        final int[] counts = new int[candidates.length];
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
            int @Nullable [] floors,
            int blockOff,
            int[] shade,
            int[] floorShade,
            int originX,
            int originZ,
            int[] out) {
        if (blocks == null) {
            SurfaceData.MAP_COLORS.colorChunk(
                    packed, null, floors, blockOff, shade, floorShade, originX, originZ, out);
            return;
        }
        Columns c = SCRATCH.get().columns;
        resolve(packed, blocks, floors, blockOff, shade, floorShade, originX, originZ, c);
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            byte p = packed[i];
            if (p == 0) {
                out[i] = 0;
                continue;
            }
            int ground = c.ground[i];
            int color =
                    ground == 0
                            ? multiply(SurfaceData.baseArgb(p), c.shade[i])
                            : multiply(
                                    look.topColor(ground), multiply(c.groundTint[i], c.shade[i]));
            int top = c.top[i];
            if (top != 0) {
                int accent = multiply(look.accentColor(top), multiply(c.topTint[i], c.shade[i]));
                color = mix(color, accent, look.decorationWeight(top));
            }
            float glass = c.glassCover[i];
            if (glass > 0.0f) {
                // Glass over what lies under it: its floor, else (clear glass over a floor too far
                // down) the color the classic map gives it, which comes from below.
                int surface = c.surface[i];
                int own =
                        multiply(look.glassColor(surface), multiply(c.surfaceTint[i], c.shade[i]));
                int floor = c.floor[i];
                int under =
                        floor != 0
                                ? multiply(
                                        look.topColor(floor),
                                        multiply(c.floorTint[i], c.floorShade[i]))
                                : SurfaceData.isClear(surface)
                                        ? multiply(SurfaceData.baseArgb(p), c.floorShade[i])
                                        : own;
                int plant = c.floorTop[i];
                if (plant != 0) {
                    int accent =
                            multiply(
                                    look.accentColor(plant),
                                    multiply(c.floorTopTint[i], c.floorShade[i]));
                    under = mix(under, accent, look.decorationWeight(plant));
                }
                color = mix(under, own, glass);
            }
            float cover = c.waterCover[i];
            if (cover > 0.0f) {
                int floor = c.floor[i];
                int floorColor =
                        multiply(look.topColor(floor), multiply(c.floorTint[i], c.floorShade[i]));
                int plant = c.floorTop[i];
                if (plant != 0) {
                    // Zoomed out, a plant under water fills its column: kelp forests and seagrass
                    // meadows read as such, not as a faint tint of deep water.
                    floorColor =
                            multiply(
                                    look.accentColor(plant),
                                    multiply(c.floorTopTint[i], c.floorShade[i]));
                }
                color = mix(floorColor, color, cover);
            }
            out[i] = color;
        }
    }

    /**
     * Works out, per column, the ground block, the decoration over it, the surface block and the
     * floor under it or under water, their biome tints and the shading ({@code shade} and {@code
     * floorShade} from {@link SurfaceData#relief}). A decoration's ground is the block recorded
     * under it, else (for data sampled without floors) the block it must grow on (farmland under
     * crops), else the most common solid top block nearest to it in the chunk, else grass.
     */
    public void resolve(
            byte[] packed,
            int[] blocks,
            int @Nullable [] floors,
            int blockOff,
            int[] shade,
            int[] floorShade,
            int originX,
            int originZ,
            Columns out) {
        Scratch s = SCRATCH.get();
        s.tints.clear();
        int[] states = s.states;
        int[] biomes = s.biomes;
        int firstBiome = Integer.MIN_VALUE;
        boolean mixedBiomes = false;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int word = packed[i] == 0 ? 0 : blocks[blockOff + i];
            states[i] = SurfaceData.blockState(word);
            boolean water = (packed[i] & 0xFF) >> 2 == MapColor.WATER.id;
            // Kelp, seagrass and bubble columns reaching the surface are drawn as the water
            // around them, with plants just under it.
            s.surfacePlants[i] = water && look.onGround(states[i]) ? states[i] : 0;
            if (water && !look.isFluid(states[i])) states[i] = WATER;
            int state = states[i];
            boolean fluid = look.isFluid(state);
            s.fluids[i] = fluid ? state : 0;
            s.solidTops[i] =
                    state == 0 || look.topColor(state) == 0 || look.onGround(state) || fluid
                            ? 0
                            : state;
            int floor = floors == null ? 0 : SurfaceData.floorState(floors[blockOff + i]);
            s.grounds[i] = look.topColor(floor) == 0 || standsOver(floor) ? 0 : floor;
            s.groundDepths[i] =
                    s.grounds[i] == 0 ? 0 : SurfaceData.floorDepth(floors[blockOff + i]);
            biomes[i] = word == 0 ? -1 : SurfaceData.blockBiome(word);
            if (biomes[i] >= 0) {
                if (firstBiome == Integer.MIN_VALUE) firstBiome = biomes[i];
                else if (biomes[i] != firstBiome) mixedBiomes = true;
            }
        }
        int cx = originX + 8;
        int cz = originZ + 8;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            byte p = packed[i];
            int state = states[i];
            out.shade[i] = gray(shade[i]);
            out.ground[i] = 0;
            out.top[i] = 0;
            out.groundTint[i] = 0xFFFFFFFF;
            out.topTint[i] = 0xFFFFFFFF;
            out.floor[i] = 0;
            out.floorTint[i] = 0xFFFFFFFF;
            out.floorTop[i] = 0;
            out.seabedCover[i] = 0.0f;
            out.floorTopTint[i] = 0xFFFFFFFF;
            out.floorShade[i] = gray(floorShade[i]);
            out.waterCover[i] = 0.0f;
            out.surface[i] = 0;
            out.surfaceTint[i] = 0xFFFFFFFF;
            out.glassCover[i] = 0.0f;
            if (p == 0) continue;
            boolean water = (p & 0xFF) >> 2 == MapColor.WATER.id;
            int floorWord = floors == null ? 0 : floors[blockOff + i];
            if (!water) {
                if (look.topColor(state) != 0) {
                    out.surface[i] = state;
                    out.surfaceTint[i] = tintAt(s, state, i, cx, cz, mixedBiomes);
                }
                int under = SurfaceData.floorState(floorWord);
                if (standsOver(under)) {
                    // A plant, a fence... under glass or a pane: drawn over the ground around it.
                    out.floorTop[i] = under;
                    out.floorTopTint[i] = tintAt(s, under, i, cx, cz, mixedBiomes);
                    under = mostCommonNear(s, s.grounds, i);
                    if (under == 0) under = BlockAppearance.fallbackGround();
                }
                if (look.topColor(under) != 0) {
                    out.floor[i] = under;
                    out.floorTint[i] = tintAt(s, under, i, cx, cz, mixedBiomes);
                }
            }
            if (state == 0 || look.topColor(state) == 0) continue;
            int ground = state;
            if (look.onGround(state)) {
                if (!growsLikeGrass(state)) {
                    out.top[i] = state;
                    out.topTint[i] = tintAt(s, state, i, cx, cz, mixedBiomes);
                }
                // The block it stands on, else a guess: what it must grow on, or what is near.
                ground = out.floorTop[i] == 0 ? out.floor[i] : 0;
                if (ground == 0) ground = look.requiredGround(state);
                if (ground == 0) ground = mostCommonNear(s, s.solidTops, i);
                if (ground == 0) ground = mostCommonNear(s, s.fluids, i);
                if (ground == 0) ground = BlockAppearance.fallbackGround();
            } else if (!water && look.isGlass(state)) {
                out.glassCover[i] = look.glassAlpha(state);
                out.floorShade[i] = gray(throughGlass(floorShade[i], shade[i]));
            }
            out.ground[i] = ground;
            out.groundTint[i] = tintAt(s, ground, i, cx, cz, mixedBiomes);
            if (!water) continue;
            int depth = SurfaceData.floorDepth(floorWord);
            int floor = SurfaceData.floorState(floorWord);
            int plant = s.surfacePlants[i];
            if (plant == 0 && standsOver(floor)) plant = floor;
            if (plant == 0 && depth == 0) continue;
            // Water: darker as it deepens, over its floor when that is known. A plant reaching the
            // surface is seen through almost no water; one deeper down is the recorded floor, over
            // a seabed guessed from the water around it.
            int seen = s.surfacePlants[i] != 0 ? 0 : depth;
            int seabedDepth = depth;
            if (plant != 0) {
                out.floorTop[i] = plant;
                out.floorTopTint[i] = tintAt(s, plant, i, cx, cz, mixedBiomes);
                if (s.grounds[i] == 0) {
                    // The seabed around it, as deep as it lies there on average.
                    floor = mostCommonNear(s, s.grounds, i);
                    seabedDepth = averageNear(s, s.groundDepths, i);
                    if (floor == 0) floor = SAND;
                }
                seabedDepth = Math.max(seabedDepth, seen + 1);
            }
            // The water is as dark as it is deep down to its seabed, plants or not.
            out.shade[i] = gray(Math.round(SurfaceData.waterShade(seabedDepth) * 255));
            if (floor == 0 || look.topColor(floor) == 0) continue;
            out.floor[i] = floor;
            out.floorTint[i] = tintAt(s, floor, i, cx, cz, mixedBiomes);
            float cover = SurfaceData.waterCover(seen);
            out.waterCover[i] = cover;
            if (plant != 0) {
                // Water layers multiply: what lies under the plant shows through both.
                float total = SurfaceData.waterCover(seabedDepth);
                out.seabedCover[i] = Math.clamp(1.0f - (1.0f - total) / (1.0f - cover), 0, 1);
            }
        }
    }

    /**
     * Whether a recorded floor block only partly fills its block (a plant, kelp, a sea pickle, a
     * coral fan, a waterlogged fence...), so the ground under it is guessed from the columns around
     * it and it is drawn over that.
     */
    private boolean standsOver(int floor) {
        return floor != 0
                && !look.isFluid(floor)
                && (look.onGround(floor) || SurfaceData.seesThrough(floor));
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

    /**
     * The most common non-zero value of {@code values} in the nearest ring of columns around {@code
     * column} that holds any (within {@link #GROUND_RADIUS}, in this chunk), else 0.
     */
    private static int mostCommonNear(Scratch s, int[] values, int column) {
        int n = nearestRing(s, values, column);
        if (n == 0) return 0;
        int best = 0;
        for (int k = 1; k < n; k++) {
            if (s.counts[k] > s.counts[best]) best = k;
        }
        return s.candidates[best];
    }

    /** Like {@link #mostCommonNear}, but the rounded average of the ring's non-zero values. */
    private static int averageNear(Scratch s, int[] values, int column) {
        int n = nearestRing(s, values, column);
        long sum = 0;
        int count = 0;
        for (int k = 0; k < n; k++) {
            sum += (long) s.candidates[k] * s.counts[k];
            count += s.counts[k];
        }
        return count == 0 ? 0 : Math.round((float) sum / count);
    }

    /**
     * Gathers the distinct non-zero values of {@code values} in the nearest ring of columns around
     * {@code column} that holds any into {@code s.candidates}, each counted in {@code s.counts},
     * and returns how many there are (0 when none lie within {@link #GROUND_RADIUS}).
     */
    private static int nearestRing(Scratch s, int[] values, int column) {
        int lx = column & 15;
        int lz = column >>> 4;
        for (int r = 1; r <= GROUND_RADIUS; r++) {
            int n = 0;
            for (int z = Math.max(0, lz - r); z <= Math.min(15, lz + r); z++) {
                for (int x = Math.max(0, lx - r); x <= Math.min(15, lx + r); x++) {
                    if (Math.max(Math.abs(x - lx), Math.abs(z - lz)) != r) continue;
                    int value = values[(z << 4) | x];
                    if (value == 0) continue;
                    int k = 0;
                    while (k < n && s.candidates[k] != value) k++;
                    if (k == n) {
                        s.candidates[n] = value;
                        s.counts[n] = 0;
                        n++;
                    }
                    s.counts[k]++;
                }
            }
            if (n > 0) return n;
        }
        return 0;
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
