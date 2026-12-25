package io.github.oqydhygf.pocket.client.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.waypoint.Waypoint;
import org.junit.jupiter.api.Test;

/** The letter on waypoint markers, and its color. */
final class WaypointSymbolTest {
    @Test
    void symbolIsTheFirstLetterOrDigit() {
        assertEquals("P", Waypoint.symbolOf("Pond"));
        assertEquals("P", Waypoint.symbolOf("pond"));
        assertEquals("C", Waypoint.symbolOf("Command base"));
        assertEquals("W", Waypoint.symbolOf("Waypoint 12"));
        assertEquals("2", Waypoint.symbolOf("2nd base"));
        assertEquals("B", Waypoint.symbolOf("  - base"));
        assertEquals("É", Waypoint.symbolOf("étang"));
        assertEquals("?", Waypoint.symbolOf("  - "));
    }

    @Test
    void letterStandsOutOnEveryPaletteColor() {
        // The palette's light colors take dark text; a deep color takes white.
        for (int color : Waypoint.PALETTE) {
            assertNotEquals(0xFFFFFF, MarkerIcons.textColor(color & 0xFFFFFF));
        }
        assertEquals(0xFFFFFF, MarkerIcons.textColor(0x1E3A8A));
    }
}
