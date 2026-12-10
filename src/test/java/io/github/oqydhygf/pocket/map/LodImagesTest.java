package io.github.oqydhygf.pocket.map;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Zoomed-out map images: exact alpha and near colors, edges without halos, stale and bad files. */
final class LodImagesTest {
    private static final int SIDE = MapTile.TILE_PIXELS;
    // How far a color may stray through the JPEG on flat ground.
    private static final int FLAT_TOLERANCE = 3;

    @TempDir Path tempDir;

    @Test
    void aJpegThatIsNotDecodedAsBgrGivesColorsWithNoAlphaEither() throws Exception {
        // A grayscale JPEG, as another program might save one: decoded as gray, not BGR.
        BufferedImage gray = new BufferedImage(16, 8, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 16; x++) gray.setRGB(x, y, 0xFF808080);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(gray, "jpeg", out));
        byte[] jpeg = out.toByteArray();
        int[] rgb = new int[SIDE * SIDE];
        LodImages.decodeJpeg(jpeg, 0, jpeg.length, rgb, 8, 16);
        int pixel = rgb[16 * SIDE + 8];
        assertEquals(0, pixel >>> 24, "colors only: the light is kept apart");
        assertEquals(0x80, pixel & 0xFF, 2);
        assertEquals(0, rgb[0], "nothing outside the image");
    }

    /**
     * Asserts two images look the same: the same pixels drawn, with the same alpha (light), and
     * colors within {@code tolerance} per channel.
     */
    static void assertSameLook(int expected, int actual, int tolerance, String message) {
        assertEquals(expected >>> 24, actual >>> 24, message + ": alpha");
        if ((expected >>> 24) == 0) {
            assertEquals(0, actual, message + ": empty pixels stay fully empty");
            return;
        }
        for (int shift = 0; shift <= 16; shift += 8) {
            int e = (expected >>> shift) & 0xFF;
            int a = (actual >>> shift) & 0xFF;
            if (Math.abs(e - a) > tolerance) {
                fail(
                        message
                                + ": "
                                + Integer.toHexString(actual)
                                + " is not near "
                                + Integer.toHexString(expected));
            }
        }
    }

    /** {@link #assertSameLook} for flat ground, where colors barely change. */
    static void assertSameLook(int expected, int actual, String message) {
        assertSameLook(expected, actual, FLAT_TOLERANCE, message);
    }

    /** A map-like image: noisy fields and a lake, lit spots, and an unexplored diagonal edge. */
    private static int[] mapLike(long seed) {
        Random random = new Random(seed);
        int[] argb = new int[SIDE * SIDE];
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                if (x + y * 0.7 > 600) continue; // unexplored
                boolean lake = Math.hypot(x - 150, y - 200) < 60;
                int base = lake ? 0x3F76E4 : 0x7FB238;
                int noise = random.nextInt(9) - 4;
                int r = Math.clamp(((base >>> 16) & 0xFF) + noise, 0, 255);
                int g = Math.clamp(((base >>> 8) & 0xFF) + noise, 0, 255);
                int b = Math.clamp((base & 0xFF) + noise, 0, 255);
                int alpha = (x % 37 == 0 && y % 41 == 0) ? 200 + random.nextInt(56) : 128;
                argb[y * SIDE + x] = alpha << 24 | r << 16 | g << 8 | b;
            }
        }
        return argb;
    }

    private static double psnr(int[] expected, int[] actual) {
        double se = 0;
        long n = 0;
        for (int i = 0; i < expected.length; i++) {
            if ((expected[i] >>> 24) == 0) continue;
            for (int shift = 0; shift <= 16; shift += 8) {
                int d = ((expected[i] >>> shift) & 0xFF) - ((actual[i] >>> shift) & 0xFF);
                se += d * d;
            }
            n += 3;
        }
        return 10 * Math.log10(255.0 * 255.0 / (se / n));
    }

    @Test
    void alphaIsExactAndColorsStayNear() throws IOException {
        int[] argb = mapLike(1);
        Path file = tempDir.resolve("t.3.-4.ulod");
        MapTile.writeLodFile(file, 1, 3, -4, argb, 0x1234);
        int[] back = MapTile.readLodFile(file, 1, 3, -4, 0x1234);
        for (int i = 0; i < argb.length; i++) {
            assertEquals(argb[i] >>> 24, back[i] >>> 24, "alpha (light) of pixel " + i);
            if ((argb[i] >>> 24) == 0) assertEquals(0, back[i], "empty pixel " + i);
        }
        assertTrue(psnr(argb, back) > 35, "PSNR " + psnr(argb, back));
        // A sixth of the raw image or less.
        assertTrue(Files.size(file) < SIDE * SIDE * 4 / 6, "size " + Files.size(file));
    }

    @Test
    void flatColorsComeBackAlmostExactly() throws IOException {
        int[] argb = new int[SIDE * SIDE];
        Arrays.fill(argb, 0x80336699);
        // A lit band, ending on a JPEG block's edge: every block is flat.
        Arrays.fill(argb, 0, SIDE * 96, 0xFF7FB238);
        Path file = tempDir.resolve("flat.ulod");
        MapTile.writeLodFile(file, 2, 0, 0, argb);
        int[] back = MapTile.readLodFile(file, 2, 0, 0);
        for (int i = 0; i < argb.length; i += 97) assertSameLook(argb[i], back[i], "pixel " + i);
    }

    @Test
    void explorationEdgesKeepTheirColorsWithoutHalos() throws IOException {
        // Explored ground ending mid-block on a jagged line, unexplored (empty) beyond.
        int color = 0x80C2B280;
        int[] argb = new int[SIDE * SIDE];
        for (int y = 0; y < SIDE; y++) {
            int edge = 203 + (y * 7 % 13);
            for (int x = 0; x < edge; x++) argb[y * SIDE + x] = color;
        }
        Path file = tempDir.resolve("edge.ulod");
        MapTile.writeLodFile(file, 1, 0, 0, argb);
        int[] back = MapTile.readLodFile(file, 1, 0, 0);
        for (int y = 0; y < SIDE; y++) {
            int edge = 203 + (y * 7 % 13);
            for (int x = edge - 4; x < edge + 4; x++) {
                int i = y * SIDE + x;
                assertSameLook(argb[i], back[i], "pixel " + x + "," + y);
            }
        }
    }

    @Test
    void bleedingFillsBlocksAroundDrawnPixelsAndTheRestWithTheirMean() {
        int[] argb = new int[SIDE * SIDE];
        argb[100 * SIDE + 100] = 0x80FF0000;
        argb[300 * SIDE + 300] = 0x800000FF;
        int[] rgb = LodImages.bleed(argb);
        assertEquals(0xFF0000, rgb[100 * SIDE + 100]);
        // Within reach, the neighbor's color; out of reach, the mean of what is drawn.
        assertEquals(0xFF0000, rgb[116 * SIDE + 84]);
        assertEquals(0x0000FF, rgb[300 * SIDE + 315]);
        assertEquals(0x7F007F, rgb[0]);
        assertEquals(0x7F007F, rgb[200 * SIDE + 200]);
        // Nothing drawn: nothing to bleed.
        assertArrayEquals(new int[SIDE * SIDE], LodImages.bleed(new int[SIDE * SIDE]));
        // Fully explored: every pixel keeps its RGB without alpha, taking the fast path.
        int[] full = new int[SIDE * SIDE];
        Arrays.fill(full, 0xC0123456);
        int[] fullRgb = LodImages.bleed(full);
        assertEquals(0x123456, fullRgb[0]);
        assertEquals(0x123456, fullRgb[fullRgb.length - 1]);
    }

    @Test
    void oversizedLodFilesAreRefusedBeforeReadingIntoMemory() throws IOException {
        Path huge = tempDir.resolve("huge.ulod");
        try (var raf = new java.io.RandomAccessFile(huge.toFile(), "rw")) {
            raf.setLength(9L << 20);
        }
        assertThrows(IOException.class, () -> MapTile.readLodFile(huge, 1, 0, 0));
    }

    @Test
    void emptyImagesNeedNoColors() throws IOException {
        Path file = tempDir.resolve("empty.ulod");
        MapTile.writeLodFile(file, 5, 0, 0, new int[SIDE * SIDE]);
        assertArrayEquals(new int[SIDE * SIDE], MapTile.readLodFile(file, 5, 0, 0));
        assertTrue(Files.size(file) < 1024, "size " + Files.size(file));
    }

    @Test
    void imagesOfOtherVersionsOrPalettesAreStale() throws IOException {
        int[] argb = mapLike(2);
        Path file = tempDir.resolve("t.0.0.ulod");
        MapTile.writeLodFile(file, 1, 0, 0, argb, 7);
        assertThrows(MapTile.StaleLodException.class, () -> MapTile.readLodFile(file, 1, 0, 0, 8));
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer.wrap(bytes).putInt(4, MapTile.LOD_VERSION + 1);
        Files.write(file, bytes);
        assertThrows(MapTile.StaleLodException.class, () -> MapTile.readLodFile(file, 1, 0, 0, 7));

        // As versions before these JPEG images saved them: the raw image, compressed whole.
        writeLegacyLod(file, 1, 0, 0, MapTile.LOD_VERSION, 7, argb);
        assertThrows(MapTile.StaleLodException.class, () -> MapTile.readLodFile(file, 1, 0, 0, 7));
    }

    /** Writes a LOD image as Pocket 1.0 to 1.3 did: GZIP over the header and the raw image. */
    static void writeLegacyLod(
            Path file, int level, int tx, int tz, int version, int signature, int[] argb)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(0x554C4F44);
            out.writeInt(version);
            out.writeByte(level);
            out.writeInt(tx);
            out.writeInt(tz);
            out.writeInt(signature);
            for (int p : argb) out.writeInt(p);
        }
        Files.write(file, bytes.toByteArray());
    }

    @Test
    void truncatedOrDamagedImagesAreRefused() throws IOException {
        int[] argb = mapLike(3);
        Path file = tempDir.resolve("t.1.1.ulod");
        MapTile.writeLodFile(file, 3, 1, 1, argb);
        byte[] bytes = Files.readAllBytes(file);
        Path bad = tempDir.resolve("bad.ulod");
        for (int length = 0; length < bytes.length; length += 1 + length / 50) {
            Files.write(bad, Arrays.copyOf(bytes, length));
            assertThrows(
                    IOException.class, () -> MapTile.readLodFile(bad, 3, 1, 1), "length " + length);
        }
        Files.write(bad, Arrays.copyOf(bytes, bytes.length + 1));
        assertThrows(IOException.class, () -> MapTile.readLodFile(bad, 3, 1, 1));
        // Any flipped bit past the header fails the checksum.
        Random random = new Random(5);
        for (int round = 0; round < 200; round++) {
            byte[] flipped = bytes.clone();
            int bit = 8 * 21 + random.nextInt((bytes.length - 21) * 8);
            flipped[bit >>> 3] ^= (byte) (1 << (bit & 7));
            Files.write(bad, flipped);
            assertThrows(IOException.class, () -> MapTile.readLodFile(bad, 3, 1, 1));
        }
    }

    @Test
    void corruptContentBehindAValidChecksumOnlyThrowsIOException() throws IOException {
        int[] argb = mapLike(4);
        Path file = tempDir.resolve("t.2.2.ulod");
        MapTile.writeLodFile(file, 2, 2, 2, argb);
        byte[] bytes = Files.readAllBytes(file);
        Path bad = tempDir.resolve("bad.ulod");
        Random random = new Random(6);
        for (int round = 0; round < 400; round++) {
            byte[] mutated = bytes.clone();
            int edits = 1 + random.nextInt(3);
            for (int i = 0; i < edits; i++) {
                int at = 21 + random.nextInt(mutated.length - 25);
                mutated[at] = (byte) random.nextInt(256);
            }
            // Re-signed, so the lengths, the alpha plane and the JPEG themselves are checked.
            CRC32 crc = new CRC32();
            crc.update(mutated, 0, mutated.length - 4);
            ByteBuffer.wrap(mutated).putInt(mutated.length - 4, (int) crc.getValue());
            Files.write(bad, mutated);
            try {
                MapTile.readLodFile(bad, 2, 2, 2);
            } catch (IOException expected) {
                // Rejected cleanly.
            } catch (RuntimeException exception) {
                fail(
                        "Decoding "
                                + HexFormat.of().formatHex(mutated, 0, 64)
                                + "... threw "
                                + exception,
                        exception);
            }
        }
    }
}
