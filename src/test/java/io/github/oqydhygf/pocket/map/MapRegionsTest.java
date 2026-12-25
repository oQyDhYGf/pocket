package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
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
        Files.createFile(tempDir.resolve("r.-2147483648.-2147483648.mca"));
        assertArrayEquals(
                new long[] {ChunkPos.pack(0, 0)},
                MapRegions.list(tempDir, 0, 0, 1).regions(),
                "The farthest possible name is not the nearest");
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
        header.putInt(7 * 4, (40 << 8) | 2); // beyond the end of the file: rejected too
        header.putInt(1023 * 4, (2 << 8) | 2);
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
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[7]);
        assertEquals(MapStorageAccess.diskStamp((2 << 8) | 2, 1_700_000_123), stamps[1023]);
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
        for (long stamp : stamps) assertEquals(MapStorageAccess.STAMP_ABSENT, stamp);

        Files.write(tempDir.resolve("r.2.2.mca"), new byte[0]);
        assertTrue(MapRegions.readHeaderFile(tempDir.resolve("r.2.2.mca"), stamps));
        for (long stamp : stamps) assertEquals(MapStorageAccess.STAMP_ABSENT, stamp);

        stamps[0] = 5L;
        assertFalse(MapRegions.readHeaderFile(tempDir.resolve("r.3.3.mca"), stamps));
        assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[0]);
    }

    @Test
    void readOnlyRegionReadsInlineAndExternalChunksWithoutCaching() throws IOException {
        assertNull(MapRegions.ReadOnlyRegion.open(tempDir, 9, 9));

        CompoundTag inlineTag = new CompoundTag();
        inlineTag.putString("Status", "minecraft:full");
        ByteArrayOutputStream compressedInline = new ByteArrayOutputStream();
        try (DataOutputStream out =
                new DataOutputStream(new DeflaterOutputStream(compressedInline))) {
            NbtIo.write(inlineTag, out);
        }
        byte[] inlineBytes = compressedInline.toByteArray();

        // Build a 4-sector .mca file: 2 header sectors + sector 2 (inline) + sector 3 (external).
        ByteBuffer file = ByteBuffer.allocate(4 * 4096);
        int inlineOffset = (2 << 8) | 1;
        int externalOffset = (3 << 8) | 1;
        file.putInt(0, inlineOffset); // local (0, 0) -> chunk (0, 0)
        file.putInt(4096, 1_700_000_001);
        file.putInt(4, externalOffset); // local (1, 0) -> chunk (1, 0)
        file.putInt(4096 + 4, 1_700_000_002);

        // Sector 2: inline DEFLATE chunk
        file.position(2 * 4096);
        file.putInt(inlineBytes.length + 1);
        file.put((byte) RegionFileVersion.VERSION_DEFLATE.getId());
        file.put(inlineBytes);

        // Sector 3: external DEFLATE chunk pointing to c.1.0.mcc
        file.position(3 * 4096);
        file.putInt(1);
        file.put((byte) (RegionFileVersion.VERSION_DEFLATE.getId() | 0x80));

        Files.write(tempDir.resolve("r.0.0.mca"), file.array());

        CompoundTag externalTag = new CompoundTag();
        externalTag.putString("Status", "minecraft:full");
        externalTag.putInt("DataVersion", 42);
        ByteArrayOutputStream compressedExternal = new ByteArrayOutputStream();
        try (DataOutputStream out =
                new DataOutputStream(new DeflaterOutputStream(compressedExternal))) {
            NbtIo.write(externalTag, out);
        }
        Files.write(tempDir.resolve("c.1.0.mcc"), compressedExternal.toByteArray());

        try (MapRegions.ReadOnlyRegion region = MapRegions.ReadOnlyRegion.open(tempDir, 0, 0)) {
            assertNotNull(region);

            long expectedInlineStamp = MapStorageAccess.diskStamp(inlineOffset, 1_700_000_001);
            MapStorageAccess.RawChunk skipped =
                    region.readChunk(new ChunkPos(0, 0), s -> s == expectedInlineStamp);
            assertTrue(skipped.isStampOnly());
            assertEquals(expectedInlineStamp, skipped.stamp());

            MapStorageAccess.RawChunk inline = region.readChunk(new ChunkPos(0, 0), null);
            assertTrue(inline.present());
            assertEquals(expectedInlineStamp, inline.stamp());
            try (DataInputStream in = inline.diskStream()) {
                assertEquals("minecraft:full", NbtIo.read(in).getStringOr("Status", ""));
            }

            MapStorageAccess.RawChunk external = region.readChunk(new ChunkPos(1, 0), null);
            assertTrue(external.present());
            assertEquals(
                    MapStorageAccess.diskStamp(externalOffset, 1_700_000_002), external.stamp());
            try (DataInputStream in = external.diskStream()) {
                assertEquals(42, NbtIo.read(in).getIntOr("DataVersion", 0));
            }

            assertFalse(region.readChunk(new ChunkPos(2, 0), null).present());
        }
    }

    @Test
    void readOnlyRegionReadsWhatVanillaWrote() throws IOException {
        CompoundTag small = new CompoundTag();
        small.putString("Status", "minecraft:full");
        // Incompressible and over 255 sectors: vanilla stores it in an external .mcc file.
        byte[] noise = new byte[1_200_000];
        new Random(7).nextBytes(noise);
        CompoundTag large = new CompoundTag();
        large.putByteArray("Noise", noise);

        RegionStorageInfo info =
                new RegionStorageInfo(
                        "test",
                        ResourceKey.create(
                                Registries.DIMENSION, Identifier.withDefaultNamespace("overworld")),
                        "chunk");
        Path file = tempDir.resolve("r.0.0.mca");
        try (RegionFile vanilla = new RegionFile(info, file, tempDir, false)) {
            write(vanilla, new ChunkPos(0, 0), small);
            write(vanilla, new ChunkPos(1, 0), large);
            write(vanilla, new ChunkPos(2, 0), small);
            vanilla.clear(new ChunkPos(2, 0));
        }
        assertTrue(Files.isRegularFile(tempDir.resolve("c.1.0.mcc")), "Stored externally");

        long[] headerStamps = new long[MapRegions.CHUNKS];
        assertTrue(MapRegions.readHeaderFile(file, headerStamps));
        try (MapRegions.ReadOnlyRegion region = MapRegions.ReadOnlyRegion.open(tempDir, 0, 0)) {
            long[] stamps = new long[MapRegions.CHUNKS];
            region.readDiskStamps(stamps);
            assertArrayEquals(headerStamps, stamps);

            MapStorageAccess.RawChunk inline = region.readChunk(new ChunkPos(0, 0), null);
            assertEquals(headerStamps[0], inline.stamp());
            try (DataInputStream in = inline.diskStream()) {
                assertEquals(small, NbtIo.read(in));
            }
            MapStorageAccess.RawChunk external = region.readChunk(new ChunkPos(1, 0), null);
            assertEquals(headerStamps[1], external.stamp());
            try (DataInputStream in = external.diskStream()) {
                assertArrayEquals(noise, NbtIo.read(in).getByteArray("Noise").orElseThrow());
            }
            assertFalse(region.readChunk(new ChunkPos(2, 0), null).present(), "Cleared");
            assertEquals(MapStorageAccess.STAMP_ABSENT, stamps[2]);
            assertFalse(region.readChunk(new ChunkPos(3, 0), null).present(), "Never saved");
        }
    }

    @Test
    void readOnlyRegionSkipsChunksVanillaWouldNotRead() throws IOException {
        ByteBuffer file = ByteBuffer.allocate(8 * 4096);
        for (int i = 0; i < 6; i++) file.putInt(i * 4, ((2 + i) << 8) | 1);
        file.putInt(6 * 4, (40 << 8) | 1); // beyond the end of the file
        // (0, 0): allocated but never written, though marked as external.
        file.putInt(2 * 4096, 0);
        file.put(2 * 4096 + 4, (byte) (RegionFileVersion.VERSION_DEFLATE.getId() | 0x80));
        // (1, 0): an unknown compression.
        file.putInt(3 * 4096, 2);
        file.put(3 * 4096 + 4, (byte) 99);
        // (2, 0): custom compression, which vanilla cannot read either.
        file.putInt(4 * 4096, 2);
        file.put(4 * 4096 + 4, (byte) RegionFileVersion.VERSION_CUSTOM.getId());
        // (3, 0): external, but its .mcc file is missing.
        file.putInt(5 * 4096, 1);
        file.put(5 * 4096 + 4, (byte) (RegionFileVersion.VERSION_DEFLATE.getId() | 0x80));
        // (4, 0): longer than its one sector.
        file.putInt(6 * 4096, 5000);
        file.put(6 * 4096 + 4, (byte) RegionFileVersion.VERSION_DEFLATE.getId());
        // (5, 0): a stream of zero bytes.
        file.putInt(7 * 4096, 1);
        file.put(7 * 4096 + 4, (byte) RegionFileVersion.VERSION_DEFLATE.getId());
        Files.write(tempDir.resolve("r.0.0.mca"), file.array());
        // A .mcc file for (0, 0) must not be read: its sector says it was never written.
        Files.write(tempDir.resolve("c.0.0.mcc"), new byte[] {1, 2, 3});

        try (MapRegions.ReadOnlyRegion region = MapRegions.ReadOnlyRegion.open(tempDir, 0, 0)) {
            for (int x = 0; x <= 6; x++) {
                assertFalse(region.readChunk(new ChunkPos(x, 0), null).present(), "Chunk " + x);
            }
            assertFalse(
                    region.readChunk(new ChunkPos(6, 0), stamp -> true).present(),
                    "A stamp the caller knows does not bring back data that is gone");
        }
    }

    private static void write(RegionFile region, ChunkPos pos, CompoundTag tag) throws IOException {
        try (DataOutputStream out = region.getChunkDataOutputStream(pos)) {
            NbtIo.write(tag, out);
        }
    }
}
