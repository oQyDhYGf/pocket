package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.map.SurfaceData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * How {@link TexturedColorizer} colored a chunk before it was made fast: every column walked in
 * full, every tint asked of the appearance anew and averaged over the columns around it. Slow and
 * plain on purpose, for the tests to hold the per-state tables, the shortcuts for opaque and water
 * columns and the tint caches to.
 */
final class ColorizerReference {
    private static final int MAX_STEPS = TexturedColorizer.Columns.MAX_STEPS;

    private ColorizerReference() {}

    private static int gray(int level) {
        int v = Math.clamp(level, 0, 255);
        return 0xFF000000 | v << 16 | v << 8 | v;
    }

    private static byte kind(BlockAppearance look, int state, boolean wet) {
        if (look.isGlass(state)) return TexturedColorizer.GLASS;
        if (look.onGround(state) || SurfaceData.isWaterPlant(state)) {
            return wet ? TexturedColorizer.SUBMERGED : TexturedColorizer.DECORATION;
        }
        // Under water, anything without a hitbox grows there, like a plant (coral fans).
        if (wet && SurfaceData.hasNoHitbox(state)) return TexturedColorizer.SUBMERGED;
        return TexturedColorizer.BLOCK;
    }

    private static float weight(BlockAppearance look, int state, byte kind) {
        if (look.topColor(state) == 0) return 0.0f;
        return switch (kind) {
            case TexturedColorizer.GLASS -> look.glassAlpha(state);
            case TexturedColorizer.SUBMERGED ->
                    SurfaceData.isWaterPlant(state) ? 1.0f : look.decorationWeight(state);
            case TexturedColorizer.DECORATION -> {
                // Grass and ferns show as the ground they grow on.
                boolean growsLikeGrass =
                        look.topTintIndex(state) >= 0
                                && look.coverage(state) == 0.0f
                                && !look.petals(state)
                                && look.requiredGround(state) == 0;
                yield growsLikeGrass ? 0.0f : look.decorationWeight(state);
            }
            default -> 1.0f;
        };
    }

    /**
     * A state's tint at a column: its biome's, or where the chunk holds several biomes, the average
     * over the columns with a biome within {@link TexturedColorizer#BLEND_RADIUS}.
     */
    private static int tintAt(
            BlockAppearance look,
            int[] biomes,
            boolean mixed,
            int state,
            int column,
            int x,
            int z) {
        int tintIndex = look.topTintIndex(state);
        if (tintIndex < 0) return 0xFFFFFFFF;
        int own = look.tintColor(state, tintIndex, biomes[column], x, 64, z) | 0xFF000000;
        if (!mixed) return own;
        int radius = TexturedColorizer.BLEND_RADIUS;
        int lx = column & 15;
        int lz = column >>> 4;
        int r = 0, g = 0, b = 0, n = 0;
        for (int nz = Math.max(0, lz - radius); nz <= Math.min(15, lz + radius); nz++) {
            for (int nx = Math.max(0, lx - radius); nx <= Math.min(15, lx + radius); nx++) {
                int biome = biomes[(nz << 4) | nx];
                if (biome < 0) continue;
                int c = look.tintColor(state, tintIndex, biome, x, 64, z) | 0xFF000000;
                r += (c >>> 16) & 0xFF;
                g += (c >>> 8) & 0xFF;
                b += c & 0xFF;
                n++;
            }
        }
        return n == 0 ? own : 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
    }

    static void colorChunk(
            BlockAppearance look,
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
        int water = Block.getId(Blocks.WATER.defaultBlockState());
        int[] biomes = new int[SurfaceData.COLUMNS];
        int firstBiome = Integer.MIN_VALUE;
        boolean mixed = false;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int word = packed[i] == 0 ? 0 : blocks[blockOff + i];
            biomes[i] = word == 0 ? -1 : SurfaceData.blockBiome(word);
            if (biomes[i] >= 0) {
                if (firstBiome == Integer.MIN_VALUE) firstBiome = biomes[i];
                else if (biomes[i] != firstBiome) mixed = true;
            }
        }
        int cx = originX + 8;
        int cz = originZ + 8;
        int[] states = new int[MAX_STEPS];
        int[] depths = new int[MAX_STEPS];
        int[] waterOver = new int[MAX_STEPS];
        int[] stepState = new int[MAX_STEPS];
        byte[] stepKind = new byte[MAX_STEPS];
        float[] stepWeight = new float[MAX_STEPS];
        boolean[] stepSurface = new boolean[MAX_STEPS];
        int[] stepWater = new int[MAX_STEPS];
        int at = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            int layerCount = SurfaceData.layerCount(columns[blockOff + i]);
            int first = at;
            at += layerCount;
            byte p = packed[i];
            if (p == 0) {
                out[i] = 0;
                continue;
            }
            int classic = SurfaceData.baseArgb(p);
            int surfaceShade = gray(shade[i]);
            int surface = SurfaceData.blockState(blocks[blockOff + i]);
            if (surface == 0) {
                // Nothing known to draw: the classic color.
                out[i] = TexturedColorizer.multiply(classic, surfaceShade);
                continue;
            }
            // The column top first: its surface, then each layer under it.
            int n = 0;
            states[n] = surface;
            depths[n++] = 0;
            for (int k = first; k < first + layerCount; k++) {
                states[n] = SurfaceData.layerState(layers[k]);
                depths[n++] = SurfaceData.layerDepth(layers[k]);
            }
            boolean open = !SurfaceData.endsColumn(states[n - 1]);
            // The water over each of them: the runs of water, and of what holds water, above it.
            int deep = 0;
            for (int k = 0; k < n; k++) {
                // A water plant lies under the water of its own block, even at the surface.
                waterOver[k] = deep == 0 && SurfaceData.isWaterPlant(states[k]) ? 1 : deep;
                if (SurfaceData.holdsWater(states[k]) && (k + 1 < n || open)) {
                    int below = k + 1 < n ? depths[k + 1] : depths[k] + SurfaceData.MAX_WATER_DEPTH;
                    deep += below - depths[k];
                }
            }
            int waterColor = 0;
            if (deep > 0) {
                waterColor =
                        TexturedColorizer.multiply(
                                look.topColor(water),
                                TexturedColorizer.multiply(
                                        tintAt(look, biomes, mixed, water, i, cx, cz),
                                        gray(Math.round(SurfaceData.waterShade(deep) * 255))));
            }
            int underShade =
                    look.isGlass(surface)
                            ? gray(TexturedColorizer.throughGlass(floorShade[i], shade[i]))
                            : gray(floorShade[i]);
            // Bottom first: the steps that draw something. Water itself is not one: it lies over
            // the steps under it.
            int count = 0;
            for (int k = n - 1; k >= 0; k--) {
                int state = states[k];
                if (look.isFluid(state) && SurfaceData.holdsWater(state)) continue;
                byte kind = kind(look, state, waterOver[k] > 0 || SurfaceData.holdsWater(state));
                float weight = weight(look, state, kind);
                if (weight <= 0.0f) continue;
                stepState[count] = state;
                stepKind[count] = kind;
                // The block that ends the column hides what lies under it.
                stepWeight[count] = k == n - 1 && !open ? 1.0f : weight;
                stepSurface[count] = k == 0;
                stepWater[count++] = waterOver[k];
            }
            if (count == 0) {
                out[i] = deep > 0 ? waterColor : TexturedColorizer.multiply(classic, surfaceShade);
                continue;
            }
            // Under its deepest step a column shows the void, unless that step hides it; where
            // only one block under the surface was recorded, the water or the classic color.
            int color = 0;
            if (stepWeight[0] < 1.0f) {
                color = TexturedColorizer.VOID;
                if (SurfaceData.isUnknownBelow(columns[blockOff + i])) {
                    color = deep > 0 ? waterColor : TexturedColorizer.multiply(classic, underShade);
                }
            }
            for (int j = 0; j < count; j++) {
                int state = stepState[j];
                int base =
                        switch (stepKind[j]) {
                            case TexturedColorizer.GLASS -> look.glassColor(state);
                            case TexturedColorizer.DECORATION, TexturedColorizer.SUBMERGED ->
                                    look.accentColor(state);
                            default -> look.topColor(state);
                        };
                int own =
                        TexturedColorizer.multiply(
                                base,
                                TexturedColorizer.multiply(
                                        tintAt(look, biomes, mixed, state, i, cx, cz),
                                        stepSurface[j] ? surfaceShade : underShade));
                color = TexturedColorizer.mix(color, own, stepWeight[j]);
                // A step is seen through all the water above it, so its share of the water's
                // color takes over from the share over the step above it.
                float total = stepWater[j] <= 0 ? 0.0f : SurfaceData.waterCover(stepWater[j]);
                float above =
                        j + 1 < count && stepWater[j + 1] > 0
                                ? SurfaceData.waterCover(stepWater[j + 1])
                                : 0.0f;
                float share = total <= above ? 0.0f : 1.0f - (1.0f - total) / (1.0f - above);
                color = TexturedColorizer.mix(color, waterColor, share);
            }
            out[i] = color;
        }
    }
}
