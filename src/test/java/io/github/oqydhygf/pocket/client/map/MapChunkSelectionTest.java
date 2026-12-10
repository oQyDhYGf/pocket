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
    void anAreaSpansFromCornerToCornerAndReplacesTheSelection() {
        MapChunkSelection selection = new MapChunkSelection();
        selection.set(OVERWORLD, 20, 20, true);
        selection.set(NETHER, 20, 20, true);
        selection.selectArea(OVERWORLD, 4, 1, -3, -2);
        assertEquals(8 * 4, selection.count(OVERWORLD));
        assertTrue(selection.contains(OVERWORLD, 4, 1));
        assertTrue(selection.contains(OVERWORLD, -3, -2));
        assertTrue(selection.contains(OVERWORLD, 4, -2));
        assertTrue(selection.contains(OVERWORLD, -3, 1));
        assertFalse(selection.contains(OVERWORLD, 20, 20), "the old selection is replaced");
        assertTrue(selection.contains(NETHER, 20, 20), "other dimensions keep theirs");
        selection.selectArea(OVERWORLD, 2, 2, 2, 2);
        assertEquals(1, selection.count(OVERWORLD));
        assertEquals(new MapChunkSelection.Extent(1, 32, 32, 47, 47), selection.extent(OVERWORLD));
    }

    @Test
    void anAreaFillsItsBoxUntilAChunkIsTakenOff() {
        MapChunkSelection selection = new MapChunkSelection();
        selection.selectArea(OVERWORLD, -2, 3, 1, 5);
        assertTrue(selection.extent(OVERWORLD).filled());
        selection.set(OVERWORLD, 0, 4, false);
        assertFalse(selection.extent(OVERWORLD).filled(), "a gap in the middle");
        selection.set(OVERWORLD, 0, 4, true);
        assertTrue(selection.extent(OVERWORLD).filled());
        selection.set(OVERWORLD, 2, 5, true);
        assertFalse(selection.extent(OVERWORLD).filled(), "a chunk sticking out");
        selection.clear(OVERWORLD);
        selection.set(OVERWORLD, 0, 0, true);
        selection.set(OVERWORLD, 2, 0, true);
        assertFalse(selection.extent(OVERWORLD).filled(), "two chunks apart");
    }

    @Test
    void anAreaIsCappedFromItsFirstCorner() {
        MapChunkSelection selection = new MapChunkSelection();
        int side = MapChunkSelection.MAX_AREA_SIDE;
        selection.selectArea(OVERWORLD, 0, 0, -10_000, 0);
        assertEquals(side, selection.count(OVERWORLD));
        assertTrue(selection.contains(OVERWORLD, 0, 0));
        assertTrue(selection.contains(OVERWORLD, 1 - side, 0));
        assertFalse(selection.contains(OVERWORLD, -side, 0));
        // Along both sides at once, and the other way.
        selection.selectArea(NETHER, 3, -7, 3 + 9_999, -7 + 600);
        assertEquals(side * side, selection.count(NETHER));
        assertEquals(
                new MapChunkSelection.Extent(
                        side * side,
                        3 << 4,
                        -7 << 4,
                        ((3 + side) << 4) - 1,
                        ((-7 + side) << 4) - 1),
                selection.extent(NETHER));
    }

    @Test
    void anAreasCornerStopsWhereAnAreaCanSpanNoFurther() {
        int side = MapChunkSelection.MAX_AREA_SIDE;
        assertEquals(5, MapChunkSelection.areaCorner(0, 5));
        assertEquals(-5, MapChunkSelection.areaCorner(0, -5));
        assertEquals(side - 1, MapChunkSelection.areaCorner(0, side));
        assertEquals(10 - (side - 1), MapChunkSelection.areaCorner(10, -100_000));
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
        selection.selectArea(OVERWORLD, -1, -1, -1, 4);
        assertEquals(
                new MapChunkSelection.Extent(6, -16, -16, -1, 79), selection.extent(OVERWORLD));
        selection.clear(OVERWORLD);
        assertNull(selection.extent(OVERWORLD));
        assertNull(selection.extent(NETHER));
    }
}
