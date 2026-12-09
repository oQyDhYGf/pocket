package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.HashMap;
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

/** Surfaces the map sees through (glass, panes, plants...) and the floors recorded under them. */
final class SurfaceSeeThroughTest {
    private static final int MIN_Y = -64;
    private static final int HEIGHT = 384;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** One sampled column at (0, 0) of a chunk built from {@code blocks} (y to state). */
    private record Column(int color, short height, int block, int floor) {}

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
        int[] floors = new int[SurfaceData.COLUMNS];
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
                floors,
                0);
        return new Column(
                (colors[0] & 0xFF) >> 2,
                heights[0],
                SurfaceData.blockState(blockWords[0]),
                floors[0]);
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
            assertEquals(1, SurfaceData.floorDepth(c.floor()));
            assertEquals(id(Blocks.GRASS_BLOCK), SurfaceData.floorState(c.floor()));
        }
    }

    @Test
    void invisibleBlocksAreStillSkipped() {
        Column c = sample(column(64, Blocks.GRASS_BLOCK, 70, Blocks.BARRIER));
        assertEquals(MapColor.GRASS.id, c.color());
        assertEquals(64, c.height());
        assertEquals(id(Blocks.GRASS_BLOCK), c.block());
        assertEquals(0, c.floor(), "A full opaque block has no floor");
    }

    @Test
    void coloredSeeThroughBlocksRecordTheirFloor() {
        Column glass =
                sample(column(64, Blocks.SAND, 65, Blocks.STAINED_GLASS.pick(DyeColor.BLUE)));
        assertEquals(MapColor.COLOR_BLUE.id, glass.color());
        assertEquals(65, glass.height());
        assertEquals(id(Blocks.SAND), SurfaceData.floorState(glass.floor()));

        Column leaves =
                sample(column(60, Blocks.DIRT, 69, Blocks.OAK_LEAVES, 70, Blocks.OAK_LEAVES));
        assertEquals(70, leaves.height());
        assertEquals(1, SurfaceData.floorDepth(leaves.floor()));
        assertEquals(
                Block.getId(Blocks.OAK_LEAVES.defaultBlockState()),
                SurfaceData.floorState(leaves.floor()));

        Column fence = sample(column(64, Blocks.STONE, 65, Blocks.OAK_FENCE));
        assertEquals(id(Blocks.OAK_FENCE), fence.block());
        assertEquals(id(Blocks.STONE), SurfaceData.floorState(fence.floor()));
    }

    @Test
    void aFloorTooFarDownIsNotRecorded() {
        Column c = sample(column(64, Blocks.GRASS_BLOCK, 64 + 100, Blocks.GLASS));
        assertEquals(MapColor.GRASS.id, c.color(), "The classic color still comes from below");
        assertEquals(164, c.height());
        assertEquals(id(Blocks.GLASS), c.block());
        assertEquals(0, c.floor());
    }

    @Test
    void waterKeepsItsFloor() {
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
        assertEquals(3, SurfaceData.floorDepth(c.floor()));
        assertEquals(id(Blocks.SAND), SurfaceData.floorState(c.floor()));
    }

    @Test
    void waterPlantsAreTheFloorButBubbleColumnsAreNot() {
        Map<Integer, BlockState> kelp = column(55, Blocks.SAND, 61, Blocks.KELP, 62, Blocks.WATER);
        for (int y = 56; y <= 60; y++) kelp.put(y, Blocks.KELP_PLANT.defaultBlockState());
        Column c = sample(kelp);
        assertEquals(MapColor.WATER.id, c.color());
        assertEquals(1, SurfaceData.floorDepth(c.floor()));
        assertEquals(id(Blocks.KELP), SurfaceData.floorState(c.floor()));

        Map<Integer, BlockState> seagrass = column(55, Blocks.SAND, 56, Blocks.SEAGRASS);
        for (int y = 57; y <= 62; y++) seagrass.put(y, Blocks.WATER.defaultBlockState());
        c = sample(seagrass);
        assertEquals(6, SurfaceData.floorDepth(c.floor()));
        assertEquals(id(Blocks.SEAGRASS), SurfaceData.floorState(c.floor()));

        Map<Integer, BlockState> bubbles = column(55, Blocks.SOUL_SAND, 62, Blocks.WATER);
        for (int y = 56; y <= 61; y++) bubbles.put(y, Blocks.BUBBLE_COLUMN.defaultBlockState());
        c = sample(bubbles);
        assertEquals(7, SurfaceData.floorDepth(c.floor()));
        assertEquals(id(Blocks.SOUL_SAND), SurfaceData.floorState(c.floor()));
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
        assertEquals(2, SurfaceData.floorDepth(c.floor()));
        assertEquals(id(Blocks.GRASS_BLOCK), SurfaceData.floorState(c.floor()));

        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 66);
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(c.block(), -1));
        Arrays.fill(floors, c.floor());
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        SurfaceData.copyIntoWindows(heights, 0, blocks, floors, 0, 0, 0, surface, floor);
        int inside = SurfaceData.WINDOW + 1;
        assertEquals(64, surface[inside], "A rose bush shades as the ground it grows on");
        assertEquals(64, floor[inside]);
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
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 20);
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        heights[0] = 22;
        blocks[0] = SurfaceData.packBlock(id(Blocks.STAINED_GLASS.pick(DyeColor.RED)), -1);
        floors[0] = SurfaceData.packFloor(2, id(Blocks.SAND));
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        SurfaceData.copyIntoWindows(heights, 0, blocks, floors, 0, 0, 0, surface, floor);
        int inside = SurfaceData.WINDOW + 1;
        assertEquals(20, surface[inside]);
        assertEquals(20, floor[inside]);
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
        int[] floors = new int[SurfaceData.COLUMNS];
        int glass = SurfaceData.packBlock(id(Blocks.GLASS), -1);
        for (int z = 4; z <= 11; z++) {
            for (int x = 4; x <= 11; x++) {
                int i = (z << 4) | x;
                heights[i] = 70;
                blocks[i] = glass;
                int ground = x == 6 && z == 6 ? 63 : x == 9 && z == 9 ? 65 : 64;
                floors[i] = SurfaceData.packFloor(70 - ground, id(Blocks.GRASS_BLOCK));
            }
        }
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        Arrays.fill(surface, SurfaceData.NO_HEIGHT);
        Arrays.fill(floor, SurfaceData.NO_HEIGHT);
        SurfaceData.copyIntoWindows(heights, 0, blocks, floors, 0, 0, 0, surface, floor);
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
    void floorHeightsCountFromTheSurfaceBlock() {
        // A torch stands on its ground (shaded at 64), and its floor lies one block under it.
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 65);
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(id(Blocks.TORCH), -1));
        Arrays.fill(floors, SurfaceData.packFloor(1, id(Blocks.GRASS_BLOCK)));
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        SurfaceData.copyIntoWindows(heights, 0, blocks, floors, 0, 0, 0, surface, floor);
        int inside = SurfaceData.WINDOW + 1;
        assertEquals(64, surface[inside]);
        assertEquals(64, floor[inside]);
    }

    @Test
    void seabedFloorsShadeAtTheirGround() {
        // Water at 64: sand four blocks down, a sea pickle two down (standing on the block under
        // it), and kelp three down (somewhere above an unseen seabed).
        short[] heights = new short[SurfaceData.COLUMNS];
        Arrays.fill(heights, (short) 64);
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(id(Blocks.WATER), -1));
        Arrays.fill(floors, SurfaceData.packFloor(4, id(Blocks.SAND)));
        floors[1] = SurfaceData.packFloor(2, id(Blocks.SEA_PICKLE));
        floors[2] = SurfaceData.packFloor(3, id(Blocks.KELP));
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        SurfaceData.copyIntoWindows(heights, 0, blocks, floors, 0, 0, 0, surface, floor);
        int inside = SurfaceData.WINDOW + 1;
        assertEquals(64, surface[inside]);
        assertEquals(60, floor[inside], "Sand lies four blocks down");
        assertEquals(61, floor[inside + 1], "A sea pickle shades as the block under it");
        assertEquals(SurfaceData.NO_HEIGHT, floor[inside + 2], "Kelp shades as the seabed around");
    }

    @Test
    void classicMapShadesAClearSurfaceLikeItsFloor() {
        byte[] packed = new byte[SurfaceData.COLUMNS];
        Arrays.fill(packed, MapColor.GRASS.getPackedId(MapColor.Brightness.NORMAL));
        int[] blocks = new int[SurfaceData.COLUMNS];
        int[] floors = new int[SurfaceData.COLUMNS];
        blocks[0] = SurfaceData.packBlock(id(Blocks.GLASS), -1);
        floors[0] = SurfaceData.packFloor(1, id(Blocks.GRASS_BLOCK));
        blocks[1] = SurfaceData.packBlock(id(Blocks.OAK_FENCE), -1);
        floors[1] = SurfaceData.packFloor(1, id(Blocks.GRASS_BLOCK));
        int[] shade = new int[SurfaceData.COLUMNS];
        int[] floorShade = new int[SurfaceData.COLUMNS];
        Arrays.fill(shade, 255);
        Arrays.fill(floorShade, 100);
        int[] out = new int[SurfaceData.COLUMNS];
        SurfaceData.MAP_COLORS.colorChunk(packed, blocks, floors, 0, shade, floorShade, 0, 0, out);
        int grass = SurfaceData.baseArgb(packed[0]);
        assertEquals(SurfaceData.multiply(grass, 100), out[0], "Glass shades like its floor");
        assertEquals(SurfaceData.multiply(grass, 255), out[1], "A fence shades as itself");
    }
}
