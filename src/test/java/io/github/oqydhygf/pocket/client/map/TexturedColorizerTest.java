package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import io.github.oqydhygf.pocket.map.SurfaceData;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class TexturedColorizerTest {
    private static BlockAppearance appearance;
    private static TexturedColorizer colorizer;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        appearance = syntheticAppearance();
        colorizer = new TexturedColorizer(appearance);
    }

    static BlockAppearance syntheticAppearance() {
        int n = Block.BLOCK_STATE_REGISTRY.size();
        int[] topColor = new int[n];
        byte[] topTintIndex = new byte[n];
        Arrays.fill(topTintIndex, (byte) -1);
        float[] coverage = new float[n];
        float[] faceArea = new float[n];
        boolean[] onGround = new boolean[n];
        boolean[] glass = new boolean[n];
        int[] glassColor = new int[n];
        float[] glassAlpha = new float[n];
        int[] accent = new int[n];
        boolean[] petals = new boolean[n];
        boolean[] fluid = new boolean[n];
        int[] requiredGround = new int[n];
        int farmland = Block.getId(Blocks.FARMLAND.defaultBlockState());

        for (int id = 1; id < n; id++) {
            BlockState st = Block.BLOCK_STATE_REGISTRY.byId(id);
            if (st == null || st.isAir()) continue;
            Block block = st.getBlock();
            MapColor mc;
            try {
                mc = st.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            } catch (RuntimeException e) {
                continue;
            }
            int col = mc == MapColor.NONE ? 0xFF8899AA : 0xFF000000 | mc.col;
            topColor[id] = col;
            accent[id] = col;
            coverage[id] = 1.0f;
            faceArea[id] = 1.0f;
            if (block instanceof LiquidBlock) {
                fluid[id] = true;
                if (block == Blocks.WATER) topTintIndex[id] = 0;
            } else if (SurfaceData.isGlassy(id)) {
                glass[id] = true;
                glassColor[id] = col;
                glassAlpha[id] = 0.35f;
            } else if (block == Blocks.GRASS_BLOCK
                    || block == Blocks.OAK_LEAVES
                    || block == Blocks.BIRCH_LEAVES
                    || block == Blocks.SPRUCE_LEAVES) {
                topTintIndex[id] = 0;
            } else if (block == Blocks.SHORT_GRASS || block == Blocks.FERN) {
                topTintIndex[id] = 0;
                coverage[id] = 0.0f;
                faceArea[id] = 0.25f;
                onGround[id] = true;
            } else if (block == Blocks.DANDELION || block == Blocks.POPPY) {
                coverage[id] = 0.0f;
                faceArea[id] = 0.3f;
                onGround[id] = true;
                petals[id] = true;
                accent[id] = block == Blocks.POPPY ? 0xFFE02020 : 0xFFF0D020;
            } else if (block == Blocks.SNOW) {
                // Without a hitbox, a snow layer under water draws as a submerged decoration:
                // its accent color has to differ for the test to tell which one was used.
                accent[id] = 0xFF3050C0;
            } else if (block == Blocks.WHEAT) {
                coverage[id] = 0.0f;
                faceArea[id] = 0.5f;
                onGround[id] = true;
                requiredGround[id] = farmland;
            }
        }
        return new BlockAppearance(
                n,
                topColor,
                topTintIndex,
                coverage,
                faceArea,
                onGround,
                glass,
                glassColor,
                glassAlpha,
                accent,
                petals,
                fluid,
                requiredGround,
                (stateId, tintIndex, biomeId, x, y, z) -> {
                    int h = (biomeId + 7) * 0x9E3779B9 ^ (stateId * 31) ^ (x * 17 + z * 13);
                    int r = 80 + ((h >>> 16) & 0x7F);
                    int g = 100 + ((h >>> 8) & 0x7F);
                    int b = 60 + (h & 0x7F);
                    return 0xFF000000 | (r << 16) | (g << 8) | b;
                });
    }

    /** Reference coloring via {@link TexturedColorizer#resolve} + the classic Columns loop. */
    private static void colorViaResolve(
            TexturedColorizer tc,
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
        TexturedColorizer.Columns c = new TexturedColorizer.Columns();
        tc.resolve(
                packed, blocks, columns, layers, blockOff, shade, floorShade, originX, originZ, c);
        BlockAppearance look = tc.appearance();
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
                out[i] = TexturedColorizer.multiply(SurfaceData.baseArgb(p), c.shade[i]);
                continue;
            }
            int color = c.open[i] ? c.under[i] : 0;
            for (int k = i * TexturedColorizer.Columns.MAX_STEPS, end = k + count; k < end; k++) {
                int state = c.state[k];
                int sh = c.surface[k] ? c.shade[i] : c.floorShade[i];
                int base =
                        switch (c.kind[k]) {
                            case TexturedColorizer.GLASS -> look.glassColor(state);
                            case TexturedColorizer.DECORATION, TexturedColorizer.SUBMERGED ->
                                    look.accentColor(state);
                            default -> look.topColor(state);
                        };
                int own =
                        TexturedColorizer.multiply(base, TexturedColorizer.multiply(c.tint[k], sh));
                color = TexturedColorizer.mix(color, own, c.weight[k]);
                color = TexturedColorizer.mix(color, c.waterColor[i], c.water[k]);
            }
            out[i] = color;
        }
    }

    @Test
    void fusedColorChunkMatchesResolveAcrossAllColumnTypesAndBiomeMixes() {
        int grass = Block.getId(Blocks.GRASS_BLOCK.defaultBlockState());
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int sand = Block.getId(Blocks.SAND.defaultBlockState());
        int water = Block.getId(Blocks.WATER.defaultBlockState());
        int kelp = Block.getId(Blocks.KELP.defaultBlockState());
        int glass = Block.getId(Blocks.GLASS.defaultBlockState());
        int leaves = Block.getId(Blocks.OAK_LEAVES.defaultBlockState());
        int poppy = Block.getId(Blocks.POPPY.defaultBlockState());
        int shortGrass = Block.getId(Blocks.SHORT_GRASS.defaultBlockState());
        int wheat = Block.getId(Blocks.WHEAT.defaultBlockState());
        int snow = Block.getId(Blocks.SNOW.defaultBlockState());
        int[] palette = {
            0, grass, stone, sand, water, kelp, glass, leaves, poppy, shortGrass, wheat
        };

        Random rng = new Random(42);
        // Test uniform biome, 2-biome split, multi-biome noise, unknown biomes (-1), and all-empty.
        for (int mode = 0; mode < 6; mode++) {
            byte[] packed = new byte[SurfaceData.COLUMNS];
            int[] blocks = new int[SurfaceData.COLUMNS];
            int[] columns = new int[SurfaceData.COLUMNS];
            int[] layerBuf = new int[SurfaceData.MAX_CHUNK_LAYERS];
            int[] shade = new int[SurfaceData.COLUMNS];
            int[] floorShade = new int[SurfaceData.COLUMNS];
            int layerAt = 0;

            for (int i = 0; i < SurfaceData.COLUMNS; i++) {
                int lx = i & 15;
                int lz = i >>> 4;
                shade[i] = 128 + rng.nextInt(128);
                floorShade[i] = 128 + rng.nextInt(128);
                int biome =
                        switch (mode) {
                            case 0 -> 3; // uniform biome
                            case 1 -> lx < 8 ? 1 : 2; // 2-biome split
                            case 2 -> (lx / 4) + (lz / 4) * 4; // 16 biomes
                            case 3 -> rng.nextInt(4) == 0 ? -1 : 5; // uniform + unknown biome holes
                            case 4 -> lx < 5 ? -1 : (lz < 8 ? 2 : 7); // mixed + unknown holes
                            default -> -1; // all unknown biome
                        };
                int state = palette[rng.nextInt(palette.length)];
                if (state == 0 && rng.nextBoolean()) {
                    packed[i] = 0;
                    continue;
                }
                packed[i] = (byte) ((1 + rng.nextInt(40)) << 2);
                blocks[i] = SurfaceData.packBlock(state, biome);
                int count = 0;
                if (state == water) {
                    int r = rng.nextInt(4);
                    if (r == 0) {
                        layerBuf[layerAt++] = SurfaceData.packLayer(4, sand);
                        count = 1;
                    } else if (r == 3) {
                        // A seabed without a hitbox, which only mods put under water.
                        layerBuf[layerAt++] = SurfaceData.packLayer(3, snow);
                        count = 1;
                    } else if (r == 1) {
                        layerBuf[layerAt++] = SurfaceData.packLayer(2, kelp);
                        layerBuf[layerAt++] = SurfaceData.packLayer(6, sand);
                        count = 2;
                    } // r == 2: deep water (open, 0 layers)
                } else if (state == glass
                        || state == leaves
                        || state == poppy
                        || state == shortGrass
                        || state == wheat) {
                    int r = rng.nextInt(3);
                    if (r == 0) {
                        layerBuf[layerAt++] = SurfaceData.packLayer(1, grass);
                        count = 1;
                    } else if (r == 1) {
                        layerBuf[layerAt++] = SurfaceData.packLayer(1, water);
                        layerBuf[layerAt++] = SurfaceData.packLayer(5, sand);
                        count = 2;
                    } // r == 2: over void / unknown below
                }
                int col = SurfaceData.packColumn(count, rng.nextInt(16));
                columns[i] = rng.nextInt(5) == 0 ? SurfaceData.withUnknownBelow(col) : col;
            }
            int[] layers = Arrays.copyOf(layerBuf, layerAt);
            int[] expected = new int[SurfaceData.COLUMNS];
            int[] actual = new int[SurfaceData.COLUMNS];
            colorViaResolve(
                    colorizer,
                    packed,
                    blocks,
                    columns,
                    layers,
                    0,
                    shade,
                    floorShade,
                    64,
                    -32,
                    expected);
            colorizer.colorChunk(
                    packed, blocks, columns, layers, 0, shade, floorShade, 64, -32, actual);
            assertArrayEquals(expected, actual, "Mismatch in mode " + mode);
        }
    }
}
