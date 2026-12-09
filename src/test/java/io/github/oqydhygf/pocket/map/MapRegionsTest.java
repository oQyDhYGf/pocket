package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapRegionsTest {
    @TempDir Path tempDir;

    @Test
    void parsesOnlyRegionFileNames() {
        assertEquals(ChunkPos.pack(-1, 3), MapRegions.parseName("r.-1.3.mca").orElseThrow());
        assertEquals(ChunkPos.pack(0, 0), MapRegions.parseName("r.0.0.mca").orElseThrow());
        assertTrue(MapRegions.parseName("r.0.0.mcc").isEmpty());
        assertTrue(MapRegions.parseName("c.0.0.mca").isEmpty());
        assertTrue(MapRegions.parseName("r.0.mca").isEmpty());
        assertTrue(MapRegions.parseName("r.9999999999.0.mca").isEmpty(), "Out of int range");
        assertTrue(MapRegions.parseName("r.0.0.mca.tmp").isEmpty());
    }

    @Test
    void listsRegionsNearestToTheCenterFirst() throws IOException {
        for (String name :
                new String[] {"r.5.5.mca", "r.0.0.mca", "r.-1.0.mca", "r.2.-2.mca", "notes.txt"}) {
            Files.createFile(tempDir.resolve(name));
        }
        Files.write(tempDir.resolve("r.0.0.mca"), new byte[3 * 4096 + 1]);
        MapRegions.Listing listing = MapRegions.list(tempDir, 0, 0, 100);
        long[] regions = listing.regions();
        assertArrayEquals(
                new long[] {
                    ChunkPos.pack(0, 0),
                    ChunkPos.pack(-1, 0),
                    ChunkPos.pack(2, -2),
                    ChunkPos.pack(5, 5)
                },
                regions);
        assertArrayEquals(new int[] {4, 0, 0, 0}, listing.sectors(), "File sizes in sectors");
        assertArrayEquals(
                new long[] {ChunkPos.pack(5, 5), ChunkPos.pack(0, 0)},
                MapRegions.list(tempDir, 5, 5, 2).regions(),
                "Capped, nearest to the given center first");
        assertEquals(0, MapRegions.list(tempDir.resolve("missing"), 0, 0, 100).regions().length);
    }

    @Test
    void headerStampsMatchTheOpenRegionFileStamps() throws IOException {
        ByteBuffer header = ByteBuffer.allocate(MapRegions.HEADER_BYTES);
        int offset = (2 << 8) | 1; // sector 2, one sector long
        header.putInt(0, offset);
        header.putInt(4096, 1_700_000_000);
        header.putInt(5 * 4, (1 << 8) | 1); // inside the header: vanilla rejects it
        header.putInt(6 * 4, 3 << 8); // no sectors: rejected too
        header.putInt(1023 * 4, (40 << 8) | 2);
        header.putInt(4096 + 1023 * 4, 1_700_000_123);
        Path file = tempDir.resolve("r.0.0.mca");
        Files.write(file, header.array());

        long[] stamps = new long[MapRegions.CHUNKS];
        assertTrue(MapRegions.readHeaderFile(file, stamps));
        assertEquals(MapStorageAccess.diskStamp(offset, 1_700_000_000), stamps[0]);
        assertEquals((1L << 62) | ((long) offset << 32) | 1_700_000_000L, stamps[0]);
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[1]);
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[5]);
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[6]);
        assertEquals(MapStorageAccess.diskStamp((40 << 8) | 2, 1_700_000_123), stamps[1023]);
    }

    @Test
    void truncatedAndMissingHeadersReadAsAbsent() throws IOException {
        ByteBuffer half = ByteBuffer.allocate(4096 + 8);
        half.putInt(0, (2 << 8) | 1);
        half.putInt(4, (3 << 8) | 1);
        half.putInt(4096, 77);
        Path truncated = tempDir.resolve("r.1.1.mca");
        Files.write(truncated, half.array());

        long[] stamps = new long[MapRegions.CHUNKS];
        assertTrue(MapRegions.readHeaderFile(truncated, stamps));
        assertEquals(MapStorageAccess.diskStamp((2 << 8) | 1, 77), stamps[0]);
        assertEquals(MapStorageAccess.diskStamp((3 << 8) | 1, 0), stamps[1], "No save time");
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[2]);

        Files.write(tempDir.resolve("r.2.2.mca"), new byte[0]);
        assertTrue(MapRegions.readHeaderFile(tempDir.resolve("r.2.2.mca"), stamps));
        for (long stamp : stamps) assertEquals(MapStorageAccess.STAMP_ABSENT, stamp);

        stamps[0] = 5L;
        assertFalse(MapRegions.readHeaderFile(tempDir.resolve("r.3.3.mca"), stamps));
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[0]);
    }
}
