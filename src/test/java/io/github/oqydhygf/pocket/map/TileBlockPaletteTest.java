package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TileBlockPaletteTest {
    @Test
    void keepsEveryWordByOffset() {
        var palette = new TileBlockPalette();
        palette.grow(8);
        int[] words = {0, 7, 7, -1, 1 << 20 | 3, 7, 0, Integer.MIN_VALUE};
        palette.copyFrom(words, 0, 0, words.length);
        int[] out = new int[words.length];
        palette.copyTo(0, out, 0, out.length);
        assertArrayEquals(words, out);
        assertTrue(palette.equals(0, words, 0, words.length));
        palette.set(1, 9);
        assertEquals(9, palette.get(1));
        assertEquals(7, palette.get(2));
        assertFalse(palette.equals(0, words, 0, words.length));
    }

    @Test
    void nullMeansUnknownBlocks() {
        var palette = new TileBlockPalette();
        palette.grow(4);
        palette.copyFrom(new int[] {1, 2, 3, 4}, 0, 0, 4);
        palette.copyFrom(null, 0, 0, 4);
        for (int i = 0; i < 4; i++) assertEquals(0, palette.get(i));
        assertTrue(palette.equals(0, null, 0, 4));
    }

    @Test
    void wordsPastAFullPaletteAreKeptBesideIt() {
        int columns = 70_000;
        var palette = new TileBlockPalette();
        palette.grow(columns);
        for (int i = 0; i < columns; i++) palette.set(i, i + 1);
        for (int i = 0; i < columns; i++) assertEquals(i + 1, palette.get(i));
        // An overflowing column can take a word from the palette again, and back.
        palette.set(columns - 1, 5);
        assertEquals(5, palette.get(columns - 1));
        palette.set(columns - 1, columns + 10);
        assertEquals(columns + 10, palette.get(columns - 1));
    }
}
