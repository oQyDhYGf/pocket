package io.github.oqydhygf.pocket.client.map;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class MapChunkSelectionTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";

    @Test
    void selectsAndDeselectsChunksPerDimension() {
        MapChunkSelection selection = new MapChunkSelection();
        assertTrue(selection.set(OVERWORLD, 3, -4, true));
        assertFalse(selection.set(OVERWORLD, 3, -4, true), "already selected");
        assertTrue(selection.contains(OVERWORLD, 3, -4));
        assertFalse(selection.contains(NETHER, 3, -4), "each dimension has its own");
        assertEquals(1, selection.count(OVERWORLD));
        assertTrue(selection.set(OVERWORLD, 3, -4, false));
        assertFalse(selection.set(OVERWORLD, 3, -4, false), "already deselected");
        assertEquals(0, selection.count(OVERWORLD));
        assertTrue(selection.chunks(OVERWORLD).isEmpty());
    }

    @Test
    void aDragLeavesNoGapsEvenAcrossItsCorners() {
        MapChunkSelection selection = new MapChunkSelection();
        selection.setLine(OVERWORLD, 0, 0, 5, 2, true);
        // Both ends, and a chain from one to the other where each chunk shares a side with the
        // next.
        assertTrue(selection.contains(OVERWORLD, 0, 0));
        assertTrue(selection.contains(OVERWORLD, 5, 2));
        assertEquals(5 + 2 + 1, selection.count(OVERWORLD));
        int x = 0;
        int z = 0;
        while (x != 5 || z != 2) {
            if (selection.contains(OVERWORLD, x + 1, z)) x++;
            else if (selection.contains(OVERWORLD, x, z + 1)) z++;
            else fail("No selected neighbor after " + x + ", " + z);
        }
    }

    @Test
    void aLineBackwardsOrInPlaceWorksToo() {
        MapChunkSelection selection = new MapChunkSelection();
        selection.setLine(OVERWORLD, 2, 2, 2, 2, true);
        assertEquals(1, selection.count(OVERWORLD));
        selection.setLine(NETHER, 4, 1, -3, -2, true);
        assertTrue(selection.contains(NETHER, 4, 1));
        assertTrue(selection.contains(NETHER, -3, -2));
        assertEquals(7 + 3 + 1, selection.count(NETHER));
        // Deselecting along the same drag takes them all off again.
        selection.setLine(NETHER, 4, 1, -3, -2, false);
        assertEquals(0, selection.count(NETHER));
    }

    @Test
    void clearingTakesADimensionOrEverything() {
        MapChunkSelection selection = new MapChunkSelection();
        selection.set(OVERWORLD, 0, 0, true);
        selection.set(NETHER, 0, 0, true);
        selection.clear(OVERWORLD);
        assertEquals(0, selection.count(OVERWORLD));
        assertEquals(1, selection.count(NETHER));
        selection.clearAll();
        assertEquals(0, selection.count(NETHER));
    }

    @Test
    void anExtentSpansTheSelectedChunksFromCornerToCorner() {
        MapChunkSelection selection = new MapChunkSelection();
        assertNull(selection.extent(OVERWORLD), "Nothing selected, nothing spanned");
        selection.set(OVERWORLD, -1, -1, true);
        selection.set(OVERWORLD, 2, 3, true);
        MapChunkSelection.Extent extent = selection.extent(OVERWORLD);
        assertEquals(new MapChunkSelection.Extent(2, -16, -16, 47, 63), extent);
        assertEquals(512, extent.blocks(), "Two chunks of 16 by 16 blocks");
        assertEquals("-16 -64 -16 47 319 63", extent.box(-64, 319));

        // A change is taken into account at once.
        selection.set(OVERWORLD, 2, 3, false);
        assertEquals(
                new MapChunkSelection.Extent(1, -16, -16, -1, -1), selection.extent(OVERWORLD));
        selection.setLine(OVERWORLD, -1, -1, -1, 4, true);
        assertEquals(
                new MapChunkSelection.Extent(6, -16, -16, -1, 79), selection.extent(OVERWORLD));
        selection.clear(OVERWORLD);
        assertNull(selection.extent(OVERWORLD));
        assertNull(selection.extent(NETHER));
    }
}
