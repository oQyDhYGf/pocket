package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.collection.NearestSelection;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/** Loaded-chunk discovery with a resumable cursor; retained targets stay visible during refresh. */
final class BlockRangeScanner {
    private static final long BUDGET_NANOS = 2_000_000;
    private static final int CELL_BATCH = 128;
    private static final int REFRESH_INTERVAL_TICKS = 10;

    interface Target {
        BlockPos position();

        Setting<Boolean> enabled();

        BlockRangeRegistry.Range range(ClientLevel level);

        boolean valid(ClientLevel level);
    }

    private record EntityTarget(BlockEntity block, BlockRangeRegistry.Definition definition)
            implements Target {
        public BlockPos position() {
            return block.getBlockPos();
        }

        public Setting<Boolean> enabled() {
            return definition.enabled();
        }

        public BlockRangeRegistry.Range range(ClientLevel level) {
            return definition.range().apply(block);
        }

        public boolean valid(ClientLevel level) {
            return !block.isRemoved();
        }
    }

    private record StateTarget(BlockPos position, BlockRangeRegistry.StateDefinition definition)
            implements Target {
        public Setting<Boolean> enabled() {
            return definition.enabled();
        }

        public BlockRangeRegistry.Range range(ClientLevel level) {
            return definition.range().apply(position, level.getBlockState(position));
        }

        public boolean valid(ClientLevel level) {
            return definition.matches().test(level.getBlockState(position));
        }
    }

    private final PocketSettings settings;
    private final BlockRangeRegistry registry;
    private ClientLevel world;
    private Job job;
    private List<Target> targets = List.of();
    private Vec3 origin = Vec3.ZERO;
    private int options = Integer.MIN_VALUE;
    private int refreshTicks;

    BlockRangeScanner(PocketSettings settings, BlockRangeRegistry registry) {
        this.settings = settings;
        this.registry = registry;
    }

    boolean busy() {
        return job != null;
    }

    List<Target> targets() {
        return targets;
    }

    void reset(ClientLevel level) {
        world = level;
        job = null;
        targets = List.of();
        refreshTicks = 0;
        options = Integer.MIN_VALUE;
    }

    void tick(Vec3 camera) {
        List<BlockRangeRegistry.Definition> entities =
                registry.definitions().stream()
                        .filter(definition -> definition.enabled().get())
                        .toList();
        List<BlockRangeRegistry.StateDefinition> states =
                registry.stateDefinitions().stream()
                        .filter(definition -> definition.enabled().get())
                        .toList();
        if (entities.isEmpty() && states.isEmpty()) {
            targets = List.of();
            job = null;
            return;
        }
        int current =
                31 * entities.hashCode()
                        + states.hashCode()
                        + settings.blockLimit.get().hashCode()
                        + settings.rangeDistance.get().hashCode();
        // Finish an in-flight refresh before following small camera movements, avoiding starvation.
        if (current != options
                || job == null
                        && (++refreshTicks >= REFRESH_INTERVAL_TICKS
                                || camera.distanceToSqr(origin) >= 16)) {
            options = current;
            origin = camera;
            refreshTicks = 0;
            job = new Job(camera, entities, states);
        }
        if (job != null) {
            long deadline = System.nanoTime() + BUDGET_NANOS;
            do {
                job.advance();
            } while (!job.complete() && System.nanoTime() < deadline);
            if (job.complete()) {
                targets = job.nearest.sorted();
                job = null;
            }
        }
    }

    private final class Job {
        final Vec3 center;
        final double distance = settings.rangeDistance.get();
        final double distanceSq = distance * distance;
        final int limit = settings.blockLimit.get().intValue();
        final List<BlockRangeRegistry.Definition> entities;
        final List<BlockRangeRegistry.StateDefinition> states;
        final Comparator<Target> order;
        final NearestSelection<Target> nearest;
        final int minZ, maxZ, maxX;
        int x, z, sectionIndex, cell;
        LevelChunk chunk;
        Iterator<BlockEntity> blockEntities;
        LevelChunkSection section;
        List<BlockRangeRegistry.StateDefinition> relevant;

        Job(
                Vec3 center,
                List<BlockRangeRegistry.Definition> entities,
                List<BlockRangeRegistry.StateDefinition> states) {
            this.center = center;
            this.entities = entities;
            this.states = states;
            x = (int) Math.floor(center.x - distance) >> 4;
            maxX = (int) Math.floor(center.x + distance) >> 4;
            minZ = (int) Math.floor(center.z - distance) >> 4;
            maxZ = (int) Math.floor(center.z + distance) >> 4;
            z = minZ;
            order =
                    Comparator.comparingDouble(
                            target -> Vec3.atCenterOf(target.position()).distanceToSqr(center));
            nearest = new NearestSelection<>(limit, order);
        }

        boolean complete() {
            return x > maxX;
        }

        void keep(Target target) {
            if (Vec3.atCenterOf(target.position()).distanceToSqr(center) > distanceSq) return;
            nearest.add(target);
        }

        void nextChunk() {
            chunk = null;
            section = null;
            blockEntities = null;
            sectionIndex = 0;
            if (++z > maxZ) {
                z = minZ;
                x++;
            }
        }

        void advance() {
            if (chunk == null) {
                chunk = world.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) {
                    nextChunk();
                    return;
                }
                // Snapshot block-entity references because client updates can change the map
                // between ticks.
                blockEntities = List.copyOf(chunk.getBlockEntities().values()).iterator();
            }
            if (blockEntities.hasNext()) {
                BlockEntity block = blockEntities.next();
                if (!block.isRemoved())
                    for (var definition : entities)
                        if (definition.matches().test(block))
                            keep(new EntityTarget(block, definition));
                return;
            }
            if (states.isEmpty() || sectionIndex >= chunk.getSections().length) {
                nextChunk();
                return;
            }
            int baseY = chunk.getSectionYFromSectionIndex(sectionIndex) << 4;
            if (section == null) {
                section = chunk.getSections()[sectionIndex];
                if (section.hasOnlyAir()
                        || baseY > center.y + distance
                        || baseY + 16 < center.y - distance) {
                    section = null;
                    sectionIndex++;
                    return;
                }
                relevant =
                        states.stream()
                                .filter(definition -> section.maybeHas(definition.matches()))
                                .toList();
                if (relevant.isEmpty()) {
                    section = null;
                    sectionIndex++;
                    return;
                }
                cell = 0;
            }
            int end = Math.min(4096, cell + CELL_BATCH);
            for (; cell < end; cell++) {
                int localX = cell & 15, localZ = cell >> 4 & 15, localY = cell >> 8;
                var state = section.getBlockState(localX, localY, localZ);
                for (var definition : relevant)
                    if (definition.matches().test(state))
                        keep(
                                new StateTarget(
                                        new BlockPos(
                                                (x << 4) + localX,
                                                baseY + localY,
                                                (z << 4) + localZ),
                                        definition));
            }
            if (cell == 4096) {
                section = null;
                sectionIndex++;
            }
        }
    }
}
