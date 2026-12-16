package io.github.oqydhygf.pocket.client.scan;

import io.github.oqydhygf.pocket.client.scan.BlockScanner.Bounds;
import io.github.oqydhygf.pocket.scan.ScanPersistence;
import io.github.oqydhygf.pocket.scan.ScanSnapshot;
import io.github.oqydhygf.pocket.scan.ScanStore;
import io.github.oqydhygf.pocket.scan.SnapshotChunks;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;

final class ScanWorld {
    final String key;
    final Map<String, Map<Long, BitSet>> data;
    final Map<String, Map<Long, Map<String, BitSet>>> types;
    final Map<String, Set<String>> queried;
    final Map<String, Map<String, Integer>> colors;
    final Map<String, Map<Long, BitSet>> immovableMarks;
    final Map<String, ScanStore.ScanInfo> scans;
    final List<Area> areas = new ArrayList<>();
    final ScanMeshes meshes = new ScanMeshes();
    final ScanPersistence persistence = new ScanPersistence();
    final ScanSnapshot.Source source;
    private List<String> indexed;
    private String indexedDimension;
    boolean storageFull;
    // Scans of loaded chunks the storage limit stopped before they checked them all. Only known
    // while the world stays loaded: the scan file has no place for it.
    final Set<String> stopped = new HashSet<>();
    // Bumped on every change to marks or the scan list, so derived views (the map heatmap) know
    // when to recompute.
    long revision;
    // Sections changed since the heatmap's counts last caught up; null while nothing counts them.
    LongOpenHashSet heatChanged;

    void sectionChanged(String scanId, long key) {
        revision++;
        if (heatChanged != null) heatChanged.add(key);
        source.section(
                scanId,
                key,
                data.getOrDefault(scanId, Map.of()).get(key),
                types.getOrDefault(scanId, Map.of()).getOrDefault(key, Map.of()),
                immovableMarks.getOrDefault(scanId, Map.of()).getOrDefault(key, new BitSet()));
    }

    ScanWorld(String key, Loaded loaded) {
        ScanStore.State state = loaded.state();
        source = loaded.source();
        this.key = key;
        data = state.marks();
        types = state.types();
        queried = state.queried();
        colors = state.colors();
        immovableMarks = state.immovableMarks();
        scans = state.scans();
        state.pending().forEach(saved -> areas.add(new Area(saved)));
    }

    record Loaded(ScanStore.State state, ScanSnapshot.Source source) {}

    boolean inDimension(String scan, String dimension) {
        var info = scans.get(scan);
        return info != null && info.dimension().equals(dimension);
    }

    /** Cached: block updates and every frame ask for it, and the library holds up to 1,024. */
    List<String> inDimension(String dimension) {
        if (indexed == null || !Objects.equals(dimension, indexedDimension)) {
            indexed =
                    scans.entrySet().stream()
                            .filter(entry -> entry.getValue().dimension().equals(dimension))
                            .map(Map.Entry::getKey)
                            .toList();
            indexedDimension = dimension;
        }
        return indexed;
    }

    /** Call whenever a scan is added or removed. */
    void scansChanged() {
        indexed = null;
        revision++;
    }

    static final class Area {
        final String scanId;
        List<String> ids;
        Set<Block> blocks;
        Set<Block> immovableOnly;
        final Bounds bounds;
        final SnapshotChunks checked;
        final Set<Long> inFlight = new HashSet<>();

        Area(String scanId, ScanSelection selection, Bounds bounds) {
            this(scanId, selection, bounds, new SnapshotChunks());
        }

        Area(String scanId, ScanSelection selection, Bounds bounds, SnapshotChunks checked) {
            this.scanId = scanId;
            this.checked = checked;
            this.blocks = selection.blocks();
            immovableOnly = selection.immovableOnly();
            this.bounds = bounds;
            ids =
                    blocks.stream()
                            .map(block -> BuiltInRegistries.BLOCK.getKey(block).toString())
                            .sorted()
                            .toList();
        }

        Area(ScanStore.PendingArea saved) {
            checked = new SnapshotChunks();
            scanId = saved.scanId();
            ids = saved.blocks();
            Set<Block> resolved = new HashSet<>();
            for (String id : ids) {
                Identifier key = Identifier.tryParse(id);
                if (key != null) BuiltInRegistries.BLOCK.getOptional(key).ifPresent(resolved::add);
            }
            blocks = Set.copyOf(resolved);
            immovableOnly =
                    blocks.stream()
                            .filter(
                                    block ->
                                            saved.immovableOnly()
                                                    .contains(
                                                            BuiltInRegistries.BLOCK
                                                                    .getKey(block)
                                                                    .toString()))
                            .collect(Collectors.toUnmodifiableSet());
            bounds =
                    new Bounds(
                            saved.minX(),
                            saved.minY(),
                            saved.minZ(),
                            saved.maxX(),
                            saved.maxY(),
                            saved.maxZ());
            checked.addAll(saved.checkedChunks());
        }

        void removeType(String id) {
            ids = ids.stream().filter(value -> !value.equals(id)).toList();
            blocks =
                    blocks.stream()
                            .filter(
                                    block ->
                                            !BuiltInRegistries.BLOCK
                                                    .getKey(block)
                                                    .toString()
                                                    .equals(id))
                            .collect(Collectors.toUnmodifiableSet());
            immovableOnly =
                    immovableOnly.stream()
                            .filter(blocks::contains)
                            .collect(Collectors.toUnmodifiableSet());
        }

        ScanStore.PendingArea saved() {
            return new ScanStore.PendingArea(
                    scanId,
                    ids,
                    bounds.minX(),
                    bounds.minY(),
                    bounds.minZ(),
                    bounds.maxX(),
                    bounds.maxY(),
                    bounds.maxZ(),
                    checked.snapshot(),
                    filteredIds());
        }

        ScanSelection selection() {
            return new ScanSelection(blocks, immovableOnly);
        }

        Set<String> filteredIds() {
            return immovableOnly.stream()
                    .map(block -> BuiltInRegistries.BLOCK.getKey(block).toString())
                    .filter(ids::contains)
                    .collect(Collectors.toUnmodifiableSet());
        }

        long remaining() {
            return Math.max(0, bounds.chunks() - checked.size());
        }
    }

    /**
     * File entries and decoded bytes for everything except section marks, mirroring ScanFile's
     * layout. Checked chunks are the only part that grows without bound.
     */
    long[] metadataUsage() {
        long entries = 1, bytes = 32 + ScanSnapshot.storedText(key);
        Set<String> scopes = new HashSet<>(data.keySet());
        scopes.addAll(queried.keySet());
        for (String scope : scopes) {
            Set<String> ids = queried.getOrDefault(scope, Set.of());
            entries += 1 + ids.size();
            bytes += ScanSnapshot.storedText(scope) + 8;
            for (String id : ids) bytes += ScanSnapshot.storedText(id);
        }
        for (Area area : areas) {
            entries += 1 + area.ids.size() + area.checked.size() + area.immovableOnly.size();
            bytes += ScanSnapshot.storedText(area.scanId) + 36 + 8L * area.checked.size();
            for (String id : area.ids) bytes += 2 * ScanSnapshot.storedText(id);
        }
        entries += 1 + colors.size();
        for (var entry : colors.entrySet()) {
            entries += entry.getValue().size();
            bytes += ScanSnapshot.storedText(entry.getKey()) + 4;
            for (String id : entry.getValue().keySet()) bytes += ScanSnapshot.storedText(id) + 4;
        }
        entries += scans.size();
        for (var entry : scans.entrySet())
            bytes +=
                    ScanSnapshot.storedText(entry.getKey())
                            + ScanSnapshot.storedText(entry.getValue().dimension())
                            + ScanSnapshot.storedText(entry.getValue().query())
                            + (entry.getValue().areaColor() == null ? 35 : 39);
        return new long[] {entries, bytes};
    }

    /** The current generation of this world's scans, captured without copying their results. */
    ScanSnapshot snapshot() {
        return source.snapshot(queried, areas.stream().map(Area::saved).toList(), colors, scans);
    }
}
