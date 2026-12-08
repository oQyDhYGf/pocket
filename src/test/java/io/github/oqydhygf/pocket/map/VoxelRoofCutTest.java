package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The 3D caverns view's per-column roof cut in a Nether-like chunk (Y 0 to 255, roof at 127). */
final class VoxelRoofCutTest {
    private static final int ROOF_TOP = 127;
    private static int rack;
    private static int glass;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        rack = Block.getId(Blocks.NETHERRACK.defaultBlockState());
        glass = Block.getId(Blocks.GLASS.defaultBlockState());
    }

    private static VoxelChunkData chunk(int[][] columns) {
        int[][] states = new int[16][VoxelChunkData.SECTION_BLOCKS];
        for (int column = 0; column < columns.length; column++) {
            int[] spans = columns[column];
            // Pairs of (from, to) netherrack spans, plus single glass blocks as negative Ys.
            for (int i = 0; i < spans.length; i++) {
                if (spans[i] < 0) {
                    int y = -spans[i];
                    states[y >> 4][((y & 15) << 8) | column] = glass;
                    continue;
                }
                for (int y = spans[i]; y <= spans[i + 1]; y++) {
                    states[y >> 4][((y & 15) << 8) | column] = rack;
                }
                i++;
            }
        }
        VoxelChunkData.Section[] sections = new VoxelChunkData.Section[16];
        for (int sy = 0; sy < 16; sy++) {
            boolean any = false;
            for (int state : states[sy]) any |= state != 0;
            if (any) sections[sy] = VoxelChunkData.packSection(sy, states[sy], null);
        }
        return new VoxelChunkData(0, 16, sections);
    }

    @Test
    void caveTopIsTheFloorUnderTheFirstOpeningBelowTheRoof() {
        VoxelChunkData data =
                chunk(
                        new int[][] {
                            {0, 39, 100, 127}, // a cavern from 40 to 99
                            {0, 127}, // solid all the way down
                            {120, 127}, // open all the way down below the roof
                            {0, 59, -105, 106, 127}, // glass shows through like air
                            {0, 20, 60, 70, 100, 127, 140, 141}, // two caverns, a build on top
                        });
        assertEquals(39, data.caveTop(0, 0, ROOF_TOP));
        assertEquals(Integer.MAX_VALUE, data.caveTop(1, 0, ROOF_TOP));
        assertEquals(-1, data.caveTop(2, 0, ROOF_TOP));
        assertEquals(59, data.caveTop(3, 0, ROOF_TOP));
        assertEquals(70, data.caveTop(4, 0, ROOF_TOP));
    }

    @Test
    void withoutRoofClearsEachColumnAboveItsCavernFloor() {
        VoxelChunkData data =
                chunk(
                        new int[][] {
                            {0, 39, 100, 127},
                            {0, 127},
                            {120, 127},
                            {0, 20, 60, 70, 100, 127, 140, 141}
                        });
        VoxelChunkData cut = data.withoutRoof(ROOF_TOP);

        assertEquals(rack, cut.stateAt(0, 39, 0));
        assertEquals(0, cut.stateAt(0, 100, 0));
        assertEquals(0, cut.stateAt(0, 127, 0));
        // Nothing to cut into: the solid column keeps its roof.
        assertEquals(rack, cut.stateAt(1, 127, 0));
        // No floor at all: the whole column goes.
        assertEquals(0, cut.stateAt(2, 120, 0));
        assertEquals(rack, cut.stateAt(3, 70, 0));
        assertEquals(0, cut.stateAt(3, 100, 0));
        assertEquals(0, cut.stateAt(3, 141, 0));
        // Untouched columns, and the original data, stay as they were.
        assertEquals(0, cut.stateAt(5, 50, 0));
        assertEquals(rack, data.stateAt(0, 127, 0));
        assertEquals(rack, data.stateAt(3, 141, 0));
        // Sections left with nothing in them are dropped.
        assertTrue(cut.nonEmptySectionCount() < data.nonEmptySectionCount());
    }
}
