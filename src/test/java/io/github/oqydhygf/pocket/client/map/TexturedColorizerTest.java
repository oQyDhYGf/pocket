package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.fail;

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
    private static Block[] tinted;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        tinted = tinted();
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
            } else if (Arrays.asList(tinted).contains(block)) {
                topTintIndex[id] = 0;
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

    /** Colors a chunk from {@link TexturedColorizer#resolve}'s steps, as the detail layer does. */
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

    /** Blocks the synthetic appearance tints by biome, more than the per-chunk tint caches hold. */
    private static Block[] tinted() {
        return new Block[] {
            Blocks.DIRT,
            Blocks.COBBLESTONE,
            Blocks.OAK_PLANKS,
            Blocks.SPRUCE_PLANKS,
            Blocks.BIRCH_PLANKS,
            Blocks.BRICKS,
            Blocks.BOOKSHELF,
            Blocks.OBSIDIAN,
            Blocks.NETHERRACK,
            Blocks.END_STONE,
            Blocks.CLAY,
            Blocks.GRAVEL,
            Blocks.BEDROCK,
            Blocks.SANDSTONE,
            Blocks.DIORITE,
            Blocks.GRANITE,
            Blocks.ANDESITE,
            Blocks.DEEPSLATE,
            Blocks.TUFF,
            Blocks.CALCITE,
            Blocks.PODZOL,
            Blocks.COARSE_DIRT
        };
    }

    private static int id(Block block) {
        return Block.getId(block.defaultBlockState());
    }

    /** One chunk of columns, with its shading. */
    private static final class Chunk {
        final byte[] packed = new byte[SurfaceData.COLUMNS];
        final int[] blocks = new int[SurfaceData.COLUMNS];
        final int[] columns = new int[SurfaceData.COLUMNS];
        final int[] shade = new int[SurfaceData.COLUMNS];
        final int[] floorShade = new int[SurfaceData.COLUMNS];
        int[] layers = new int[0];
    }

    private static final int BIOME_LAYOUTS = 9;

    private static int biomeAt(int layout, int lx, int lz, Random rng) {
        return switch (layout) {
            case 0 -> 3; // one biome
            case 1 -> lx < 8 ? 1 : 2; // two halves
            case 2 -> (lx / 4) + (lz / 4) * 4; // sixteen biomes on the game's 4×4 grid
            case 3 -> rng.nextInt(4) == 0 ? -1 : 5; // one biome with unknown columns
            case 4 -> lx < 5 ? -1 : (lz < 8 ? 2 : 7); // two biomes beside unknown columns
            case 5 -> -1; // none known
            case 6 -> lx + lz < 15 ? 4 : 9; // a diagonal border
            case 7 -> lx == 9 && lz == 6 ? 8 : 2; // a single column of another biome
            default -> rng.nextInt(6) == 0 ? -1 : rng.nextInt(40); // noise
        };
    }

    /**
     * A chunk of every kind of column: bare blocks, water over a bed, kelp and nothing, glass,
     * leaves and plants over ground, water and the void, and (when {@code wild}) any states in any
     * order. {@code wide} draws surfaces from all the {@link #tinted()} blocks too.
     */
    private static Chunk randomChunk(Random rng, int layout, boolean wide, boolean wild) {
        int grass = id(Blocks.GRASS_BLOCK);
        int sand = id(Blocks.SAND);
        int water = id(Blocks.WATER);
        int kelp = id(Blocks.KELP);
        int glass = id(Blocks.GLASS);
        int leaves = id(Blocks.OAK_LEAVES);
        int snow = id(Blocks.SNOW);
        int[] opaque = {
            grass, id(Blocks.STONE), sand, id(Blocks.SPRUCE_LEAVES), id(Blocks.FARMLAND)
        };
        int[] over = {
            glass,
            leaves,
            id(Blocks.POPPY),
            id(Blocks.SHORT_GRASS),
            id(Blocks.WHEAT),
            id(Blocks.FERN),
            id(Blocks.BIRCH_LEAVES),
            id(Blocks.DANDELION)
        };
        int[] any = new int[opaque.length + over.length + tinted.length + 4];
        int count = 0;
        for (int state : opaque) any[count++] = state;
        for (int state : over) any[count++] = state;
        for (Block block : tinted) any[count++] = id(block);
        any[count++] = water;
        any[count++] = kelp;
        any[count++] = snow;
        any[count] = 0;

        Chunk chunk = new Chunk();
        int[] layerBuf = new int[SurfaceData.MAX_CHUNK_LAYERS];
        int layerAt = 0;
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            chunk.shade[i] = 128 + rng.nextInt(128);
            chunk.floorShade[i] = 128 + rng.nextInt(128);
            int biome = biomeAt(layout, i & 15, i >>> 4, rng);
            int roll = rng.nextInt(100);
            if (roll < 4) continue; // never sampled
            chunk.packed[i] = (byte) ((1 + rng.nextInt(40)) << 2);
            int surface;
            int layers = 0;
            if (wild) {
                surface = any[rng.nextInt(any.length)];
                layers =
                        rng.nextInt(3) == 0
                                ? rng.nextInt(SurfaceData.MAX_LAYERS + 1)
                                : rng.nextInt(2);
                int depth = 0;
                for (int k = 0; k < layers; k++) {
                    depth += 1 + rng.nextInt(5);
                    layerBuf[layerAt++] =
                            SurfaceData.packLayer(depth, any[rng.nextInt(any.length)]);
                }
            } else if (roll < 8) {
                surface = 0; // a column whose block is unknown: the classic color
            } else if (roll < 40) {
                surface = opaque[rng.nextInt(opaque.length)];
                if (wide && rng.nextBoolean()) surface = id(tinted[rng.nextInt(tinted.length)]);
                // A canopy or a built block may have layers recorded under it all the same.
                if (rng.nextInt(6) == 0) {
                    layerBuf[layerAt++] = SurfaceData.packLayer(3, grass);
                    layers = 1;
                }
            } else if (roll < 65) {
                surface = water;
                switch (rng.nextInt(5)) {
                    case 0 -> {
                        layerBuf[layerAt++] = SurfaceData.packLayer(1 + rng.nextInt(70), sand);
                        layers = 1;
                    }
                    case 1 -> {
                        layerBuf[layerAt++] = SurfaceData.packLayer(2, kelp);
                        layerBuf[layerAt++] = SurfaceData.packLayer(6, sand);
                        layers = 2;
                    }
                    case 2 -> {
                        // A bed without a hitbox, which only mods put under water.
                        layerBuf[layerAt++] = SurfaceData.packLayer(3, snow);
                        layers = 1;
                    }
                    case 3 -> {
                        // Glass under water does not end the column.
                        layerBuf[layerAt++] = SurfaceData.packLayer(2, glass);
                        layers = 1;
                    }
                    default -> {
                        // Water as deep as was recorded.
                    }
                }
            } else {
                surface = over[rng.nextInt(over.length)];
                switch (rng.nextInt(4)) {
                    case 0 -> {
                        int ground = wide ? id(tinted[rng.nextInt(tinted.length)]) : grass;
                        layerBuf[layerAt++] = SurfaceData.packLayer(1, ground);
                        layers = 1;
                    }
                    case 1 -> {
                        layerBuf[layerAt++] = SurfaceData.packLayer(1, water);
                        layerBuf[layerAt++] = SurfaceData.packLayer(5, sand);
                        layers = 2;
                    }
                    case 2 -> {
                        layerBuf[layerAt++] = SurfaceData.packLayer(2, glass);
                        layerBuf[layerAt++] = SurfaceData.packLayer(3, leaves);
                        layerBuf[layerAt++] = SurfaceData.packLayer(9, grass);
                        layers = 3;
                    }
                    default -> {
                        // Over the void, or over what was not recorded.
                    }
                }
            }
            chunk.blocks[i] = SurfaceData.packBlock(surface, biome);
            int column = SurfaceData.packColumn(layers, rng.nextInt(16));
            chunk.columns[i] = rng.nextInt(5) == 0 ? SurfaceData.withUnknownBelow(column) : column;
        }
        chunk.layers = Arrays.copyOf(layerBuf, layerAt);
        return chunk;
    }

    private static void assertSameColors(int[] expected, int[] actual, Chunk chunk, String what) {
        for (int i = 0; i < expected.length; i++) {
            if (expected[i] == actual[i]) continue;
            fail(
                    String.format(
                            "%s: column %d (%s, %d layers, biome %d) is %08x, not %08x",
                            what,
                            i,
                            Block.stateById(SurfaceData.blockState(chunk.blocks[i])),
                            SurfaceData.layerCount(chunk.columns[i]),
                            SurfaceData.blockBiome(chunk.blocks[i]),
                            actual[i],
                            expected[i]));
        }
    }

    @Test
    void chunksColorAsTheyDoColumnByColumn() {
        Random rng = new Random(42);
        int[] expected = new int[SurfaceData.COLUMNS];
        int[] actual = new int[SurfaceData.COLUMNS];
        for (int round = 0; round < 40; round++) {
            for (int layout = 0; layout < BIOME_LAYOUTS; layout++) {
                boolean wide = round % 2 == 1;
                boolean wild = round % 4 >= 2;
                Chunk c = randomChunk(rng, layout, wide, wild);
                int originX = (rng.nextInt(200) - 100) << 4;
                int originZ = (rng.nextInt(200) - 100) << 4;
                String what = "round " + round + ", biome layout " + layout;
                ColorizerReference.colorChunk(
                        appearance,
                        c.packed,
                        c.blocks,
                        c.columns,
                        c.layers,
                        0,
                        c.shade,
                        c.floorShade,
                        originX,
                        originZ,
                        expected);
                // Twice, so that what a chunk leaves in the thread's caches cannot leak into
                // the next one.
                for (int pass = 0; pass < 2; pass++) {
                    colorizer.colorChunk(
                            c.packed,
                            c.blocks,
                            c.columns,
                            c.layers,
                            0,
                            c.shade,
                            c.floorShade,
                            originX,
                            originZ,
                            actual);
                    assertSameColors(expected, actual, c, what + ", colorChunk");
                    colorViaResolve(
                            colorizer,
                            c.packed,
                            c.blocks,
                            c.columns,
                            c.layers,
                            0,
                            c.shade,
                            c.floorShade,
                            originX,
                            originZ,
                            actual);
                    assertSameColors(expected, actual, c, what + ", resolve");
                }
            }
        }
    }
}
