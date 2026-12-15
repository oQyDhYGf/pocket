package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntMaps;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * A density image of the blocks found by saved scans, drawn over the dimmed 2D map. Counts are
 * binned into 4×4-block cells (coarser the farther the map is zoomed out), and every cell glows
 * around itself. The glow is scaled logarithmically from a single block up to the highest value in
 * the dimension, so a lone block shows the same however much lies elsewhere, and colored like
 * something glowing hot: red where few blocks were found, through orange and amber, to a pale
 * yellow where the most were. Lightness rises steadily along that ramp, so the order reads at a
 * glance (and for colorblind players too). The player may choose a ramp from blue through green and
 * yellow to red instead.
 *
 * <p>The glow falls off at a steady rate, which on the logarithmic scale gives each color a ring as
 * wide as the others: a lone block is a small dot, and the more blocks a place holds the farther
 * its rings reach.
 *
 * <p>The image covers the part of the map on screen and a margin around it, not every scan there
 * is: scans far apart would otherwise share one image too coarse to show any of them. It is drawn
 * again when the view leaves it, and recounted when scan results change, at most once a second.
 */
public final class MapHeatmap {
    private static final int BASE_CELL_SHIFT = 2;
    static final int MAX_SIZE = 1024;

    /** How many cells a cell's glow reaches, and how many empty ones surround the image for it. */
    static final int PAD = 24;

    /** How far past the view the image reaches on each side, as a share of the view's size. */
    private static final double MARGIN = 0.25;

    /** How many cells it takes the glow to fall to 1/e of what it is. */
    private static final double RING_WIDTH = 1.2;

    /**
     * The glow of one block {@code dx}, {@code dz} cells away, at {@code (dz + PAD) * GLOW_SIDE +
     * dx + PAD}: 1 in its own cell, rounded off there so that it has no sharp tip.
     */
    private static final float[] GLOW = new float[(2 * PAD + 1) * (2 * PAD + 1)];

    private static final int GLOW_SIDE = 2 * PAD + 1;

    /** What the glow of a block comes to over all the cells around it. */
    private static final double GLOW_SUM;

    static {
        double sum = 0;
        for (int dz = -PAD; dz <= PAD; dz++) {
            for (int dx = -PAD; dx <= PAD; dx++) {
                double glow = Math.exp(-(Math.sqrt(dx * dx + dz * dz + 1.0) - 1.0) / RING_WIDTH);
                GLOW[(dz + PAD) * GLOW_SIDE + dx + PAD] = (float) glow;
                sum += glow;
            }
        }
        GLOW_SUM = sum;
    }

    /** Glow under this share of one block's is not drawn, nor spread any farther. */
    private static final double FAINTEST = 0.01;

    /** The glow of a fifth of a block and more is drawn in full; under it, it fades out. */
    private static final double FADE = 0.2;

    private static final double OPACITY = 0.8;

    /** The most additions an image spends on spreading glow, before cells reach less far. */
    private static final long GLOW_BUDGET = 60_000_000L;

    /** The most cells {@link #peak} tries to find the highest value, and how far it looks. */
    private static final int PEAK_CELLS = 20_000;

    private static final int PEAK_REACH = 6;

    private static final long MIN_REBUILD_NANOS = 1_000_000_000L;

    /**
     * A ramp's colors from low to high density, and how far along it the least density is drawn:
     * past the dark end, where it has one that would not show on the dimmed map.
     */
    private record Ramp(double floor, int... colors) {}

    /**
     * Sequential "hot" ramp for the dimmed map: OKLab lightness 36, 48, 61, 73, 85, 96, so each
     * step is as much brighter as the last.
     */
    private static final Ramp HEAT =
            new Ramp(0.3, 0x6E1423, 0xA8261F, 0xDE4B12, 0xF7880F, 0xFFC43D, 0xFFF1B3);

    /** The other ramp: blue, cyan, green, yellow, orange, red. */
    private static final Ramp SPECTRUM =
            new Ramp(0, 0x3B6FE0, 0x2CB7D9, 0x4FD66B, 0xE6D93A, 0xF58A1F, 0xD92B1E);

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
    private @Nullable BlockScanner source;
    private Ramp ramp = HEAT;
    private boolean recolor;
    // The counts last taken, the cells they come to at the view's coarseness, and the blocks the
    // image drawn from them covers.
    private @Nullable Long2IntMap counted;
    private @Nullable Level level;
    private double coveredMinX;
    private double coveredMinZ;
    private double coveredMaxX;
    private double coveredMaxZ;

    /** The part of the map on screen, in blocks. */
    public record View(double minX, double minZ, double maxX, double maxZ) {}

    /**
     * Brings the image up to date with the scans of {@code dimension} ({@code scanId} or all) and
     * with the part of the map shown.
     */
    public void update(BlockScanner scans, String dimension, @Nullable String scanId, View view) {
        source = scans;
        update(
                scans.revision(),
                dimension,
                scanId,
                System.nanoTime(),
                view,
                () -> scans.heatCells(dimension, scanId, BASE_CELL_SHIFT));
    }

    /**
     * Counts {@code cells} again when the scans changed since the last count, at most once a second
     * for the same source, and draws the image when they were counted or {@code view} left the part
     * it covers; returns whether it drew.
     */
    boolean update(
            long revision,
            String dimension,
            @Nullable String scanId,
            long now,
            View view,
            Supplier<Long2IntMap> cells) {
        boolean sameSource =
                Objects.equals(dimension, builtDimension) && Objects.equals(scanId, builtScan);
        boolean recount =
                !sameSource
                        || revision != builtRevision
                                && (builtRevision == Long.MIN_VALUE
                                        || now - builtAtNanos >= MIN_REBUILD_NANOS);
        if (recount) {
            builtDimension = dimension;
            builtScan = scanId;
            builtRevision = revision;
            builtAtNanos = now;
            counted = cells.get();
            level = null;
        }
        if (counted == null) return false;
        int coarsening = coarsening(view);
        if (!recolor && level != null && level.coarsening() == coarsening && covers(view)) {
            return false;
        }
        recolor = false;
        if (level == null || level.coarsening() != coarsening) level = level(counted, coarsening);
        draw(level, view);
        return true;
    }

    private boolean covers(View view) {
        return view.minX() >= coveredMinX
                && view.maxX() <= coveredMaxX
                && view.minZ() >= coveredMinZ
                && view.maxZ() <= coveredMaxZ;
    }

    /**
     * Chooses the ramp, from blue to red ({@code spectrum}) or the one glowing hot; the next {@link
     * #update} draws the image in it.
     */
    public void colors(boolean spectrum) {
        Ramp chosen = spectrum ? SPECTRUM : HEAT;
        if (chosen == ramp) return;
        ramp = chosen;
        recolor = true;
    }

    /** Forces the next {@link #update} to rebuild. */
    public void invalidate() {
        builtRevision = Long.MIN_VALUE;
    }

    public @Nullable GpuTextureView view() {
        return view == null || view.isClosed() ? null : view;
    }

    /** Blocks counted in the dimension, on screen or not. */
    public long total() {
        return level == null ? 0 : level.total();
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

    /**
     * How opaque the glow {@code value} is drawn, in blocks' worth: the same whatever else is on
     * the map, fading out under {@link #FADE} so that no spot has a hard border.
     */
    static double opacity(double value) {
        return Math.min(1.0, value / FADE) * OPACITY;
    }

    /**
     * Where the glow {@code value} lies from the least (0) to the most (1) there is to show: one
     * block's worth is a fixed step above nothing, and {@code peak} is the most.
     */
    static double density(double value, double peak) {
        return peak <= 0 ? 0 : Math.min(1.0, Math.log1p(value) / Math.log1p(peak));
    }

    /** The color with its opacity at density {@code t}, as drawn on the map (for the legend). */
    public int displayColor(double t) {
        return ((int) Math.round(255 * OPACITY) << 24) | (rampColor(t) & 0xFFFFFF);
    }

    /** Ramp color (opaque RGB) at density {@code t} in [0, 1]. */
    public int rampColor(double t) {
        int[] colors = ramp.colors();
        double along = ramp.floor() + (1 - ramp.floor()) * Math.clamp(t, 0.0, 1.0);
        double scaled = along * (colors.length - 1);
        int i = Math.min(colors.length - 2, (int) Math.floor(scaled));
        double f = scaled - i;
        int a = colors[i];
        int b = colors[i + 1];
        int r = (int) Math.round(((a >> 16) & 0xFF) * (1 - f) + ((b >> 16) & 0xFF) * f);
        int g = (int) Math.round(((a >> 8) & 0xFF) * (1 - f) + ((b >> 8) & 0xFF) * f);
        int bl = (int) Math.round((a & 0xFF) * (1 - f) + (b & 0xFF) * f);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private void draw(Level level, View view) {
        double marginX = (view.maxX() - view.minX()) * MARGIN;
        double marginZ = (view.maxZ() - view.minZ()) * MARGIN;
        coveredMinX = view.minX() - marginX;
        coveredMaxX = view.maxX() + marginX;
        coveredMinZ = view.minZ() - marginZ;
        coveredMaxZ = view.maxZ() + marginZ;
        Window window = window(view, level);
        if (window == null) {
            // No blocks counted there: no image until the view leaves that part or scans change.
            freeTexture();
            return;
        }
        int w = window.width();
        int h = window.height();
        float[] grid = glow(level.cells(), window);
        NativeImage image = new NativeImage(w, h, false);
        try {
            for (int z = 0; z < h; z++) {
                for (int x = 0; x < w; x++) {
                    float v = grid[z * w + x];
                    if (v <= FAINTEST) {
                        image.setPixel(x, z, 0);
                        continue;
                    }
                    // Against the highest value anywhere, so the colors hold still as the view
                    // moves.
                    int alpha = (int) Math.round(255 * opacity(v));
                    int color = rampColor(density(v, level.peak()));
                    image.setPixel(x, z, (alpha << 24) | (color & 0xFFFFFF));
                }
            }
            ensureTexture(w, h);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture, image);
        } finally {
            image.close();
        }
        cellShift = BASE_CELL_SHIFT + level.coarsening();
        originCellX = window.originX();
        originCellZ = window.originZ();
    }

    /**
     * How often the counted cells are merged into 2×2 cells for {@code view}: as often as it takes
     * for the view and its margin to fit {@link #MAX_SIZE} on both axes. Zoomed out, a cell stays a
     * few pixels wide whatever the scale.
     */
    static int coarsening(View view) {
        double span =
                Math.max(view.maxX() - view.minX(), view.maxZ() - view.minZ()) * (1 + 2 * MARGIN);
        int k = 0;
        while (k < 30 && span / (1L << (BASE_CELL_SHIFT + k)) + 2 * PAD + 2 > MAX_SIZE) k++;
        return k;
    }

    /**
     * The counted cells merged {@code coarsening} times, with the cells they span ({@code minX} to
     * {@code maxZ}), the blocks they hold and the highest value their glow comes to.
     */
    record Level(
            int coarsening,
            Long2IntMap cells,
            int minX,
            int minZ,
            int maxX,
            int maxZ,
            long total,
            float peak) {}

    static Level level(Long2IntMap counted, int coarsening) {
        Long2IntMap cells = counted;
        if (coarsening > 0) {
            Long2IntOpenHashMap coarser = new Long2IntOpenHashMap();
            for (Long2IntMap.Entry entry : Long2IntMaps.fastIterable(counted)) {
                long key = entry.getLongKey();
                coarser.addTo(
                        ChunkPos.pack(
                                ChunkPos.getX(key) >> coarsening, ChunkPos.getZ(key) >> coarsening),
                        entry.getIntValue());
            }
            cells = coarser;
        }
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        long total = 0;
        for (Long2IntMap.Entry entry : Long2IntMaps.fastIterable(cells)) {
            long key = entry.getLongKey();
            int x = ChunkPos.getX(key);
            int z = ChunkPos.getZ(key);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
            total += entry.getIntValue();
        }
        return new Level(coarsening, cells, minX, minZ, maxX, maxZ, total, peak(cells));
    }

    /** How many cells the glow of {@code count} blocks reaches before it is too faint to draw. */
    private static int reach(int count) {
        return (int) Math.min(PAD, Math.ceil(RING_WIDTH * Math.log(count / FAINTEST)) + 1);
    }

    /** The glow of the {@code cells} within {@code window}, for each of its cells (x fastest). */
    static float[] glow(Long2IntMap cells, Window window) {
        int w = window.width();
        int h = window.height();
        float[] grid = new float[w * h];
        // The cells of the image, from the counted ones or by asking for each, whichever is fewer.
        IntArrayList found = new IntArrayList();
        if (cells.size() <= grid.length) {
            for (Long2IntMap.Entry entry : Long2IntMaps.fastIterable(cells)) {
                int gx = ChunkPos.getX(entry.getLongKey()) - window.originX();
                int gz = ChunkPos.getZ(entry.getLongKey()) - window.originZ();
                if (gx < 0 || gx >= w || gz < 0 || gz >= h || entry.getIntValue() <= 0) continue;
                found.add(gz * w + gx);
                found.add(entry.getIntValue());
            }
        } else {
            for (int i = 0; i < grid.length; i++) {
                int count =
                        cells.get(
                                ChunkPos.pack(window.originX() + i % w, window.originZ() + i / w));
                if (count <= 0) continue;
                found.add(i);
                found.add(count);
            }
        }
        long work = work(found, PAD);
        // Crowded, the cells reach less far: what that cuts off is lost in the neighbors' glow.
        int limit = PAD;
        while (limit > 3 && work > GLOW_BUDGET) work = work(found, --limit);
        for (int i = 0; i < found.size(); i += 2) {
            int x = found.getInt(i) % w;
            int z = found.getInt(i) / w;
            int count = found.getInt(i + 1);
            int r = Math.min(limit, reach(count));
            for (int dz = Math.max(-r, -z); dz <= r && z + dz < h; dz++) {
                int row = (dz + PAD) * GLOW_SIDE + PAD;
                int at = (z + dz) * w + x;
                for (int dx = Math.max(-r, -x); dx <= r && x + dx < w; dx++) {
                    grid[at + dx] += count * GLOW[row + dx];
                }
            }
        }
        return grid;
    }

    /** The additions it takes to spread the glow of {@code found} cells reaching {@code limit}. */
    private static long work(IntArrayList found, int limit) {
        long work = 0;
        for (int i = 1; i < found.size(); i += 2) {
            int side = 2 * Math.min(limit, reach(found.getInt(i))) + 1;
            work += (long) side * side;
        }
        return work;
    }

    /**
     * The highest value the glow of {@code cells} comes to, looked for at the fullest cells. The
     * fullest cell glows with at least its own count, and where every cell holds less than that
     * count divided by {@link #GLOW_SUM}, all of them together glow with less, so emptier cells are
     * not tried. Where more than {@link #PEAK_CELLS} cells are that full, only the fullest of them
     * are tried, and only the glow from {@link #PEAK_REACH} cells around is added up. The image
     * clamps what may come out a little higher.
     */
    static float peak(Long2IntMap cells) {
        int max = 0;
        int[] sizes = new int[32];
        for (int count : cells.values()) {
            max = Math.max(max, count);
            if (count > 0) sizes[31 - Integer.numberOfLeadingZeros(count)]++;
        }
        if (max <= 0) return 0;
        int least = Math.max(1, (int) Math.ceil(max / GLOW_SUM));
        int size = 31 - Integer.numberOfLeadingZeros(max);
        int within = sizes[size];
        while (size > 0 && (1 << size) > least && within + sizes[size - 1] <= PEAK_CELLS)
            within += sizes[--size];
        // Cells of that size and fuller are tried, though none under the least that can matter.
        least = Math.max(least, 1 << size);
        float peak = 0;
        int tried = 0;
        for (Long2IntMap.Entry entry : Long2IntMaps.fastIterable(cells)) {
            if (entry.getIntValue() < least) continue;
            if (tried++ >= PEAK_CELLS) break;
            long key = entry.getLongKey();
            int x = ChunkPos.getX(key);
            int z = ChunkPos.getZ(key);
            float sum = 0;
            for (int dz = -PEAK_REACH; dz <= PEAK_REACH; dz++) {
                for (int dx = -PEAK_REACH; dx <= PEAK_REACH; dx++) {
                    int count = cells.get(ChunkPos.pack(x + dx, z + dz));
                    if (count != 0) sum += count * GLOW[(dz + PAD) * GLOW_SIDE + dx + PAD];
                }
            }
            peak = Math.max(peak, sum);
        }
        return peak;
    }

    /**
     * The cells an image for {@code view} holds: those within the view and its margin that hold
     * blocks, with {@link #PAD} cells around them for the glow. {@code originX}/{@code originZ} is
     * the image's first cell. Null when no blocks are counted there.
     */
    record Window(int originX, int originZ, int width, int height) {}

    static @Nullable Window window(View view, Level level) {
        if (level.total() == 0) return null;
        double cell = 1L << (BASE_CELL_SHIFT + level.coarsening());
        double marginX = (view.maxX() - view.minX()) * MARGIN;
        double marginZ = (view.maxZ() - view.minZ()) * MARGIN;
        long minX = Math.max(level.minX(), (long) Math.floor((view.minX() - marginX) / cell));
        long maxX = Math.min(level.maxX(), (long) Math.floor((view.maxX() + marginX) / cell));
        long minZ = Math.max(level.minZ(), (long) Math.floor((view.minZ() - marginZ) / cell));
        long maxZ = Math.min(level.maxZ(), (long) Math.floor((view.maxZ() + marginZ) / cell));
        if (minX > maxX || minZ > maxZ) return null;
        return new Window(
                (int) (minX - PAD),
                (int) (minZ - PAD),
                (int) (maxX - minX + 1 + PAD * 2),
                (int) (maxZ - minZ + 1 + PAD * 2));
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
        counted = null;
        level = null;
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
