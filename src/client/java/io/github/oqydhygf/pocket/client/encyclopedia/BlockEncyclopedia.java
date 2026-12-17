package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Registry-backed index. Reports are lazy and shared, including collision unions shared by states.
 */
public final class BlockEncyclopedia {
    public record Entry(Block block, String id) {
        public String name() {
            return block.getName().getString();
        }

        public List<BlockState> states() {
            return block.getStateDefinition().getPossibleStates();
        }
    }

    public record Match(Entry entry, BlockReport report) {}

    private static BlockEncyclopedia instance;
    private final List<Entry> entries;
    private final BlockVariants variants;
    private BlockFamilies families;
    private final BlockCodeInspector inspector = new BlockCodeInspector();
    private final Map<BlockState, BlockReport> reports = new IdentityHashMap<>();
    private final Map<VoxelShape, CollisionGeometry> shapes = new IdentityHashMap<>();
    private static final int ASYNC_GEOMETRY_BOXES = 32;
    private static final ExecutorService GEOMETRY_WORKER =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "pocket-geometry");
                        thread.setDaemon(true);
                        return thread;
                    });
    private final Map<VoxelShape, CompletableFuture<CollisionGeometry>> pendingShapes =
            new IdentityHashMap<>();
    private final Map<BlockState, VoxelShape> preparedShapes = new IdentityHashMap<>();
    private Object worldContext;
    private Language languageContext;

    private BlockEncyclopedia() {
        entries =
                BuiltInRegistries.BLOCK.stream()
                        .map(
                                block ->
                                        new Entry(
                                                block,
                                                BuiltInRegistries.BLOCK.getKey(block).toString()))
                        .sorted(Comparator.comparing(Entry::id))
                        .toList();
        variants = new BlockVariants(entries);
    }

    /** Releases the closed world; the next use rebuilds world-specific reports. */
    public static void worldClosed() {
        if (instance != null) instance.worldContext = CLOSED;
    }

    private static final Object CLOSED = new Object();

    public static BlockEncyclopedia instance() {
        if (instance == null) instance = new BlockEncyclopedia();
        Object world = Minecraft.getInstance().level;
        if (instance.worldContext != world || instance.languageContext != Language.getInstance()) {
            instance.worldContext = world;
            instance.languageContext = Language.getInstance();
            instance.reports.clear();
            instance.families = null;
            instance.shapes.clear();
            instance.preparedShapes.clear();
            instance.pendingShapes.values().forEach(future -> future.cancel(false));
            instance.pendingShapes.clear();
        }
        return instance;
    }

    public List<Entry> entries() {
        return entries;
    }

    public BlockVariants variants() {
        return variants;
    }

    /** Families depend on translated labels and reports, so they reset with them. */
    public BlockFamilies families() {
        if (families == null) families = new BlockFamilies(this);
        return families;
    }

    public BlockReport report(BlockState state) {
        return reports.computeIfAbsent(
                state, key -> new BlockReport(key, inspector, shapes, preparedShapes.remove(key)));
    }

    /** Returns null while complex geometry is prepared off the client thread. */
    public BlockReport requestReport(BlockState state) {
        return geometryReady(state) ? report(state) : null;
    }

    private boolean geometryReady(BlockState state) {
        if (reports.containsKey(state)) return true;
        try {
            // Sample each state once, including custom shapes that allocate on every query.
            VoxelShape shape = preparedShapes.get(state);
            if (shape == null) {
                shape =
                        BlockReport.centeredCollision(
                                state, new BlockReport.IsolatedBlockView(state));
                preparedShapes.put(state, shape);
            }
            if (shapes.containsKey(shape)) return true;
            var pending = pendingShapes.get(shape);
            if (pending != null) {
                if (!pending.isDone()) return false;
                shapes.put(shape, pending.join());
                pendingShapes.remove(shape);
                return true;
            }
            var boxes = List.copyOf(shape.toAabbs());
            var internalBoxes = VoxelCells.boxes(shape);
            if (boxes.size() <= ASYNC_GEOMETRY_BOXES) {
                shapes.put(shape, new CollisionGeometry(boxes, internalBoxes));
                return true;
            }
            pendingShapes.put(
                    shape,
                    CompletableFuture.supplyAsync(
                            () -> new CollisionGeometry(boxes, internalBoxes), GEOMETRY_WORKER));
            return false;
        } catch (RuntimeException exception) {
            return true;
        } // BlockReport records unavailable queries.
    }

    public static boolean matches(BlockReport report, Map<BlockMetric, PropertyFilter> filters) {
        for (var filter : filters.entrySet()) {
            if (!filter.getValue().active()) continue;
            CollisionGeometry geometry = report.geometry();
            boolean match =
                    switch (filter.getKey()) {
                        case TOP_GAP ->
                                geometry != null
                                        && filter.getValue()
                                                .matchesGap(geometry.face(Direction.UP));
                        case BOTTOM_GAP ->
                                geometry != null
                                        && filter.getValue()
                                                .matchesGap(geometry.face(Direction.DOWN));
                        case SIDE_GAP ->
                                geometry != null
                                        && Direction.Plane.HORIZONTAL.stream()
                                                .anyMatch(
                                                        direction ->
                                                                filter.getValue()
                                                                        .matchesGap(
                                                                                geometry.face(
                                                                                        direction)));
                        default -> filter.getValue().matches(report.value(filter.getKey()));
                    };
            if (!match) return false;
        }
        return true;
    }

    public Search search(String query, Map<BlockMetric, PropertyFilter> filters, boolean anyState) {
        return new Search(query, filters, anyState);
    }

    /** Work is spread over client ticks so scanning all possible states does not freeze the GUI. */
    public final class Search {
        private final String[] terms;

        /** Each word's tag filter, or null for a word matched against names and IDs. */
        private final List<Predicate<Holder<Block>>> tagFilters = new ArrayList<>();

        private final Map<BlockMetric, PropertyFilter> filters;
        private final boolean anyState;
        private final List<Match> matches = new ArrayList<>();
        private int blockCursor;
        private int stateCursor;

        private Search(String query, Map<BlockMetric, PropertyFilter> filters, boolean anyState) {
            terms = query.toLowerCase(Locale.ROOT).strip().split("\\s+");
            for (String term : terms)
                tagFilters.add(
                        EncyclopediaTags.tagWord(term)
                                ? EncyclopediaTags.filter(BuiltInRegistries.BLOCK, term)
                                : null);
            this.filters = Map.copyOf(filters);
            this.anyState = anyState && filters.values().stream().anyMatch(PropertyFilter::active);
        }

        public List<Match> matches() {
            return List.copyOf(matches);
        }

        public int matchCount() {
            return matches.size();
        }

        public boolean complete() {
            return blockCursor >= entries.size();
        }

        public int progress() {
            return complete() ? 100 : blockCursor * 100 / entries.size();
        }

        public void advance() {
            long end = System.nanoTime() + 8_000_000;
            int checked = 0;
            while (!complete() && checked++ < 128 && System.nanoTime() < end) {
                Entry entry = entries.get(blockCursor);
                String searchable = (entry.id() + " " + entry.name()).toLowerCase(Locale.ROOT);
                boolean textMatch = true;
                for (int i = 0; i < terms.length; i++) {
                    String term = terms[i];
                    var tag = tagFilters.get(i);
                    // An unfinished #word matches nothing yet, so it filters nothing.
                    boolean passes =
                            EncyclopediaTags.tagWord(term)
                                    ? tag == null
                                            || tag.test(
                                                    BuiltInRegistries.BLOCK.wrapAsHolder(
                                                            entry.block()))
                                    : searchable.contains(term);
                    if (!passes) {
                        textMatch = false;
                        break;
                    }
                }
                if (!textMatch) {
                    nextBlock();
                    continue;
                }
                BlockState state =
                        stateCursor == 0
                                ? entry.block().defaultBlockState()
                                : entry.states().get(stateCursor - 1);
                if (stateCursor > 0 && state == entry.block().defaultBlockState()) {
                    if (++stateCursor > entry.states().size()) nextBlock();
                    continue;
                }
                BlockReport report = requestReport(state);
                if (report == null) return;
                if (BlockEncyclopedia.matches(report, filters)) {
                    matches.add(new Match(entry, report));
                    nextBlock();
                } else if (!anyState || ++stateCursor > entry.states().size()) nextBlock();
            }
        }

        private void nextBlock() {
            blockCursor++;
            stateCursor = 0;
        }
    }
}
