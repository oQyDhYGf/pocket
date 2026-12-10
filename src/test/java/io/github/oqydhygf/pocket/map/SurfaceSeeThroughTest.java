package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Surfaces the map sees through (glass, panes, plants...) and the layers recorded under them. */
final class SurfaceSeeThroughTest {
    private static final int MIN_Y = -64;
    private static final int HEIGHT = 384;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * One sampled column at (0, 0) of a chunk built from {@code blocks} (y to state): its color,
     * height, surface block and layers (top first).
     */
    private record Column(int color, short height, int block, int word, int[] layers) {
        int layer(int k) {
            return SurfaceData.layerState(layers[k]);
        }

        int depth(int k) {
            return SurfaceData.layerDepth(layers[k]);
        }
    }

    private static Column sample(Map<Integer, BlockState> blocks) {
        int top = blocks.keySet().stream().mapToInt(Integer::intValue).max().orElse(MIN_Y - 1);
        SimpleBitStorage ws = new SimpleBitStorage(Mth.ceillog2(HEIGHT + 1), 256);
        ws.set(0, top - MIN_Y + 1);
        SurfaceData.BlockColorAt lookup =
                new SurfaceData.BlockColorAt() {
                    private BlockState at(int lx, int y, int lz) {
                        if (lx != 0 || lz != 0) return Blocks.AIR.defaultBlockState();
                        return blocks.getOrDefault(y, Blocks.AIR.defaultBlockState());
                    }

                    @Override
                    public int colorId(int lx, int y, int lz) {
                        return at(lx, y, lz)
                                .getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                                .id;
                    }

                    @Override
                    public int stateId(int lx, int y, int lz) {
                        return Block.getId(at(lx, y, lz));
                    }
                };
        byte[] colors = new byte[SurfaceData.COLUMNS];
        short[] heights = new short[SurfaceData.COLUMNS];
        int[] blockWords = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        int[] layers =
                SurfaceData.sampleFromStorage(
                        ws.getRaw(),
                        ws.getRaw(),
                        ws.getRaw(),
                        MIN_Y,
                        HEIGHT,
                        false,
                        HEIGHT,
                        lookup,
                        colors,
                        0,
                        heights,
                        0,
                        blockWords,
                        columns,
                        0);
        int count = SurfaceData.layerCount(columns[0]);
        assertEquals(count, layers.length, "Only column (0, 0) has anything under it");
        return new Column(
                (colors[0] & 0xFF) >> 2,
                heights[0],
                SurfaceData.blockState(blockWords[0]),
                columns[0],
                Arrays.copyOf(layers, count));
    }

    private static Map<Integer, BlockState> column(Object... yAndBlocks) {
        Map<Integer, BlockState> blocks = new HashMap<>();
        for (int i = 0; i < yAndBlocks.length; i += 2) {
            blocks.put((Integer) yAndBlocks[i], ((Block) yAndBlocks[i + 1]).defaultBlockState());
        }
        return blocks;
    }

    private static int id(Block block) {
        return Block.getId(block.defaultBlockState());
    }

    @Test
    void panesAndBarsAreTheSurfaceColoredByTheirFloor() {
        for (Block clear :
                new Block[] {
                    Blocks.GLASS_PANE,
                    Blocks.STAINED_GLASS_PANE.pick(DyeColor.RED),
                    Blocks.IRON_BARS,
                    Blocks.GLASS
                }) {
            Column c = sample(column(64, Blocks.GRASS_BLOCK, 65, clear));
            assertEquals(MapColor.GRASS.id, c.color(), clear + " shows its floor's color");
            assertEquals(65, c.height(), clear + " is the surface");
            assertEquals(id(clear), c.block(), clear + " is the surface block");
            assertEquals(1, c.layers().length);
            assertEquals(1, c.depth(0));
            assertEquals(id(Blocks.GRASS_BLOCK), c.layer(0));
        }
    }

    @Test
    void invisibleBlocksAreStillSkipped() {
        Column c = sample(column(64, Blocks.GRASS_BLOCK, 70, Blocks.BARRIER));
        assertEquals(MapColor.GRASS.id, c.color());
        assertEquals(64, c.height());
        assertEquals(id(Blocks.GRASS_BLOCK), c.block());
        assertEquals(0, c.layers().length, "Nothing is recorded under a full opaque block");
    }

    @Test
    void coloredSeeThroughBlocksRecordWhatIsUnderThem() {
        Column glass =
                sample(column(64, Blocks.SAND, 65, Blocks.STAINED_GLASS.pick(DyeColor.BLUE)));
        assertEquals(MapColor.COLOR_BLUE.id, glass.color());
        assertEquals(65, glass.height());
        assertEquals(id(Blocks.SAND), glass.layer(0));

        Column leaves =
                sample(column(60, Blocks.DIRT, 69, Blocks.OAK_LEAVES, 70, Blocks.OAK_LEAVES));
        assertEquals(70, leaves.height());
        assertEquals(1, leaves.layers().length, "The leaves under the top ones are one run");
        assertEquals(10, leaves.depth(0));
        assertEquals(id(Blocks.DIRT), leaves.layer(0));

        Column fence = sample(column(64, Blocks.STONE, 65, Blocks.OAK_FENCE));
        assertEquals(id(Blocks.OAK_FENCE), fence.block());
        assertEquals(id(Blocks.STONE), fence.layer(0));
    }

    @Test
    void theGroundIsRecordedHoweverFarDown() {
        // A glass floor high in the sky over the bottom of the world.
        Column c =
                sample(
                        column(
                                MIN_Y,
                                Blocks.BEDROCK,
                                MIN_Y + 1,
                                Blocks.DEEPSLATE,
                                250,
                                Blocks.STAINED_GLASS.pick(DyeColor.YELLOW)));
        assertEquals(MapColor.COLOR_YELLOW.id, c.color());
        assertEquals(250, c.height());
        assertEquals(1, c.layers().length);
        assertEquals(250 - (MIN_Y + 1), c.depth(0));
        assertEquals(id(Blocks.DEEPSLATE), c.layer(0));
    }

    @Test
    void everyLayerOfSeeThroughBlocksIsRecorded() {
        // Yellow glass over clear glass far over deepslate: the glass under the glass is seen, and
        // so is the deepslate under both.
        Column c =
                sample(
                        column(
                                0,
                                Blocks.DEEPSLATE,
                                100,
                                Blocks.GLASS,
                                200,
                                Blocks.STAINED_GLASS.pick(DyeColor.YELLOW)));
        assertEquals(200, c.height());
        assertEquals(id(Blocks.STAINED_GLASS.pick(DyeColor.YELLOW)), c.block());
        assertEquals(2, c.layers().length);
        assertEquals(id(Blocks.GLASS), c.layer(0));
        assertEquals(100, c.depth(0));
        assertEquals(id(Blocks.DEEPSLATE), c.layer(1));
        assertEquals(200, c.depth(1));
    }

    @Test
    void railsAndRedstoneUnderGlassAreRecorded() {
        Column rail = sample(column(64, Blocks.STONE, 65, Blocks.RAIL, 67, Blocks.GLASS));
        assertEquals(MapColor.STONE.id, rail.color(), "The classic color comes from below");
        assertEquals(id(Blocks.GLASS), rail.block());
        assertEquals(2, rail.layers().length);
        assertEquals(id(Blocks.RAIL), rail.layer(0));
        assertEquals(2, rail.depth(0));
        assertEquals(id(Blocks.STONE), rail.layer(1));

        Column wire =
                sample(
                        column(
                                64,
                                Blocks.GLASS,
                                65,
                                Blocks.REDSTONE_WIRE,
                                66,
                                Blocks.STAINED_GLASS.pick(DyeColor.ORANGE)));
        assertEquals(List.of(id(Blocks.REDSTONE_WIRE), id(Blocks.GLASS)), states(wire));
    }

    @Test
    void aRunOfOneBlockIsOneLayer() {
        // Stacked glass draws as one block, culling the faces between them; glass apart is two.
        Column stacked =
                sample(
                        column(
                                60,
                                Blocks.SAND,
                                64,
                                Blocks.GLASS,
                                65,
                                Blocks.GLASS,
                                66,
                                Blocks.GLASS));
        assertEquals(List.of(id(Blocks.SAND)), states(stacked));
        Column apart = sample(column(60, Blocks.SAND, 64, Blocks.GLASS, 66, Blocks.GLASS));
        assertEquals(List.of(id(Blocks.GLASS), id(Blocks.SAND)), states(apart));
        assertEquals(2, apart.depth(0));
    }

    @Test
    void blocksThatCoverTheirWholeBlockEndTheColumn() {
        for (Block cover :
                new Block[] {
                    Blocks.OAK_SLAB, Blocks.CARPET.pick(DyeColor.RED), Blocks.SNOW, Blocks.FARMLAND
                }) {
            Column c = sample(column(60, Blocks.STONE, 64, cover, 66, Blocks.GLASS));
            assertEquals(List.of(id(cover)), states(c), cover + " hides what is under it");
            assertTrue(SurfaceData.endsColumn(id(cover)));
        }
        for (Block open :
                new Block[] {
                    Blocks.GLASS,
                    Blocks.OAK_LEAVES,
                    Blocks.ICE,
                    Blocks.RAIL,
                    Blocks.OAK_TRAPDOOR,
                    Blocks.CHEST,
                    Blocks.WATER
                }) {
            assertFalse(SurfaceData.endsColumn(id(open)), open + " lets what is under it show");
        }
        assertTrue(SurfaceData.endsColumn(id(Blocks.LAVA)), "Lava hides what is under it");
    }

    @Test
    void atMostMaxLayersAreRecorded() {
        Map<Integer, BlockState> tower = column(0, Blocks.STONE);
        for (int k = 0; k <= SurfaceData.MAX_LAYERS + 2; k++) {
            tower.put(10 + 2 * k, Blocks.GLASS.defaultBlockState());
        }
        Column c = sample(tower);
        assertEquals(SurfaceData.MAX_LAYERS, c.layers().length);
        // The floors and stone under the last one kept are not known, but they are there: the
        // column must not look open to the void.
        assertTrue(SurfaceData.isUnknownBelow(c.word()), "More lies under the layers kept");

        // Floors over nothing at all: open to the void, however many there are. (Stained glass,
        // since plain glass with nothing under it has no map color to be recorded by.)
        Map<Integer, BlockState> floating = new HashMap<>();
        for (int k = 0; k <= SurfaceData.MAX_LAYERS; k++) {
            floating.put(10 + 2 * k, Blocks.STAINED_GLASS.pick(DyeColor.RED).defaultBlockState());
        }
        c = sample(floating);
        assertEquals(SurfaceData.MAX_LAYERS, c.layers().length);
        assertFalse(SurfaceData.isUnknownBelow(c.word()), "Only the void lies under them");

        // As many layers as are kept, the last on the stone: everything is known.
        Map<Integer, BlockState> exact = column(0, Blocks.STONE);
        for (int k = 1; k < SurfaceData.MAX_LAYERS; k++) {
            exact.put(10 + 2 * k, Blocks.GLASS.defaultBlockState());
        }
        exact.put(10 + 2 * SurfaceData.MAX_LAYERS, Blocks.GLASS.defaultBlockState());
        c = sample(exact);
        assertEquals(SurfaceData.MAX_LAYERS, c.layers().length);
        assertEquals(id(Blocks.STONE), c.layer(SurfaceData.MAX_LAYERS - 1));
        assertFalse(SurfaceData.isUnknownBelow(c.word()));
    }

    @Test
    void waterKeepsWhatIsUnderIt() {
        Column c =
                sample(
                        column(
                                59,
                                Blocks.SAND,
                                60,
                                Blocks.WATER,
                                61,
                                Blocks.WATER,
                                62,
                                Blocks.WATER));
        assertEquals(MapColor.WATER.id, c.color());
        assertEquals(62, c.height());
        assertEquals(List.of(id(Blocks.SAND)), states(c), "The water is one run");
        assertEquals(3, c.depth(0));
    }

    @Test
    void waterPlantsLieOverTheSeabedAndBubbleColumnsAreWater() {
        Map<Integer, BlockState> kelp = column(55, Blocks.SAND, 61, Blocks.KELP, 62, Blocks.WATER);
        for (int y = 56; y <= 60; y++) kelp.put(y, Blocks.KELP_PLANT.defaultBlockState());
        Column c = sample(kelp);
        assertEquals(MapColor.WATER.id, c.color());
        assertEquals(List.of(id(Blocks.KELP), id(Blocks.KELP_PLANT), id(Blocks.SAND)), states(c));
        assertEquals(List.of(1, 2, 7), depths(c));

        Map<Integer, BlockState> seagrass = column(55, Blocks.SAND, 56, Blocks.SEAGRASS);
        for (int y = 57; y <= 62; y++) seagrass.put(y, Blocks.WATER.defaultBlockState());
        c = sample(seagrass);
        assertEquals(List.of(id(Blocks.SEAGRASS), id(Blocks.SAND)), states(c));
        assertEquals(List.of(6, 7), depths(c));

        Map<Integer, BlockState> bubbles = column(55, Blocks.SOUL_SAND, 62, Blocks.WATER);
        for (int y = 56; y <= 61; y++) bubbles.put(y, Blocks.BUBBLE_COLUMN.defaultBlockState());
        c = sample(bubbles);
        assertEquals(List.of(id(Blocks.SOUL_SAND)), states(c));
        assertEquals(7, c.depth(0));
        assertTrue(SurfaceData.holdsWater(id(Blocks.BUBBLE_COLUMN)));
        assertTrue(SurfaceData.holdsWater(id(Blocks.KELP)));
        assertFalse(SurfaceData.holdsWater(id(Blocks.GLASS)));
    }

    @Test
    void tallPlantsStandOnTheGroundNotOnThemselves() {
        Map<Integer, BlockState> bush = column(64, Blocks.GRASS_BLOCK);
        bush.put(
                65,
                Blocks.ROSE_BUSH
                        .defaultBlockState()
                        .setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER));
        bush.put(
                66,
                Blocks.ROSE_BUSH
                        .defaultBlockState()
                        .setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
        Column c = sample(bush);
        assertEquals(66, c.height());
        assertEquals(List.of(id(Blocks.GRASS_BLOCK)), states(c), "Its lower half is its run");
        assertEquals(2, c.depth(0));

        int[] windows = windows(66, c.block(), c.layers());
        assertEquals(64, windows[0], "A rose bush shades as the ground it grows on");
        assertEquals(64, windows[1]);
    }

    private static List<Integer> states(Column c) {
        List<Integer> states = new ArrayList<>();
        for (int k = 0; k < c.layers().length; k++) states.add(c.layer(k));
        return states;
    }

    private static List<Integer> depths(Column c) {
        List<Integer> depths = new ArrayList<>();
        for (int k = 0; k < c.layers().length; k++) depths.add(c.depth(k));
        return depths;
    }

    /**
     * The relief windows of a chunk whose columns are all at {@code h} with surface {@code state}
     * and {@code layers} under them: the surface and floor heights of a column inside.
     */
    private static int[] windows(int h, int state, int... layers) {
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) h);
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(state, -1));
        int[] columns = new int[SurfaceData.COLUMNS];
        Arrays.fill(columns, SurfaceData.packColumn(layers.length, 0));
        int[] all = new int[SurfaceData.COLUMNS * layers.length];
        for (int i = 0; i < SurfaceData.COLUMNS; i++) {
            System.arraycopy(layers, 0, all, i * layers.length, layers.length);
        }
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        SurfaceData.copyIntoWindows(heights, 0, blocks, columns, 0, all, 0, 0, surface, floor);
        int inside = SurfaceData.WINDOW + 1;
        return new int[] {surface[inside], floor[inside]};
    }

    @Test
    void slightBlocksShadeAsTheGroundButBlocksDoNot() {
        for (Block slight :
                new Block[] {
                    Blocks.OAK_FENCE,
                    Blocks.GLASS_PANE,
                    Blocks.IRON_BARS,
                    Blocks.COBBLESTONE_WALL,
                    Blocks.LANTERN,
                    Blocks.CARPET.pick(DyeColor.WHITE)
                }) {
            assertTrue(SurfaceData.shadesAsGround(id(slight)), slight + " shades as its ground");
        }
        for (Block raised :
                new Block[] {
                    Blocks.STONE,
                    Blocks.GLASS,
                    Blocks.OAK_LEAVES,
                    Blocks.OAK_SLAB,
                    Blocks.OAK_STAIRS,
                    Blocks.CHEST
                }) {
            assertFalse(SurfaceData.shadesAsGround(id(raised)), raised + " shades as raised");
        }
    }

    @Test
    void aStraightWallShadesAsTheGround() {
        // Running north-south with no post, it is exactly 6/16 wide.
        BlockState wall =
                Blocks.COBBLESTONE_WALL
                        .defaultBlockState()
                        .setValue(WallBlock.UP, false)
                        .setValue(WallBlock.NORTH, WallSide.LOW)
                        .setValue(WallBlock.SOUTH, WallSide.LOW);
        assertTrue(SurfaceData.shadesAsGround(Block.getId(wall)));
    }

    @Test
    void glassShadesAsWhatLiesUnderIt() {
        // Stained glass two blocks over sand: no relief of its own.
        int[] windows =
                windows(
                        22,
                        id(Blocks.STAINED_GLASS.pick(DyeColor.RED)),
                        SurfaceData.packLayer(2, id(Blocks.SAND)));
        assertEquals(20, windows[0]);
        assertEquals(20, windows[1]);
        // Over more glass, it shades as the ground under both.
        windows =
                windows(
                        90,
                        id(Blocks.GLASS),
                        SurfaceData.packLayer(10, id(Blocks.GLASS)),
                        SurfaceData.packLayer(30, id(Blocks.SAND)));
        assertEquals(60, windows[0]);
        assertEquals(60, windows[1]);
        assertTrue(SurfaceData.isGlassy(id(Blocks.ICE)));
        assertFalse(SurfaceData.isGlassy(id(Blocks.PACKED_ICE)));
        assertTrue(SurfaceData.isGlassy(id(Blocks.GLASS)));
        assertTrue(SurfaceData.isGlassy(id(Blocks.GLASS_PANE)));
        assertTrue(SurfaceData.isGlassy(id(Blocks.STAINED_GLASS_PANE.pick(DyeColor.RED))));
        assertFalse(SurfaceData.isGlassy(id(Blocks.IRON_BARS)));
    }

    @Test
    void glassShadesAsALevelPane() {
        // A glass roof at 70 over ground with a pit and a mound: the ground keeps its relief, but
        // the roof over it is as bright as level ground everywhere.
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 64);
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        List<Integer> layers = new ArrayList<>();
        int glass = SurfaceData.packBlock(id(Blocks.GLASS), -1);
        for (int z = 4; z <= 11; z++) {
            for (int x = 4; x <= 11; x++) {
                int i = (z << 4) | x;
                heights[i] = 70;
                blocks[i] = glass;
                int ground = x == 6 && z == 6 ? 63 : x == 9 && z == 9 ? 65 : 64;
                columns[i] = SurfaceData.packColumn(1, 0);
                layers.add(SurfaceData.packLayer(70 - ground, id(Blocks.GRASS_BLOCK)));
            }
        }
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        SurfaceData.copyIntoWindows(
                heights,
                0,
                blocks,
                columns,
                0,
                layers.stream().mapToInt(Integer::intValue).toArray(),
                0,
                0,
                surface,
                floor);
        int[] shade = new int[SurfaceData.COLUMNS];
        int[] corners = new int[SurfaceData.COLUMNS * 4];
        SurfaceData.relief(surface, shade);
        SurfaceData.reliefCorners(surface, corners);
        int pitEdge = (6 << 4) | 7;
        int plain = (4 << 4) | 11;
        assertNotEquals(shade[plain], shade[pitEdge], "Without leveling, glass follows");
        SurfaceData.levelGlass(surface, blocks, 0, shade, corners);
        int level = shade[plain];
        for (int z = 4; z <= 11; z++) {
            for (int x = 4; x <= 11; x++) {
                int i = (z << 4) | x;
                assertEquals(level, shade[i], "Roof at " + x + ", " + z);
                for (int k = 0; k < 4; k++) assertEquals(level, corners[i * 4 + k]);
            }
        }
        int[] ground = new int[SurfaceData.COLUMNS];
        SurfaceData.relief(floor, ground);
        assertNotEquals(ground[plain], ground[pitEdge], "The ground keeps its relief");
        assertEquals(SurfaceData.FLAT_SHADE, shade[0], "The ground around is left as it is");
    }

    @Test
    void layerDepthsCountFromTheSurfaceBlock() {
        // A torch stands on its ground (shaded at 64), one block under it.
        int[] windows =
                windows(65, id(Blocks.TORCH), SurfaceData.packLayer(1, id(Blocks.GRASS_BLOCK)));
        assertEquals(64, windows[0]);
        assertEquals(64, windows[1]);
    }

    @Test
    void whatStandsOnWaterShadesAtTheWaterNotTheSeabed() {
        // A lily pad on a pond five blocks deep: level with the water around it, not a pit.
        int[] pad =
                windows(
                        64,
                        id(Blocks.LILY_PAD),
                        SurfaceData.packLayer(1, id(Blocks.WATER)),
                        SurfaceData.packLayer(6, id(Blocks.SAND)));
        assertEquals(63, pad[0]);
        assertEquals(58, pad[1], "What is under the water still shades as the seabed");
        // So does ice over a lake.
        int[] ice =
                windows(
                        64,
                        id(Blocks.ICE),
                        SurfaceData.packLayer(1, id(Blocks.WATER)),
                        SurfaceData.packLayer(6, id(Blocks.SAND)));
        assertEquals(63, ice[0]);
        // A flower on the grass, and a torch on a rail on stone.
        assertEquals(
                63,
                windows(64, id(Blocks.POPPY), SurfaceData.packLayer(1, id(Blocks.GRASS_BLOCK)))[0]);
        assertEquals(
                62,
                windows(
                        64,
                        id(Blocks.TORCH),
                        SurfaceData.packLayer(1, id(Blocks.RAIL)),
                        SurfaceData.packLayer(2, id(Blocks.STONE)))[0]);
    }

    @Test
    void theSeabedShadesAtItsHeight() {
        // Water at 64: sand four blocks down, under kelp from three blocks down.
        int water = id(Blocks.WATER);
        int[] windows = windows(64, water, SurfaceData.packLayer(4, id(Blocks.SAND)));
        assertEquals(64, windows[0]);
        assertEquals(60, windows[1], "Sand lies four blocks down");
        windows =
                windows(
                        64,
                        water,
                        SurfaceData.packLayer(3, id(Blocks.KELP)),
                        SurfaceData.packLayer(4, id(Blocks.KELP_PLANT)),
                        SurfaceData.packLayer(9, id(Blocks.SAND)));
        assertEquals(55, windows[1], "Kelp shades as the seabed under it");
    }

    @Test
    void classicMapShadesAClearSurfaceLikeItsFloor() {
        byte[] packed = new byte[SurfaceData.COLUMNS];
        Arrays.fill(packed, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] columns = new int[SurfaceData.COLUMNS];
        int grassUnder = SurfaceData.packLayer(1, id(Blocks.GRASS_BLOCK));
        blocks[0] = SurfaceData.packBlock(id(Blocks.GLASS), -1);
        columns[0] = SurfaceData.packColumn(1, 0);
        blocks[1] = SurfaceData.packBlock(id(Blocks.OAK_FENCE), -1);
        columns[1] = SurfaceData.packColumn(1, 0);
        int[] layers = {grassUnder, grassUnder};
        int[] shade = new int[SurfaceData.COLUMNS];
        int[] floorShade = new int[SurfaceData.COLUMNS];
        Arrays.fill(shade, 255);
        Arrays.fill(floorShade, 100);
        int[] out = new int[SurfaceData.COLUMNS];
        SurfaceData.MAP_COLORS.colorChunk(
                packed, blocks, columns, layers, 0, shade, floorShade, 0, 0, out);
        int grass = SurfaceData.baseArgb(packed[0]);
        assertEquals(SurfaceData.multiply(grass, 100), out[0], "Glass shades like its floor");
        assertEquals(SurfaceData.multiply(grass, 255), out[1], "A fence shades as itself");
    }
}
