package io.github.oqydhygf.pocket.client.scan;

import io.github.oqydhygf.pocket.client.scan.BlockScanner.Bounds;
import io.github.oqydhygf.pocket.client.scan.ScanWorld.Area;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

final class ScanWork {
    final ScanWorld world;
    final String scanId;
    final Set<Block> blocks;
    final Set<Block> immovableOnly;

    /** Registry IDs of the blocks searched for, looked up once rather than per match. */
    private final Map<Block, String> ids = new HashMap<>();

    final Bounds bounds;
    final ArrayDeque<ChunkWork> chunks;
    final Area area;
    final boolean notify;
    final Map<Long, BitSet> removed = new HashMap<>();
    final Map<Long, PalettedContainer<BlockState>> captured = new HashMap<>();
    long found, added, blockReads;
    int capturing;

    ScanWork(
            ScanWorld world,
            String scanId,
            ScanSelection selection,
            Bounds bounds,
            Area area,
            boolean notify) {
        this.world = world;
        this.scanId = scanId;
        this.blocks = new HashSet<>(selection.blocks());
        immovableOnly = selection.immovableOnly();
        this.bounds = bounds;
        this.area = area;
        this.notify = notify;
        chunks = new ArrayDeque<>();
    }

    boolean matches(BlockState state) {
        return blocks.contains(state.getBlock())
                && (!immovableOnly.contains(state.getBlock()) || ScanBlockTags.immovable(state));
    }

    ScanSelection selection() {
        return new ScanSelection(blocks, immovableOnly);
    }

    static final class Section {
        final long key;
        final PalettedContainer<BlockState> states;
        final BitSet found = new BitSet(4096);
        final BitSet immovable = new BitSet(4096);
        final Map<String, BitSet> types = new HashMap<>();
        int cursor;

        Section(long key, PalettedContainer<BlockState> states) {
            this.key = key;
            this.states = states;
        }
    }

    enum CaptureResult {
        COMPLETE,
        SKIPPED,
        CHECKED
    }

    static final class Capture {
        final ScanWork scan;
        final LevelChunk chunk;
        final ChunkWork work;
        final ArrayDeque<Section> sections;
        int cursor;

        Capture(ScanWork scan, LevelChunk chunk) {
            this.scan = scan;
            this.chunk = chunk;
            work = new ChunkWork(chunk.getPos().pack());
            sections = work.sections;
            scan.chunks.add(work);
        }

        CaptureResult advance() {
            LevelChunkSection[] source = chunk.getSections();
            if (cursor >= source.length) {
                work.capturing = false;
                scan.capturing--;
                return CaptureResult.COMPLETE;
            }
            int index = cursor++;
            int y = chunk.getSectionYFromSectionIndex(index);
            int x = chunk.getPos().x(), z = chunk.getPos().z();
            if (scan.bounds != null && !scan.bounds.intersects(x << 4, y << 4, z << 4))
                return CaptureResult.SKIPPED;
            if (source[index].maybeHas(scan::matches)) {
                long key = SectionPos.asLong(x, y, z);
                PalettedContainer<BlockState> snapshot = source[index].getStates().copy();
                sections.add(new Section(key, snapshot));
                scan.captured.put(key, snapshot);
            }
            return CaptureResult.CHECKED;
        }
    }

    static final class ChunkWork {
        final long key;
        final ArrayDeque<Section> sections = new ArrayDeque<>();
        boolean capturing = true;

        ChunkWork(long key) {
            this.key = key;
        }
    }

    boolean advanceSection(Section section) {
        int x = SectionPos.x(section.key) << 4,
                y = SectionPos.y(section.key) << 4,
                z = SectionPos.z(section.key) << 4;
        Bounds b = bounds;
        int minX = b == null ? 0 : Math.max(0, b.minX() - x),
                maxX = b == null ? 15 : Math.min(15, b.maxX() - x);
        int minY = b == null ? 0 : Math.max(0, b.minY() - y),
                maxY = b == null ? 15 : Math.min(15, b.maxY() - y);
        int minZ = b == null ? 0 : Math.max(0, b.minZ() - z),
                maxZ = b == null ? 15 : Math.min(15, b.maxZ() - z);
        BitSet found = section.found;
        Map<String, BitSet> types = section.types;
        BitSet removed = this.removed.getOrDefault(section.key, new BitSet());
        int end = Math.min(4096, section.cursor + 256);
        while (section.cursor < end) {
            int index = section.cursor++;
            int sx = index & 15, sy = index >> 8, sz = index >> 4 & 15;
            if (sx < minX || sx > maxX || sy < minY || sy > maxY || sz < minZ || sz > maxZ)
                continue;
            blockReads++;
            BlockState state = section.states.get(sx, sy, sz);
            Block block = state.getBlock();
            if (!removed.get(index) && matches(state)) {
                found.set(index);
                if (immovableOnly.contains(block)) section.immovable.set(index);
                String id =
                        ids.computeIfAbsent(
                                block, value -> BuiltInRegistries.BLOCK.getKey(value).toString());
                types.computeIfAbsent(id, ignored -> new BitSet(4096)).set(index);
            }
        }
        if (section.cursor < 4096) return false;
        // A server update can arrive between batches, after a previously visited cell matched.
        found.andNot(removed);
        section.immovable.and(found);
        types.values().forEach(bits -> bits.andNot(removed));
        this.found += found.cardinality();
        if (found.isEmpty()) return true;
        Map<Long, BitSet> marks = world.data.computeIfAbsent(scanId, ignored -> new HashMap<>());
        BitSet existing = marks.computeIfAbsent(section.key, ignored -> new BitSet(4096));
        int oldCount = existing.cardinality();
        Map<Long, BitSet> filters =
                world.immovableMarks.computeIfAbsent(scanId, ignored -> new HashMap<>());
        BitSet filtered = filters.computeIfAbsent(section.key, ignored -> new BitSet(4096));
        BitSet previousFilter = (BitSet) filtered.clone();
        BitSet newFiltered = (BitSet) section.immovable.clone();
        newFiltered.andNot(existing);
        BitSet unrestricted = (BitSet) found.clone();
        unrestricted.andNot(section.immovable);
        filtered.andNot(unrestricted);
        filtered.or(newFiltered);
        boolean filterChanged = !previousFilter.equals(filtered);
        if (filtered.isEmpty()) filters.remove(section.key);
        // Existing marks retain their identity; only newly added positions receive a type.
        types.values().forEach(bits -> bits.andNot(existing));
        existing.or(found);
        int added = existing.cardinality() - oldCount;
        this.added += added;
        if (added > 0) {
            Map<String, BitSet> groups =
                    world.types
                            .computeIfAbsent(scanId, ignored -> new HashMap<>())
                            .computeIfAbsent(section.key, ignored -> new HashMap<>());
            types.forEach(
                    (id, bits) -> {
                        if (!bits.isEmpty())
                            groups.computeIfAbsent(id, ignored -> new BitSet(4096)).or(bits);
                    });
        }
        if (added > 0 || filterChanged) {
            world.sectionChanged(scanId, section.key);
            world.persistence.progressed();
        }
        return true;
    }
}
