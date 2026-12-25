package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The layout 9 entropy coder on its own: every stream shape it picks a mode for must round-trip.
 */
final class TileRansTest {
    private static final int MODE_CONST = 0;
    private static final int MODE_RANS = 1;
    private static final int MODE_RAW = 2;
    private static final int MODE_RLE0 = 3;
    private static final int RANS_L = 1 << 15;

    private static MapBytes.Sink encode(byte[] src, int len) {
        MapBytes.Sink out = new MapBytes.Sink(16);
        TileRans.encode(src, len, out);
        return out;
    }

    private static byte[] decode(byte[] file, int from, int to, int maxLen) throws IOException {
        MapBytes in = new MapBytes(file, from, to);
        // A holder smaller than the stream, so the decoder has to grow it.
        byte[][] holder = {new byte[8]};
        int len = TileRans.decode(in, holder, maxLen);
        in.requireEnd();
        return Arrays.copyOf(holder[0], len);
    }

    /** The mode byte of an encoded stream, which follows its one- to three-byte length. */
    private static int mode(MapBytes.Sink encoded) throws IOException {
        MapBytes in = new MapBytes(encoded.array(), 0, encoded.size());
        in.readVarInt();
        return in.readUnsignedByte();
    }

    private static MapBytes.Sink assertRoundTrips(byte[] src, int len) throws IOException {
        MapBytes.Sink encoded = encode(src, len);
        byte[] decoded = decode(encoded.array(), 0, encoded.size(), len);
        assertArrayEquals(Arrays.copyOf(src, len), decoded, () -> "length " + len);
        return encoded;
    }

    /** Bytes drawn from {@code symbols} values, the low ones far more likely than the high ones. */
    private static byte[] skewed(Random random, int len, int symbols, double skew) {
        byte[] src = new byte[len];
        for (int i = 0; i < len; i++) {
            src[i] = (byte) (int) (symbols * Math.pow(random.nextDouble(), skew));
        }
        return src;
    }

    /** Mostly zeros in runs of up to {@code maxRun}, with values up to {@code maxValue} between. */
    private static byte[] zeroRuns(Random random, int len, int maxRun, int maxValue) {
        byte[] src = new byte[len];
        int i = 0;
        while (i < len) {
            i += 1 + random.nextInt(maxRun);
            if (i < len) src[i++] = (byte) (1 + random.nextInt(maxValue));
        }
        return src;
    }

    @Test
    void emptyStreamsTakeOneByte() throws IOException {
        MapBytes.Sink encoded = assertRoundTrips(new byte[4], 0);
        assertEquals(1, encoded.size());
    }

    @Test
    void constantStreamsStoreOneSymbol() throws IOException {
        for (int value : new int[] {0, 1, 0x7F, 0x80, 0xFF}) {
            for (int len : new int[] {1, 2, 31, 32, 33, 4096, 70000}) {
                byte[] src = new byte[len];
                Arrays.fill(src, (byte) value);
                MapBytes.Sink encoded = assertRoundTrips(src, len);
                assertEquals(MODE_CONST, mode(encoded));
                assertTrue(encoded.size() <= 5, "constant stream took " + encoded.size());
            }
        }
    }

    @Test
    void shortAndIncompressibleStreamsAreStoredRaw() throws IOException {
        Random random = new Random(11);
        for (int len = 2; len < 32; len++) {
            byte[] src = skewed(random, len, 4, 3);
            src[0] = 1;
            src[1] = 2;
            assertEquals(MODE_RAW, mode(assertRoundTrips(src, len)));
        }
        byte[] noise = new byte[5000];
        random.nextBytes(noise);
        MapBytes.Sink encoded = assertRoundTrips(noise, noise.length);
        assertEquals(MODE_RAW, mode(encoded));
        assertEquals(noise.length + 3, encoded.size());
    }

    @Test
    void skewedStreamsOfEveryLengthRoundTripAndShrink() throws IOException {
        Random random = new Random(12);
        // Every length modulo 4 exercises the encoder's and the decoder's partial last group.
        for (int len = 32; len < 300; len++) {
            assertRoundTrips(
                    skewed(random, len, 1 + random.nextInt(256), 1 + random.nextInt(6)), len);
        }
        for (int len : new int[] {1000, 4095, 4096, 4097, 65535, 65536, 65537, 200001}) {
            byte[] src = skewed(random, len, 40, 4);
            MapBytes.Sink encoded = assertRoundTrips(src, len);
            assertEquals(MODE_RANS, mode(encoded));
            assertTrue(encoded.size() < len * 3 / 4, len + " bytes took " + encoded.size());
        }
    }

    @Test
    void everySymbolCountRoundTrips() throws IOException {
        Random random = new Random(13);
        for (int symbols = 2; symbols <= 256; symbols++) {
            // Rare symbols get the minimum frequency, which the encoder then has to take back
            // from the common ones to keep the table at its fixed total.
            byte[] src = skewed(random, 6000, symbols, 8);
            for (int s = 0; s < symbols; s++) src[random.nextInt(src.length)] = (byte) s;
            assertRoundTrips(src, src.length);
        }
    }

    @Test
    void zeroHeavyStreamsUseRunCoding() throws IOException {
        Random random = new Random(14);
        for (int maxRun : new int[] {8, 30, 300, 5000, 200000}) {
            for (int len : new int[] {64, 1000, 4096, 70001, 300000}) {
                byte[] src = zeroRuns(random, len, maxRun, 254);
                MapBytes.Sink encoded = assertRoundTrips(src, len);
                boolean constant = true;
                for (byte b : src) constant &= b == 0;
                if (!constant && maxRun >= 30 && len >= 1000) {
                    assertEquals(MODE_RLE0, mode(encoded), "run " + maxRun + ", length " + len);
                }
            }
        }
        // Runs at the very start, at the very end, and one covering all but a single byte.
        byte[] src = new byte[1000];
        src[999] = 7;
        assertEquals(MODE_RLE0, mode(assertRoundTrips(src, 1000)));
        src[999] = 0;
        src[0] = 7;
        assertEquals(MODE_RLE0, mode(assertRoundTrips(src, 1000)));
        src[500] = 9;
        assertEquals(MODE_RLE0, mode(assertRoundTrips(src, 1000)));
    }

    @Test
    void zeroHeavyStreamsHoldingByte255SkipRunCoding() throws IOException {
        Random random = new Random(15);
        // Run coding shifts every value up by one, which leaves no room for 255.
        byte[] src = zeroRuns(random, 20000, 40, 254);
        src[777] = (byte) 0xFF;
        MapBytes.Sink encoded = assertRoundTrips(src, src.length);
        assertEquals(MODE_RANS, mode(encoded));
    }

    @Test
    void streamsLargerThanTheScratchBuffersRoundTrip() throws IOException {
        Random random = new Random(16);
        byte[] skewed = skewed(random, 700_000, 90, 3);
        assertEquals(MODE_RANS, mode(assertRoundTrips(skewed, skewed.length)));
        byte[] sparse = zeroRuns(random, 1_500_000, 6, 200);
        assertRoundTrips(sparse, sparse.length);
        // Smaller streams still round-trip on the same thread afterwards.
        assertRoundTrips(skewed, 5000);
    }

    @Test
    void streamsDecodeFromTheMiddleOfAFile() throws IOException {
        Random random = new Random(17);
        MapBytes.Sink file = new MapBytes.Sink(16);
        byte[][] sources = {
            skewed(random, 3001, 20, 4),
            new byte[500],
            zeroRuns(random, 9000, 50, 30),
            skewed(random, 17, 250, 1),
            skewed(random, 4098, 256, 2),
        };
        int[] starts = new int[sources.length + 1];
        for (int i = 0; i < sources.length; i++) {
            starts[i] = file.size();
            TileRans.encode(sources[i], sources[i].length, file);
        }
        starts[sources.length] = file.size();
        // One cursor over the whole file, as a tile's streams are read back to back.
        MapBytes in = new MapBytes(file.array(), 0, file.size());
        byte[][] holder = {new byte[64]};
        for (int i = 0; i < sources.length; i++) {
            assertEquals(starts[i], in.position());
            int len = TileRans.decode(in, holder, sources[i].length);
            assertArrayEquals(sources[i], Arrays.copyOf(holder[0], len), "stream " + i);
        }
        assertEquals(starts[sources.length], in.position());
    }

    @Test
    void randomStreamsRoundTrip() throws IOException {
        Random random = new Random(18);
        for (int round = 0; round < 1500; round++) {
            int len = random.nextInt(random.nextInt(8) == 0 ? 40000 : 2000);
            byte[] src =
                    switch (random.nextInt(4)) {
                        case 0 ->
                                skewed(random, len, 1 + random.nextInt(256), 1 + random.nextInt(8));
                        case 1 ->
                                zeroRuns(
                                        random,
                                        len,
                                        1 + random.nextInt(600),
                                        1 + random.nextInt(255));
                        case 2 -> {
                            byte[] noise = new byte[len];
                            random.nextBytes(noise);
                            yield noise;
                        }
                        default -> {
                            // Long stretches of one value with a few others, as a height stream.
                            byte[] flat = new byte[len];
                            byte value = 0;
                            for (int i = 0; i < len; i++) {
                                if (random.nextInt(50) == 0) value = (byte) random.nextInt(6);
                                flat[i] = value;
                            }
                            yield flat;
                        }
                    };
            assertRoundTrips(src, len);
        }
    }

    @Test
    void lengthsPastTheCallersLimitAreRejected() {
        byte[] src = skewed(new Random(19), 1000, 10, 3);
        MapBytes.Sink encoded = encode(src, src.length);
        assertThrows(IOException.class, () -> decode(encoded.array(), 0, encoded.size(), 999));
    }

    @Test
    void corruptStreamsOnlyThrowIOException() {
        Random random = new Random(20);
        byte[][] sources = {
            skewed(random, 2000, 30, 4),
            zeroRuns(random, 6000, 80, 40),
            skewed(random, 45, 6, 2),
            new byte[300],
        };
        for (byte[] src : sources) {
            MapBytes.Sink encoded = encode(src, src.length);
            byte[] good = Arrays.copyOf(encoded.array(), encoded.size());
            for (int round = 0; round < 4000; round++) {
                byte[] bad = good.clone();
                int edits = 1 + random.nextInt(3);
                for (int e = 0; e < edits; e++) {
                    int at = random.nextInt(bad.length);
                    bad[at] =
                            random.nextBoolean()
                                    ? (byte) random.nextInt(256)
                                    : (byte) (bad[at] ^ (1 << random.nextInt(8)));
                }
                int to = random.nextInt(6) == 0 ? random.nextInt(bad.length) : bad.length;
                try {
                    byte[][] holder = {new byte[16]};
                    TileRans.decode(new MapBytes(bad, 0, to), holder, src.length);
                } catch (IOException expected) {
                    // Rejected cleanly; a stream that still decodes is the checksum's to catch.
                } catch (RuntimeException exception) {
                    fail(HexFormat.of().formatHex(bad, 0, to) + " threw " + exception, exception);
                }
            }
        }
    }

    /** A rANS stream of {@code outLen} bytes with a hand-written frequency table and no payload. */
    private static byte[] craftedTable(int outLen, int[] symbols, int[] frequencies) {
        MapBytes.Sink out = new MapBytes.Sink(64);
        out.writeVarInt(outLen);
        out.writeByte(MODE_RANS);
        out.writeByte(symbols.length - 1);
        for (int i = 0; i < symbols.length; i++) {
            out.writeByte(symbols[i]);
            out.writeVarInt(frequencies[i] - 1);
        }
        out.writeVarInt(0);
        for (int lane = 0; lane < 4; lane++) out.writeInt(RANS_L);
        return Arrays.copyOf(out.array(), out.size());
    }

    private static void assertRejected(byte[] file) {
        assertThrows(
                IOException.class,
                () -> decode(file, 0, file.length, 1 << 20),
                () -> HexFormat.of().formatHex(file));
    }

    @Test
    void invalidFrequencyTablesAreRejected() {
        // 1 + Integer.MAX_VALUE wraps negative, which a plain "sum past the scale" check lets by.
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {1, Integer.MAX_VALUE}));
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {2047, Integer.MAX_VALUE}));
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {1, 2048}));
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {2047, 2}));
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {1, 0}));
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {1, Integer.MIN_VALUE}));
        assertRejected(craftedTable(64, new int[] {3, 9}, new int[] {1, 2046}));
        assertRejected(craftedTable(64, new int[] {9, 3}, new int[] {1, 2047}));
    }

    @Test
    void loneSymbolAtFullScaleIsRejected() {
        // The encoder writes such a stream as a constant; in a table its frequency would not fit.
        assertRejected(craftedTable(64, new int[] {5}, new int[] {2048}));
    }
}
