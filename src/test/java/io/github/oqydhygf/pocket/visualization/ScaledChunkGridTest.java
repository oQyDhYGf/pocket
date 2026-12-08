package io.github.oqydhygf.pocket.visualization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ScaledChunkGridTest {
    @Test
    void netherChunksSpan128OverworldBlocks() {
        var grid = ScaledChunkGrid.between(1, 8);
        assertEquals(128, grid.cellSize());
        assertEquals(0, grid.cell(127.9));
        assertEquals(1, grid.cell(128));
        assertEquals(-1, grid.cell(-0.1));
        assertEquals(384, grid.border(3));
    }

    @Test
    void overworldChunksSpanTwoNetherBlocks() {
        var grid = ScaledChunkGrid.between(8, 1);
        assertEquals(2, grid.cellSize());
        assertEquals(-3, grid.cell(-5));
    }

    @Test
    void rejectsInvalidScales() {
        assertThrows(IllegalArgumentException.class, () -> ScaledChunkGrid.between(0, 8));
    }
}
