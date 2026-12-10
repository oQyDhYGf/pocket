package io.github.oqydhygf.pocket.map;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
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
 */
final class LodImages {
    static final int SIDE = MapTile.TILE_PIXELS;
    static final int PIXELS = SIDE * SIDE;
    private static final float JPEG_QUALITY = 0.85f;
    // Far enough to fill every 8×8 (and 16×16) JPEG block that holds an explored pixel.
    private static final int BLEED = 16;
    private static final String JPEG_METADATA = "javax_imageio_jpeg_image_1.0";

    private LodImages() {}

    /** The alpha plane of an image (each pixel's alpha byte), deflated. */
    static byte[] deflateAlpha(int[] argb) {
        byte[] alpha = new byte[PIXELS];
        for (int i = 0; i < PIXELS; i++) alpha[i] = (byte) (argb[i] >>> 24);
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(alpha);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[8192];
            while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf));
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    /**
     * Inflates an alpha plane, which must hold exactly one byte per pixel (the array returned has
     * one more, always 0).
     */
    static byte[] inflateAlpha(byte[] data, int off, int len) throws IOException {
        byte[] alpha = new byte[PIXELS + 1];
        Inflater inflater = new Inflater();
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
        } finally {
            inflater.end();
        }
    }

    /**
     * The JPEG blocks holding an image's drawn pixels: the bounds {@code x0, y0, x1, y1} (x1 and y1
     * exclusive) of those pixels, widened to whole 8-pixel blocks; {@code null} when none are
     * drawn. Only that much of the image is encoded: an image barely explored pays for the blocks
     * it uses, not for every flat one around them.
     */
    static int @org.jspecify.annotations.Nullable [] drawnBlocks(int[] argb) {
        int minX = SIDE, minY = SIDE, maxX = -1, maxY = -1;
        for (int y = 0; y < SIDE; y++) {
            int row = y * SIDE;
            for (int x = 0; x < SIDE; x++) {
                if ((argb[row + x] & 0xFF000000) == 0) continue;
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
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
        byte[] ring = new byte[PIXELS];
        Arrays.fill(ring, Byte.MAX_VALUE);
        int[] frontier = new int[PIXELS];
        int[] next = new int[PIXELS];
        int count = 0;
        long r = 0, g = 0, b = 0;
        for (int i = 0; i < PIXELS; i++) {
            int p = argb[i];
            if ((p & 0xFF000000) == 0) continue;
            ring[i] = 0;
            frontier[count++] = i;
            r += (p >>> 16) & 0xFF;
            g += (p >>> 8) & 0xFF;
            b += p & 0xFF;
        }
        int drawn = count;
        for (int d = 1; d <= BLEED && count > 0; d++) {
            int found = 0;
            for (int k = 0; k < count; k++) {
                int i = frontier[k];
                int x = i & (SIDE - 1);
                int y = i / SIDE;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= SIDE) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= SIDE) continue;
                        int j = yy * SIDE + xx;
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
                int sr = 0, sg = 0, sb = 0, n = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= SIDE) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= SIDE) continue;
                        int q = yy * SIDE + xx;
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
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("No JPEG encoder");
        ImageWriter writer = writers.next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            if (param instanceof JPEGImageWriteParam jpegParam) {
                jpegParam.setOptimizeHuffmanTables(true);
            }
            IIOMetadata metadata =
                    writer.getDefaultImageMetadata(new ImageTypeSpecifier(image), param);
            // Every component at full resolution: map colors change from one pixel to the next.
            Element tree = (Element) metadata.getAsTree(JPEG_METADATA);
            NodeList components = tree.getElementsByTagName("componentSpec");
            for (int i = 0; i < components.getLength(); i++) {
                Element component = (Element) components.item(i);
                component.setAttribute("HsamplingFactor", "1");
                component.setAttribute("VsamplingFactor", "1");
            }
            metadata.setFromTree(JPEG_METADATA, tree);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 * 1024);
            try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
                writer.setOutput(out);
                writer.write(null, new IIOImage(image, null, metadata), param);
            }
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    /**
     * Decodes a JPEG into {@code rgb} (a {@value #SIDE}-square image, colors only) from {@code (x0,
     * y0)}, where it must fit.
     */
    static void decodeJpeg(byte[] data, int off, int len, int[] rgb, int x0, int y0)
            throws IOException {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("jpeg");
        if (!readers.hasNext()) throw new IOException("No JPEG decoder");
        ImageReader reader = readers.next();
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
        } catch (RuntimeException exception) {
            // A damaged JPEG can trip the decoder in ways it does not report as I/O errors.
            throw new IOException("Corrupt LOD image", exception);
        } finally {
            reader.dispose();
        }
    }
}
