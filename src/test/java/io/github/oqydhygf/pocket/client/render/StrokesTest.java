package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StrokesTest {
    @Test
    void widthsSnapToWholePixelsAndFacesNeedVisibleAlpha() {
        assertEquals(1, Strokes.width(0.5));
        assertEquals(2, Strokes.width(1.5));
        assertEquals(3, Strokes.width(3.25));
        assertEquals(10, Strokes.width(10));
        assertEquals(0, Strokes.fill(0x00FFFFFF));
        assertEquals(0x40FFFFFF, Strokes.fill(0x40FFFFFF));
        assertEquals(0, Strokes.fill(false, 0x40FFFFFF));
        assertEquals(0, Strokes.fill(true, 0x00FFFFFF));
        assertEquals(0x40FFFFFF, Strokes.fill(true, 0x40FFFFFF));
        assertFalse(Strokes.box(0xFFFFFFFF, 1.5, 0).hasFill());
        assertTrue(Strokes.box(0xFFFFFFFF, 1.5, 0x40FFFFFF).hasFill());
        assertEquals(2, Strokes.box(0xFFFFFFFF, 1.5, 0).strokeWidth());
    }
}
