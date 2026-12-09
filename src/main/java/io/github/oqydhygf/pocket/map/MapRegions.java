package io.github.oqydhygf.pocket.map;

import java.io.IOException;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.world.level.ChunkPos;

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
                Comparator.comparingLong((Found f) -> distanceSq(f.region, centerX, centerZ))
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

    private static long distanceSq(long region, int centerX, int centerZ) {
        long dx = (long) ChunkPos.getX(region) - centerX;
        long dz = (long) ChunkPos.getZ(region) - centerZ;
        return dx * dx + dz * dz;
    }

    /**
     * Fills {@code out} with the disk stamp of each chunk in a region header ({@link
     * MapStorageAccess#STAMP_ABSENT} where none is saved). Entries a truncated header lacks, and
     * entries vanilla would reject when opening the file (a sector inside the header, or no
     * sectors), count as absent.
     */
    static void readHeader(ByteBuffer header, long[] out) {
        Arrays.fill(out, MapStorageAccess.STAMP_ABSENT);
        for (int i = 0; i < CHUNKS; i++) {
            int at = i * 4;
            if (header.limit() < at + 4) break;
            int offset = header.getInt(at);
            int sector = offset >>> 8;
            int sectors = offset & 0xFF;
            if (sector < 2 || sectors == 0) continue;
            int timestamp =
                    header.limit() >= TIMESTAMPS + at + 4 ? header.getInt(TIMESTAMPS + at) : 0;
            out[i] = MapStorageAccess.diskStamp(offset, timestamp);
        }
    }

    /**
     * Reads the header of a region file that is not open into {@code out}.
     *
     * @return {@code false} (and every chunk absent) when the file does not exist
     */
    public static boolean readHeaderFile(Path file, long[] out) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
            while (header.hasRemaining() && channel.read(header) >= 0) {
                // Read until the header is full or the file ends.
            }
            header.flip();
            readHeader(header, out);
            return true;
        } catch (NoSuchFileException missing) {
            Arrays.fill(out, MapStorageAccess.STAMP_ABSENT);
            return false;
        }
    }
}
