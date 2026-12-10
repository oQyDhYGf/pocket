package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.MiningGuard;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.visualization.ProtectedRuns;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;

/**
 * The nearby blocks that wall blocks protect, as the Wall helper sees them. Scanned every half
 * second or when the player moves to another block, skipping sections whose palette has no wall
 * block; drawing reuses the last scan.
 */
public final class ProtectedColumns {
    private static final int RESCAN_TICKS = 10;
    private static final float LINE_WIDTH = 2;

    /** A vertical run of protected blocks, inclusive heights. */
    public record Column(int x, int z, int minY, int maxY) {}

    private final PocketSettings settings;
    private List<Column> columns = List.of();
    private BlockPos scannedFrom;
    private int rescan;

    ProtectedColumns(PocketSettings settings) {
        this.settings = settings;
    }

    public List<Column> columns() {
        return columns;
    }

    void tick(Minecraft client) {
        if (!settings.overlays.get()
                || !settings.wallHighlight.get()
                || client.level == null
                || client.player == null) {
            columns = List.of();
            scannedFrom = null;
            return;
        }
        BlockPos center = client.player.blockPosition();
        if (--rescan > 0 && center.equals(scannedFrom)) return;
        rescan = RESCAN_TICKS;
        scannedFrom = center;
        columns =
                scan(
                        client.level,
                        center,
                        settings.wallHighlightRange.get().intValue(),
                        settings.wallRange.get().intValue(),
                        MiningGuard.wallBlocks(
                                client.level.registryAccess(), settings.wallBlocks.get()));
    }

    static List<Column> scan(
            ClientLevel level, BlockPos center, int radius, int wallRange, Set<Block> walls) {
        if (walls.isEmpty()) return List.of();
        // Only blocks within the radius above or below are shown, so only wall blocks that can
        // protect one of them matter.
        int windowMin = Math.max(level.getMinY(), center.getY() - radius);
        int windowMax = Math.min(level.getMaxY(), center.getY() + radius);
        int wallMin = windowMin + 1;
        int wallMax = Math.min(level.getMaxY(), windowMax + wallRange);
        if (wallMin > wallMax) return List.of();
        int minX = center.getX() - radius;
        int maxX = center.getX() + radius;
        int minZ = center.getZ() - radius;
        int maxZ = center.getZ() + radius;
        long radiusSq = (long) radius * radius;
        Long2ObjectOpenHashMap<IntArrayList> wallsByColumn = new Long2ObjectOpenHashMap<>();
        for (int chunkX = SectionPos.blockToSectionCoord(minX);
                chunkX <= SectionPos.blockToSectionCoord(maxX);
                chunkX++) {
            for (int chunkZ = SectionPos.blockToSectionCoord(minZ);
                    chunkZ <= SectionPos.blockToSectionCoord(maxZ);
                    chunkZ++) {
                if (!level.hasChunk(chunkX, chunkZ)) continue;
                LevelChunkSection[] sections = level.getChunk(chunkX, chunkZ).getSections();
                for (int sectionY = SectionPos.blockToSectionCoord(wallMin);
                        sectionY <= SectionPos.blockToSectionCoord(wallMax);
                        sectionY++) {
                    int index = level.getSectionIndexFromSectionY(sectionY);
                    if (index < 0 || index >= sections.length) continue;
                    LevelChunkSection section = sections[index];
                    if (section.hasOnlyAir()
                            || !section.maybeHas(state -> MiningGuard.isWall(state, walls)))
                        continue;
                    int baseX = SectionPos.sectionToBlockCoord(chunkX);
                    int baseY = SectionPos.sectionToBlockCoord(sectionY);
                    int baseZ = SectionPos.sectionToBlockCoord(chunkZ);
                    for (int x = Math.max(0, minX - baseX); x <= Math.min(15, maxX - baseX); x++) {
                        for (int z = Math.max(0, minZ - baseZ);
                                z <= Math.min(15, maxZ - baseZ);
                                z++) {
                            long dx = baseX + x - center.getX();
                            long dz = baseZ + z - center.getZ();
                            if (dx * dx + dz * dz > radiusSq) continue;
                            for (int y = Math.max(0, wallMin - baseY);
                                    y <= Math.min(15, wallMax - baseY);
                                    y++) {
                                if (MiningGuard.isWall(section.getBlockState(x, y, z), walls))
                                    wallsByColumn
                                            .computeIfAbsent(
                                                    ChunkPos.pack(baseX + x, baseZ + z),
                                                    key -> new IntArrayList())
                                            .add(baseY + y);
                            }
                        }
                    }
                }
            }
        }
        List<Column> result = new ArrayList<>();
        for (var entry : wallsByColumn.long2ObjectEntrySet()) {
            int x = ChunkPos.getX(entry.getLongKey());
            int z = ChunkPos.getZ(entry.getLongKey());
            for (ProtectedRuns.Run run :
                    ProtectedRuns.of(
                            entry.getValue().toIntArray(), wallRange, windowMin, windowMax))
                result.add(new Column(x, z, run.minY(), run.maxY()));
        }
        return List.copyOf(result);
    }

    void draw() {
        if (columns.isEmpty()) return;
        int color = settings.wallHighlightColor.get();
        int fill = Strokes.fill(settings.wallHighlightColor.faceColor());
        for (Column column : columns)
            Gizmos.cuboid(
                    new AABB(
                            column.x(),
                            column.minY(),
                            column.z(),
                            column.x() + 1,
                            column.maxY() + 1,
                            column.z() + 1),
                    Strokes.style(color, LINE_WIDTH, fill));
    }
}
