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
}
