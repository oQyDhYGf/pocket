package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class MapActionsTest {
    @Test
    void teleportsInPlaceOrThroughExecuteWithTheServersCommand() {
        assertEquals("tp @s 1.5 64.0 -2.5", MapActions.teleportCommand("tp", null, 1.5, 64, -2.5));
        assertEquals(
                "execute in minecraft:the_nether run teleport @s 0.5 70.0 0.5",
                MapActions.teleportCommand("teleport", "minecraft:the_nether", 0.5, 70, 0.5));
    }

    @Test
    void refusesDimensionsThatAreNotIds() {
        // A waypoint shared in chat must not be able to add to the command.
        assertNull(
                MapActions.teleportCommand("tp", "minecraft:overworld run kill @a", 0.5, 64, 0.5));
        assertNull(MapActions.teleportCommand("tp", "Minecraft:Overworld", 0.5, 64, 0.5));
        assertNull(MapActions.teleportCommand("tp", "minecraft:the nether", 0.5, 64, 0.5));
    }

    @Test
    void writesDecimalsTheSameInEveryLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            assertEquals(
                    "tp @s 1.5 64.0 2.5", MapActions.teleportCommand("tp", null, 1.5, 64, 2.5));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void anUnknownHeightIsLeftToThePlayer() {
        assertEquals("3 70 -4", MapActions.coordinates(3, 70, -4));
        assertEquals("3 ~ -4", MapActions.coordinates(3, null, -4));
    }

    @Test
    void readsCoordinatesTypedToGoTo() {
        assertArrayEquals(
                new double[] {10.5, Double.NaN, -19.5}, MapActions.parseCoordinates("10 -20"));
        assertArrayEquals(
                new double[] {10.5, 64, -19.5}, MapActions.parseCoordinates(" 10, 64, -20 "));
        assertArrayEquals(
                new double[] {1.25, Double.NaN, -0.5}, MapActions.parseCoordinates("1.25 -.5"));
        // As the map copies them, and as its readout shows them.
        assertArrayEquals(
                new double[] {3.5, Double.NaN, -3.5},
                MapActions.parseCoordinates(MapActions.coordinates(3, null, -4)));
        assertArrayEquals(
                new double[] {3.5, 70, -3.5}, MapActions.parseCoordinates("X: 3 Y: 70 Z: -4"));
    }

    @Test
    void refusesWhatIsNotCoordinates() {
        assertNull(MapActions.parseCoordinates(""));
        assertNull(MapActions.parseCoordinates("10"));
        assertNull(MapActions.parseCoordinates("1 2 3 4"));
        assertNull(MapActions.parseCoordinates("10 abc"));
        assertNull(MapActions.parseCoordinates("~ 64 10"));
        assertNull(MapActions.parseCoordinates("1e9 0"));
        assertNull(MapActions.parseCoordinates("NaN 0"));
    }
}
