package io.github.oqydhygf.pocket.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class ReinforcementBoundsTest {
    @Test
    void coversExactlyTheIndependentVanillaOffsetSamplesIncludingZeroAxes() {
        var regions = ReinforcementBounds.of(Vec3.ZERO);
        assertEquals(27, regions.size());
        assertEquals(
                69 * 69 * 69,
                regions.stream()
                        .mapToDouble(box -> box.getXsize() * box.getYsize() * box.getZsize())
                        .sum());
        for (int x = -41; x <= 41; x++)
            for (int y = -41; y <= 41; y++)
                for (int z = -41; z <= 41; z++) {
                    Vec3 cellCenter = new Vec3(x + 0.5, y + 0.5, z + 0.5);
                    long containing =
                            regions.stream().filter(box -> box.contains(cellCenter)).count();
                    assertEquals(allowed(x) && allowed(y) && allowed(z) ? 1 : 0, containing);
                }
    }

    @Test
    void anchorsCandidateCellsToFlooredCoordinatesIncludingNegativePositions() {
        var regions = ReinforcementBounds.of(new Vec3(-0.25, 5.9, -3.1));
        assertTrue(regions.stream().anyMatch(box -> box.contains(new Vec3(-0.5, 5.5, -3.5))));
        assertTrue(regions.stream().anyMatch(box -> box.contains(new Vec3(-40.5, 45.5, 3.5))));
        assertFalse(regions.stream().anyMatch(box -> box.contains(new Vec3(0.5, 5.5, -3.5))));
        assertEquals(-41, regions.stream().mapToDouble(box -> box.minX).min().orElseThrow());
        assertEquals(40, regions.stream().mapToDouble(box -> box.maxX).max().orElseThrow());
    }

    private static boolean allowed(int offset) {
        return offset == 0 || (Math.abs(offset) >= 7 && Math.abs(offset) <= 40);
    }
}
