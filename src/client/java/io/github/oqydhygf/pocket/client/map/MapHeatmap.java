package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntMaps;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * A density image of the blocks found by saved scans, drawn over the dimmed 2D map. Counts are
 * binned into 4×4-block cells (coarser for huge areas), softened with a blur, scaled
 * logarithmically and colored like something glowing hot: a faint deep red where few blocks were
 * found, through orange and amber, to a pale yellow where the most were. Lightness rises steadily
 * along the ramp, so the order reads at a glance (and for colorblind players too). Rebuilt when
 * scan results change, at most once a second.
 */
public final class MapHeatmap {
    private static final int BASE_CELL_SHIFT = 2;
    static final int MAX_SIZE = 1024;
    private static final int PAD = 5;
    private static final long MIN_REBUILD_NANOS = 1_000_000_000L;

    /**
     * Sequential "hot" ramp for the dimmed map, low to high density: OKLab lightness 36, 48, 61,
     * 73, 85, 96, so each step is as much brighter as the last.
     */
    private static final int[] RAMP = {0x6E1423, 0xA8261F, 0xDE4B12, 0xF7880F, 0xFFC43D, 0xFFF1B3};

    private GpuTexture texture;
    private GpuTextureView view;
    private int width;
    private int height;
    private int cellShift = BASE_CELL_SHIFT;
    private int originCellX;
    private int originCellZ;
    private String builtDimension;
    private String builtScan;
    private long builtRevision = Long.MIN_VALUE;
    private long builtAtNanos;
    private long total;
    private @Nullable BlockScanner source;

    /** Brings the image up to date with the scans of {@code dimension} ({@code scanId} or all). */
    public void update(BlockScanner scans, String dimension, @Nullable String scanId) {
        source = scans;
        update(
                scans.revision(),
                dimension,
                scanId,
                System.nanoTime(),
                () -> scans.heatCells(dimension, scanId, BASE_CELL_SHIFT));
    }

    /**
     * Rebuilds from {@code cells} when the scans changed since the last build, at most once a
     * second for the same source; returns whether it did.
     */
    boolean update(
            long revision,
            String dimension,
            @Nullable String scanId,
            long now,
            Supplier<Long2IntMap> cells) {
        boolean sameSource =
                Objects.equals(dimension, builtDimension) && Objects.equals(scanId, builtScan);
        if (sameSource && revision == builtRevision) return false;
        if (sameSource
                && builtRevision != Long.MIN_VALUE
                && now - builtAtNanos < MIN_REBUILD_NANOS) {
            return false;
        }
        builtDimension = dimension;
        builtScan = scanId;
        builtRevision = revision;
        builtAtNanos = now;
        rebuild(cells.get());
        return true;
    }

    /** Forces the next {@link #update} to rebuild. */
    public void invalidate() {
        builtRevision = Long.MIN_VALUE;
    }

    public @Nullable GpuTextureView view() {
        return view == null || view.isClosed() ? null : view;
    }

    public long total() {
        return total;
    }

    public double minWorldX() {
        return (double) originCellX * (1 << cellShift);
    }

    public double minWorldZ() {
        return (double) originCellZ * (1 << cellShift);
    }

    public double maxWorldX() {
        return (double) (originCellX + width) * (1 << cellShift);
    }

    public double maxWorldZ() {
        return (double) (originCellZ + height) * (1 << cellShift);
    }

    /** Opacity at density {@code t}: fades in from nothing, nearly solid at the peak. */
    static double alpha(double t) {
        double edge = Math.min(1.0, t / 0.2);
        return edge * (0.45 + 0.5 * t);
    }

    /** The ramp color with its opacity at {@code t}, as drawn on the map (for the legend). */
    public static int displayColor(double t) {
        int a = (int) Math.round(255 * alpha(Math.max(t, 0.2)));
        return (a << 24) | (rampColor(t) & 0xFFFFFF);
    }

    /** Ramp color (opaque RGB) at {@code t} in [0, 1]. */
    public static int rampColor(double t) {
        double scaled = Math.clamp(t, 0.0, 1.0) * (RAMP.length - 1);
        int i = Math.min(RAMP.length - 2, (int) Math.floor(scaled));
        double f = scaled - i;
        int a = RAMP[i];
        int b = RAMP[i + 1];
        int r = (int) Math.round(((a >> 16) & 0xFF) * (1 - f) + ((b >> 16) & 0xFF) * f);
        int g = (int) Math.round(((a >> 8) & 0xFF) * (1 - f) + ((b >> 8) & 0xFF) * f);
        int bl = (int) Math.round((a & 0xFF) * (1 - f) + (b & 0xFF) * f);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private void rebuild(Long2IntMap cells) {
        total = 0;
        if (cells.isEmpty()) {
            // Only the image goes: the build stays current, so an empty result is throttled too.
            freeTexture();
            return;
        }
        Layout layout = layout(cells);
        int w = layout.width();
        int h = layout.height();
        float[] grid = new float[w * h];
        for (Long2IntMap.Entry entry : Long2IntMaps.fastIterable(layout.cells())) {
            long key = entry.getLongKey();
            int gx = ChunkPos.getX(key) - layout.originX();
            int gz = ChunkPos.getZ(key) - layout.originZ();
            int count = entry.getIntValue();
            grid[gz * w + gx] = count;
            total += count;
        }
        // Three 3×3 box passes approximate a Gaussian: soft round glow, clusters still distinct.
        float[] scratch = new float[grid.length];
        for (int pass = 0; pass < 3; pass++) blur(grid, scratch, w, h);
        float max = 0;
        for (float v : grid) max = Math.max(max, v);
        double logMax = Math.log1p(max);
        NativeImage image = new NativeImage(w, h, false);
        try {
            for (int z = 0; z < h; z++) {
                for (int x = 0; x < w; x++) {
                    float v = grid[z * w + x];
                    if (v <= 0.01f || logMax <= 0) {
                        image.setPixel(x, z, 0);
                        continue;
                    }
                    double t = Math.log1p(v) / logMax;
                    // Fades in from transparent, so the area's edge never shows a hard border.
                    int alpha = (int) Math.round(255 * alpha(t));
                    image.setPixel(x, z, (alpha << 24) | (rampColor(t) & 0xFFFFFF));
                }
            }
            ensureTexture(w, h);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, image);
        } finally {
            image.close();
        }
        cellShift = BASE_CELL_SHIFT + layout.coarsening();
        originCellX = layout.originX();
        originCellZ = layout.originZ();
    }

    /**
     * Where the counted cells go in the image: merged into 2×2 cells {@code coarsening} times, as
     * often as it takes to fit {@link #MAX_SIZE} on both axes, with {@link #PAD} empty cells around
     * them for the glow. {@code originX}/{@code originZ} is the image's first cell.
     */
    record Layout(
            int coarsening, int originX, int originZ, int width, int height, Long2IntMap cells) {}

    static Layout layout(Long2IntMap cells) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : cells.keySet()) {
            int x = ChunkPos.getX(key);
            int z = ChunkPos.getZ(key);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        // Merging halves the bounds as well, so how often to merge follows from them alone.
        int k = 0;
        while (span(minX, maxX, k) > MAX_SIZE || span(minZ, maxZ, k) > MAX_SIZE) k++;
        if (k > 0) {
            Long2IntOpenHashMap coarser = new Long2IntOpenHashMap();
            for (Long2IntMap.Entry entry : Long2IntMaps.fastIterable(cells)) {
                long key = entry.getLongKey();
                coarser.addTo(
                        ChunkPos.pack(ChunkPos.getX(key) >> k, ChunkPos.getZ(key) >> k),
                        entry.getIntValue());
            }
            cells = coarser;
        }
        return new Layout(
                k,
                (minX >> k) - PAD,
                (minZ >> k) - PAD,
                (int) span(minX, maxX, k),
                (int) span(minZ, maxZ, k),
                cells);
    }

    /** Image size along one axis for cells {@code min..max} merged {@code k} times, padded. */
    private static long span(int min, int max, int k) {
        return (long) (max >> k) - (min >> k) + 1 + PAD * 2;
    }

    /** One 3×3 box blur pass over {@code grid}, in place ({@code scratch} is working space). */
    private static void blur(float[] grid, float[] scratch, int w, int h) {
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                float sum = 0;
                for (int dx = -1; dx <= 1; dx++) {
                    int sx = x + dx;
                    if (sx >= 0 && sx < w) sum += grid[z * w + sx];
                }
                scratch[z * w + x] = sum / 3f;
            }
        }
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                float sum = 0;
                for (int dz = -1; dz <= 1; dz++) {
                    int sz = z + dz;
                    if (sz >= 0 && sz < h) sum += scratch[sz * w + x];
                }
                grid[z * w + x] = sum / 3f;
            }
        }
    }

    private void ensureTexture(int w, int h) {
        if (texture != null && !texture.isClosed() && width == w && height == h) return;
        freeTexture();
        var device = RenderSystem.getDevice();
        texture =
                device.createTexture(
                        () -> "pocket map heatmap",
                        GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.RGBA8_UNORM,
                        w,
                        h,
                        1,
                        1);
        view = device.createTextureView(texture);
        width = w;
        height = h;
    }

    /** Frees the GPU image and the scans' kept counts; the next {@link #update} draws it again. */
    public void close() {
        builtRevision = Long.MIN_VALUE;
        freeTexture();
        if (source != null) source.releaseHeatCells();
        source = null;
    }

    private void freeTexture() {
        if (view != null && !view.isClosed()) view.close();
        if (texture != null && !texture.isClosed()) texture.close();
        view = null;
        texture = null;
        width = 0;
        height = 0;
    }
}
