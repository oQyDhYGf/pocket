package io.github.oqydhygf.pocket.client.scan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class PendingRunsTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void rowsJoinsWhatIsPendingInAnyOfThem() {
        // Chunks 0 to 9 along x, 0 to 3 along z.
        BlockScanner.Bounds bounds = new BlockScanner.Bounds(0, 0, 0, 159, 15, 63);
        ScanWorld.Area area =
                new ScanWorld.Area("scan", new ScanSelection(Set.of(), Set.of()), bounds);
        for (int x = 0; x < 10; x++) {
            for (int z = 0; z < 4; z++) {
                boolean pending = z == 1 && x <= 2 || z == 2 && (x == 3 || x == 8);
                if (!pending) area.checked.add(ChunkPos.pack(x, z));
            }
        }
        PendingRuns runs = PendingRuns.of(bounds, List.of(area));
        assertArrayEquals(new int[0], runs.rows(0, 1));
        assertArrayEquals(new int[] {0, 2}, runs.rows(0, 2));
        assertArrayEquals(new int[] {0, 3, 8, 8}, runs.rows(0, 8), "Past the last row too");
        assertArrayEquals(new int[] {3, 3, 8, 8}, runs.rows(2, 2));
    }
}
