package io.github.oqydhygf.pocket.map;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.LongPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

/**
 * The region files of a dimension's chunk storage, read for map sync: which regions exist, and each
 * region's header, the 1024 sector offsets and save times that say which of its chunks are saved
 * and when. A region that is not open is read straight from its file, never opened through
 * vanilla's region cache (which would evict, and flush, another region).
 */
public final class MapRegions {
    /** Chunks in a region, in header order: {@code x + z * 32} of the chunk within its region. */
    public static final int CHUNKS = 1024;

    static final int HEADER_BYTES = 8192;
    private static final int TIMESTAMPS = 4096;
    private static final Pattern NAME = Pattern.compile("r\\.(-?\\d{1,10})\\.(-?\\d{1,10})\\.mca");

    private MapRegions() {}

    /** The region a file name such as {@code r.-1.3.mca} names, packed like a chunk position. */
    static OptionalLong parseName(String name) {
        Matcher matcher = NAME.matcher(name);
        if (!matcher.matches()) return OptionalLong.empty();
        try {
            int x = Integer.parseInt(matcher.group(1));
            int z = Integer.parseInt(matcher.group(2));
            return OptionalLong.of(ChunkPos.pack(x, z));
        } catch (NumberFormatException outOfRange) {
            return OptionalLong.empty();
        }
    }

    /**
     * Regions saved in a folder (packed like chunk positions), and the size of each region's file
     * in 4 KiB sectors, which tells roughly how many chunks it holds before its header is read.
     */
    public record Listing(long[] regions, int[] sectors) {
        public static final Listing EMPTY = new Listing(new long[0], new int[0]);
    }

    private record Found(long region, int sectors) {}

    /**
     * The regions saved in {@code folder}, nearest to region ({@code centerX}, {@code centerZ})
     * first, at most {@code max} of them.
     */
    public static Listing list(Path folder, int centerX, int centerZ, int max) throws IOException {
        if (!Files.isDirectory(folder)) return Listing.EMPTY;
        List<Found> found = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "r.*.mca")) {
            for (Path file : files) {
                OptionalLong region = parseName(file.getFileName().toString());
                if (region.isPresent()) found.add(new Found(region.getAsLong(), sectors(file)));
            }
        }
        found.sort(
                Comparator.comparingDouble((Found f) -> distanceSq(f.region, centerX, centerZ))
                        .thenComparingInt(f -> ChunkPos.getZ(f.region))
                        .thenComparingInt(f -> ChunkPos.getX(f.region)));
        int n = Math.min(found.size(), max);
        long[] regions = new long[n];
        int[] sectors = new int[n];
        for (int i = 0; i < n; i++) {
            regions[i] = found.get(i).region;
            sectors[i] = found.get(i).sectors;
        }
        return new Listing(regions, sectors);
    }

    /** A file's size in 4 KiB sectors, or 0 when it cannot be told. */
    private static int sectors(Path file) {
        try {
            return (int) Math.min(Integer.MAX_VALUE, (Files.size(file) + 4095) / 4096);
        } catch (IOException unknown) {
            return 0;
        }
    }

    /** A double, since a file name can hold coordinates too far apart to square as a long. */
    private static double distanceSq(long region, int centerX, int centerZ) {
        double dx = (double) ChunkPos.getX(region) - centerX;
        double dz = (double) ChunkPos.getZ(region) - centerZ;
        return dx * dx + dz * dz;
    }

    /**
     * Fills {@code out} with the disk stamp of each chunk in a region header ({@link
     * MapStorageAccess#STAMP_ABSENT} where none is saved). Entries a truncated header lacks, and
     * entries vanilla would reject when opening the file, count as absent.
     */
    private static void readHeader(ByteBuffer header, long fileSize, long[] out) {
        Arrays.fill(out, MapStorageAccess.STAMP_ABSENT);
        for (int i = 0; i < CHUNKS; i++) {
            int at = i * 4;
            if (header.limit() < at + 4) break;
            int offset = header.getInt(at);
            if (!accepted(offset, fileSize)) continue;
            int timestamp =
                    header.limit() >= TIMESTAMPS + at + 4 ? header.getInt(TIMESTAMPS + at) : 0;
            out[i] = MapStorageAccess.diskStamp(offset, timestamp);
        }
    }

    /**
     * Whether vanilla keeps a header entry when opening the file: not one with a sector inside the
     * header or beyond the end of the file, or with no sectors.
     */
    private static boolean accepted(int offset, long fileSize) {
        int sector = offset >>> 8;
        return sector >= 2 && (offset & 0xFF) != 0 && sector * 4096L <= fileSize;
    }

    /**
     * Reads the header of a region file that is not open into {@code out}.
     *
     * @return {@code false} (and every chunk absent) when the file does not exist
     */
    public static boolean readHeaderFile(Path file, long[] out) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer header = readHeaderBuffer(channel);
            readHeader(header, channel.size(), out);
            return true;
        } catch (NoSuchFileException missing) {
            Arrays.fill(out, MapStorageAccess.STAMP_ABSENT);
            return false;
        }
    }

    private static ByteBuffer readHeaderBuffer(FileChannel channel) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
        while (header.hasRemaining() && channel.read(header) >= 0) {
            // Read until the header is full or the file ends.
        }
        header.flip();
        return header;
    }

    /**
     * A closed {@code .mca} region file opened read-only directly on {@code IOWorker}, bypassing
     * vanilla's {@code RegionFileStorage} cache so map reads do not evict and {@code fsync} active
     * region files.
     */
    public static final class ReadOnlyRegion implements AutoCloseable {
        private static final int SECTOR_BYTES = 4096;
        private static final int EXTERNAL_STREAM_FLAG = 0x80;

        private final Path folder;
        private final FileChannel channel;
        private final ByteBuffer header;
        private final long fileSize;

        private ReadOnlyRegion(Path folder, FileChannel channel) throws IOException {
            this.folder = folder;
            this.channel = channel;
            this.header = readHeaderBuffer(channel);
            this.fileSize = channel.size();
        }

        /**
         * Opens {@code r.<regionX>.<regionZ>.mca} read-only and reads its 8 KiB header, or returns
         * {@code null} when the file does not exist.
         */
        public static ReadOnlyRegion open(Path folder, int regionX, int regionZ)
                throws IOException {
            Path file = folder.resolve("r." + regionX + "." + regionZ + ".mca");
            FileChannel channel;
            try {
                channel = FileChannel.open(file, StandardOpenOption.READ);
            } catch (NoSuchFileException missing) {
                return null;
            }
            try {
                return new ReadOnlyRegion(folder, channel);
            } catch (Throwable failure) {
                try {
                    channel.close();
                } catch (IOException suppressed) {
                    failure.addSuppressed(suppressed);
                }
                throw failure;
            }
        }

        /** Fills {@code out} with the disk stamps of all {@value MapRegions#CHUNKS} chunks. */
        public void readDiskStamps(long[] out) {
            readHeader(header, fileSize, out);
        }

        /**
         * Reads one chunk's decompressed stream (or just its header stamp when {@code
         * skipStreamForStamp} accepts it) without modifying or caching the file in vanilla's
         * storage.
         */
        public MapStorageAccess.RawChunk readChunk(ChunkPos pos, LongPredicate skipStreamForStamp)
                throws IOException {
            int idx = pos.getRegionLocalX() + pos.getRegionLocalZ() * 32;
            int at = idx * 4;
            if (header.limit() < at + 4) return MapStorageAccess.RawChunk.ABSENT;
            int offset = header.getInt(at);
            int sector = offset >>> 8;
            int sectors = offset & 0xFF;
            if (!accepted(offset, fileSize)) return MapStorageAccess.RawChunk.ABSENT;
            int timestamp =
                    header.limit() >= TIMESTAMPS + at + 4 ? header.getInt(TIMESTAMPS + at) : 0;
            long stamp = MapStorageAccess.diskStamp(offset, timestamp);
            if (skipStreamForStamp != null && skipStreamForStamp.test(stamp)) {
                return MapStorageAccess.RawChunk.stampOnly(stamp);
            }

            ByteBuffer buf = ByteBuffer.allocate(sectors * SECTOR_BYTES);
            long filePos = (long) sector * SECTOR_BYTES;
            while (buf.hasRemaining()) {
                int read = channel.read(buf, filePos + buf.position());
                if (read < 0) break;
            }
            buf.flip();
            if (buf.remaining() < 5) return MapStorageAccess.RawChunk.ABSENT;

            int length = buf.getInt();
            byte versionByte = buf.get();
            // Like vanilla: a zero length means the chunk was allocated but never written, even
            // when it is marked as stored in an external file.
            if (length == 0) return MapStorageAccess.RawChunk.ABSENT;
            if ((versionByte & EXTERNAL_STREAM_FLAG) != 0) {
                byte versionId = (byte) (versionByte & ~EXTERNAL_STREAM_FLAG);
                RegionFileVersion version = RegionFileVersion.fromId(versionId);
                if (version == null || version == RegionFileVersion.VERSION_CUSTOM) {
                    return MapStorageAccess.RawChunk.ABSENT;
                }
                Path external = folder.resolve("c." + pos.x() + "." + pos.z() + ".mcc");
                if (!Files.isRegularFile(external)) return MapStorageAccess.RawChunk.ABSENT;
                InputStream fileStream = Files.newInputStream(external);
                try {
                    return new MapStorageAccess.RawChunk(
                            null, new DataInputStream(version.wrap(fileStream)), stamp, true);
                } catch (Throwable failure) {
                    try {
                        fileStream.close();
                    } catch (IOException suppressed) {
                        failure.addSuppressed(suppressed);
                    }
                    throw failure;
                }
            }

            int streamLength = length - 1;
            if (streamLength <= 0 || streamLength > buf.remaining()) {
                return MapStorageAccess.RawChunk.ABSENT;
            }
            RegionFileVersion version = RegionFileVersion.fromId(versionByte);
            if (version == null || version == RegionFileVersion.VERSION_CUSTOM) {
                return MapStorageAccess.RawChunk.ABSENT;
            }
            InputStream raw = new ByteArrayInputStream(buf.array(), buf.position(), streamLength);
            return new MapStorageAccess.RawChunk(
                    null, new DataInputStream(version.wrap(raw)), stamp, true);
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
