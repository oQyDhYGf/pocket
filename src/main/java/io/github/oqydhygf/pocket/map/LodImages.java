package io.github.oqydhygf.pocket.map;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.plugins.jpeg.JPEGImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Compresses the zoomed-out map images (LOD tiles): each pixel's alpha (empty, or the light it
 * keeps; see {@link SurfaceData#rasterizeChunkArgb}) losslessly on its own, and its color as a
 * JPEG.
 *
 * <p>Nearly every alpha is either 0 (unexplored) or unlit, so the alpha plane deflates to almost
 * nothing, and staying exact it keeps where the map ends and what is lit. The colors take a JPEG at
 * full color resolution (chroma subsampling washed out one-pixel paths and rails) of only the
 * blocks holding explored pixels, about a sixth the size of the raw image. Before that, explored
 * colors are spread over the unexplored pixels around them, far enough to fill any JPEG block they
 * share, so no dark ring shows where the map ends.
 *
 * <p>Only the JDK's own JPEG codec is used, through memory streams (never ImageIO's disk cache).
 * Codecs, JPEG metadata, and bleed scratch buffers are reused per thread so encoding and decoding
 * do not rebuild XML metadata trees or allocate megabytes of temporary arrays on every tile.
 */
final class LodImages {
    static final int SIDE = MapTile.TILE_PIXELS;
    static final int PIXELS = SIDE * SIDE;
    private static final float JPEG_QUALITY = 0.85f;
    // Far enough to fill every 8×8 (and 16×16) JPEG block that holds an explored pixel.
    private static final int BLEED = 16;
    private static final String JPEG_METADATA = "javax_imageio_jpeg_image_1.0";

    // The larger fields are made on first use, so a thread that only reads images never holds
    // what writing them needs (and the other way around).
    private static final class Scratch {
        byte @Nullable [] alphaBuf;
        final byte[] deflateOut = new byte[8192];
        @Nullable Deflater deflater;
        @Nullable Inflater inflater;
        byte @Nullable [] ring;
        int @Nullable [] frontier;
        int @Nullable [] next;
        @Nullable ImageWriter writer;
        @Nullable ImageWriteParam writeParam;
        @Nullable IIOMetadata writeMetadata;
        @Nullable ImageReader reader;

        byte[] alphaBuf() {
            if (alphaBuf == null) alphaBuf = new byte[PIXELS];
            return alphaBuf;
        }

        Deflater deflater() {
            if (deflater == null) deflater = new Deflater(Deflater.BEST_COMPRESSION);
            return deflater;
        }

        Inflater inflater() {
            if (inflater == null) inflater = new Inflater();
            return inflater;
        }

        byte[] ring() {
            if (ring == null) ring = new byte[PIXELS];
            return ring;
        }

        int[] frontier() {
            if (frontier == null) frontier = new int[PIXELS];
            return frontier;
        }

        int[] next() {
            if (next == null) next = new int[PIXELS];
            return next;
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private LodImages() {}

    /** The alpha plane of an image (each pixel's alpha byte), deflated. */
    static byte[] deflateAlpha(int[] argb) {
        Scratch sc = SCRATCH.get();
        byte[] alpha = sc.alphaBuf();
        for (int i = 0; i < PIXELS; i++) alpha[i] = (byte) (argb[i] >>> 24);
        Deflater deflater = sc.deflater();
        deflater.reset();
        deflater.setInput(alpha);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = sc.deflateOut;
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf));
        return out.toByteArray();
    }

    /**
     * Inflates an alpha plane, which must hold exactly one byte per pixel (the array returned has
     * one more, always 0).
     */
    static byte[] inflateAlpha(byte[] data, int off, int len) throws IOException {
        byte[] alpha = new byte[PIXELS + 1];
        Inflater inflater = SCRATCH.get().inflater();
        inflater.reset();
        try {
            inflater.setInput(data, off, len);
            int n = 0;
            while (!inflater.finished()) {
                if (n == alpha.length) throw new IOException("LOD alpha plane is too long");
                int got = inflater.inflate(alpha, n, alpha.length - n);
                if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw new IOException("Truncated LOD alpha plane");
                }
                n += got;
            }
            if (n != PIXELS || inflater.getRemaining() != 0) {
                throw new IOException("LOD alpha plane of the wrong size");
            }
            return alpha;
        } catch (DataFormatException exception) {
            throw new IOException("Corrupt LOD alpha plane", exception);
        }
    }

    /**
     * The JPEG blocks holding an image's drawn pixels: the bounds {@code x0, y0, x1, y1} (x1 and y1
     * exclusive) of those pixels, widened to whole 8-pixel blocks; {@code null} when none are
     * drawn. Only that much of the image is encoded: an image barely explored pays for the blocks
     * it uses, not for every flat one around them.
     */
    static int @Nullable [] drawnBlocks(int[] argb) {
        int minX = SIDE;
        int minY = SIDE;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < SIDE; y++) {
            int row = y * SIDE;
            for (int x = 0; x < SIDE; x++) {
                if ((argb[row + x] & 0xFF000000) == 0) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                maxY = y;
            }
        }
        if (maxX < 0) return null;
        return new int[] {minX & ~7, minY & ~7, (maxX + 8) & ~7, (maxY + 8) & ~7};
    }

    /**
     * The colors of an image (RGB, no alpha) with its drawn ones spread over the empty pixels
     * around them: ring by ring, out to {@value #BLEED} pixels, each new pixel the mean of its
     * neighbors already filled, and every pixel further away the mean drawn color.
     */
    static int[] bleed(int[] argb) {
        int[] rgb = new int[PIXELS];
        int empty = 0;
        for (int i = 0; i < PIXELS; i++) {
            int p = argb[i];
            if ((p & 0xFF000000) == 0) {
                empty++;
            } else {
                rgb[i] = p & 0xFFFFFF;
            }
        }
        // Fully explored or completely empty: nothing to bleed.
        if (empty == 0 || empty == PIXELS) return rgb;
        Scratch sc = SCRATCH.get();
        byte[] ring = sc.ring();
        int[] frontier = sc.frontier();
        int[] next = sc.next();
        long r = 0;
        long g = 0;
        long b = 0;
        int drawn = 0;
        for (int i = 0; i < PIXELS; i++) {
            int p = argb[i];
            if ((p & 0xFF000000) == 0) {
                ring[i] = Byte.MAX_VALUE;
            } else {
                ring[i] = 0;
                r += (p >>> 16) & 0xFF;
                g += (p >>> 8) & 0xFF;
                b += p & 0xFF;
                drawn++;
            }
        }
        // Seed the first frontier only with drawn pixels that actually touch an empty pixel,
        // skipping interior pixels that cannot discover any new ring-1 cells.
        int count = 0;
        for (int y = 0; y < SIDE; y++) {
            int row = y * SIDE;
            if (y == 0 || y == SIDE - 1) {
                for (int x = 0; x < SIDE; x++) {
                    int i = row + x;
                    if (ring[i] == 0) frontier[count++] = i;
                }
            } else {
                if (ring[row] == 0) frontier[count++] = row;
                for (int x = 1; x < SIDE - 1; x++) {
                    int i = row + x;
                    if (ring[i] != 0) continue;
                    if ((ring[i - 1]
                                    | ring[i + 1]
                                    | ring[i - SIDE]
                                    | ring[i + SIDE]
                                    | ring[i - SIDE - 1]
                                    | ring[i - SIDE + 1]
                                    | ring[i + SIDE - 1]
                                    | ring[i + SIDE + 1])
                            != 0) {
                        frontier[count++] = i;
                    }
                }
                if (ring[row + SIDE - 1] == 0) frontier[count++] = row + SIDE - 1;
            }
        }
        for (int d = 1; d <= BLEED && count > 0; d++) {
            int found = 0;
            for (int k = 0; k < count; k++) {
                int i = frontier[k];
                int x = i & (SIDE - 1);
                int y = i / SIDE;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= SIDE) continue;
                    int rRow = yy * SIDE;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= SIDE) continue;
                        int j = rRow + xx;
                        if (ring[j] == Byte.MAX_VALUE) {
                            ring[j] = (byte) d;
                            next[found++] = j;
                        }
                    }
                }
            }
            for (int k = 0; k < found; k++) {
                int j = next[k];
                int x = j & (SIDE - 1);
                int y = j / SIDE;
                int sr = 0;
                int sg = 0;
                int sb = 0;
                int n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= SIDE) continue;
                    int rRow = yy * SIDE;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= SIDE) continue;
                        int q = rRow + xx;
                        if (ring[q] >= d) continue;
                        int c = rgb[q];
                        sr += (c >>> 16) & 0xFF;
                        sg += (c >>> 8) & 0xFF;
                        sb += c & 0xFF;
                        n++;
                    }
                }
                rgb[j] = (sr / n) << 16 | (sg / n) << 8 | (sb / n);
            }
            int[] swap = frontier;
            frontier = next;
            next = swap;
            count = found;
        }
        if (drawn > 0) {
            int mean = (int) (r / drawn) << 16 | (int) (g / drawn) << 8 | (int) (b / drawn);
            for (int i = 0; i < PIXELS; i++) {
                if (ring[i] == Byte.MAX_VALUE) rgb[i] = mean;
            }
        }
        return rgb;
    }

    private static void ensureWriter(Scratch sc) throws IOException {
        if (sc.writer != null) return;
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("No JPEG encoder");
        ImageWriter writer = writers.next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(JPEG_QUALITY);
        if (param instanceof JPEGImageWriteParam jpegParam) {
            jpegParam.setOptimizeHuffmanTables(true);
        }
        ImageTypeSpecifier type =
                ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_RGB);
        IIOMetadata metadata = writer.getDefaultImageMetadata(type, param);
        // Every component at full resolution: map colors change from one pixel to the next.
        Element tree = (Element) metadata.getAsTree(JPEG_METADATA);
        NodeList components = tree.getElementsByTagName("componentSpec");
        for (int i = 0; i < components.getLength(); i++) {
            Element component = (Element) components.item(i);
            component.setAttribute("HsamplingFactor", "1");
            component.setAttribute("VsamplingFactor", "1");
        }
        metadata.setFromTree(JPEG_METADATA, tree);
        sc.writer = writer;
        sc.writeParam = param;
        sc.writeMetadata = metadata;
    }

    private static ImageReader ensureReader(Scratch sc) throws IOException {
        if (sc.reader != null) return sc.reader;
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("jpeg");
        if (!readers.hasNext()) throw new IOException("No JPEG decoder");
        sc.reader = readers.next();
        return sc.reader;
    }

    /**
     * Encodes the {@code width × height} colors of {@code rgb} (a {@value #SIDE}-square image) from
     * {@code (x0, y0)} as a JPEG at full color resolution.
     */
    static byte[] encodeJpeg(int[] rgb, int x0, int y0, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height; y++) {
            System.arraycopy(rgb, (y0 + y) * SIDE + x0, pixels, y * width, width);
        }
        Scratch sc = SCRATCH.get();
        ensureWriter(sc);
        ImageWriter writer = sc.writer;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 * 1024);
        boolean ok = false;
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, sc.writeMetadata), sc.writeParam);
            ok = true;
            return bytes.toByteArray();
        } finally {
            writer.setOutput(null);
            if (!ok) {
                writer.dispose();
                sc.writer = null;
                sc.writeParam = null;
                sc.writeMetadata = null;
            }
        }
    }

    /**
     * Decodes a JPEG into {@code rgb} (a {@value #SIDE}-square image, colors only) from {@code (x0,
     * y0)}, where it must fit.
     */
    static void decodeJpeg(byte[] data, int off, int len, int[] rgb, int x0, int y0)
            throws IOException {
        Scratch sc = SCRATCH.get();
        ImageReader reader = ensureReader(sc);
        boolean ok = false;
        try (MemoryCacheImageInputStream in =
                new MemoryCacheImageInputStream(new ByteArrayInputStream(data, off, len))) {
            reader.setInput(in, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width < 1 || height < 1 || x0 + width > SIDE || y0 + height > SIDE) {
                throw new IOException("LOD image does not fit its tile");
            }
            BufferedImage image = reader.read(0);
            if (image.getType() == BufferedImage.TYPE_3BYTE_BGR) {
                byte[] bgr = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
                for (int y = 0, j = 0; y < height; y++) {
                    int row = (y0 + y) * SIDE + x0;
                    for (int x = 0; x < width; x++, j += 3) {
                        rgb[row + x] =
                                (bgr[j + 2] & 0xFF) << 16
                                        | (bgr[j + 1] & 0xFF) << 8
                                        | (bgr[j] & 0xFF);
                    }
                }
            } else {
                for (int y = 0; y < height; y++) {
                    int row = (y0 + y) * SIDE + x0;
                    image.getRGB(0, y, width, 1, rgb, row, width);
                    // Colors only, as above: getRGB gives each pixel a full alpha.
                    for (int x = 0; x < width; x++) rgb[row + x] &= 0xFFFFFF;
                }
            }
            ok = true;
        } catch (RuntimeException exception) {
            // A damaged JPEG can trip the decoder in ways it does not report as I/O errors.
            throw new IOException("Corrupt LOD image", exception);
        } finally {
            reader.setInput(null);
            if (!ok) {
                reader.dispose();
                sc.reader = null;
            }
        }
    }
}
