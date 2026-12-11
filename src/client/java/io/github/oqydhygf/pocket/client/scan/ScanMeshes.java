package io.github.oqydhygf.pocket.client.scan;

import io.github.oqydhygf.pocket.client.render.PreparedGizmo;
import io.github.oqydhygf.pocket.client.render.Strokes;
import io.github.oqydhygf.pocket.config.Setting;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

final class ScanMeshes {
    private final Map<String, Map<Long, List<Mesh>>> byScan = new HashMap<>();
    private final Map<String, Map<Long, Set<Long>>> byChunk = new HashMap<>();
    private final SimpleGizmoCollector collector = new SimpleGizmoCollector();

    void remove(String scan) {
        byScan.remove(scan);
        byChunk.remove(scan);
    }

    void invalidate(String scanId, long section) {
        var meshes = byScan.get(scanId);
        if (meshes != null) meshes.remove(section);
    }

    List<Mesh> section(String scanId, long key) {
        return byScan.getOrDefault(scanId, Map.of()).get(key);
    }

    /**
     * One color's marks in a section: its merged edges and faces, and while it is drawn, its lines
     * and quads as prepared for how they were last drawn, so a frame only hands them on.
     */
    static final class Mesh {
        private final Integer color;
        private final int[] edges;
        private final int[] faces;
        private @Nullable PreparedGizmo prepared;
        private int preparedColor;
        private float preparedWidth;
        private int preparedFill;
        private long drawnFrame;

        Mesh(Integer color, int[] edges, int[] faces) {
            this.color = color;
            this.edges = edges;
            this.faces = faces;
        }

        /** Its own color, or {@code null} for the scan's. */
        Integer color() {
            return color;
        }

        /** Its lines and faces at section origin {@code (x, y, z)}, prepared again on a change. */
        private PreparedGizmo gizmo(int x, int y, int z, int color, float width, int fill) {
            if (prepared == null
                    || preparedColor != color
                    || preparedWidth != width
                    || preparedFill != fill) {
                prepared =
                        new PreparedGizmo(
                                List.of(
                                        new BlockScanGizmo(
                                                x, y, z, edges, color, width, faces, fill)));
                preparedColor = color;
                preparedWidth = width;
                preparedFill = fill;
            }
            return prepared;
        }
    }

    /**
     * Prepared meshes are let go once not drawn for this many frames: they take about 100 bytes a
     * line, which is only worth keeping for what stays on screen.
     */
    private static final int KEEP_PREPARED_FRAMES = 120;

    private final List<Mesh> preparedMeshes = new ArrayList<>();
    private long frame;

    void rebuild(ScanWorld world, String scanId, long section) {
        BitSet marks = world.data.getOrDefault(scanId, Map.of()).get(section);
        if (marks != null) {
            Map<Integer, BitSet> byColor = new HashMap<>();
            Map<String, Integer> colors = world.colors.getOrDefault(scanId, Map.of());
            world.types
                    .getOrDefault(scanId, Map.of())
                    .getOrDefault(section, Map.of())
                    .forEach(
                            (id, bits) ->
                                    byColor.computeIfAbsent(
                                                    colors.get(id), ignored -> new BitSet(4096))
                                            .or(bits));
            List<Mesh> meshes = new ArrayList<>();
            byColor.forEach(
                    (color, bits) ->
                            meshes.add(
                                    new Mesh(
                                            color,
                                            BlockScanGizmo.mesh(bits),
                                            BlockScanGizmo.faces(bits))));
            byScan.computeIfAbsent(scanId, ignored -> new HashMap<>()).put(section, meshes);
            byChunk.computeIfAbsent(scanId, ignored -> new HashMap<>())
                    .computeIfAbsent(
                            ChunkPos.pack(SectionPos.x(section), SectionPos.z(section)),
                            ignored -> new HashSet<>())
                    .add(section);
        } else {
            if (byScan.containsKey(scanId)) byScan.get(scanId).remove(section);
            Map<Long, Set<Long>> chunks = byChunk.get(scanId);
            long chunk = ChunkPos.pack(SectionPos.x(section), SectionPos.z(section));
            if (chunks != null && chunks.containsKey(chunk)) {
                Set<Long> sections = chunks.get(chunk);
                sections.remove(section);
                if (sections.isEmpty()) chunks.remove(chunk);
            }
        }
    }

    /**
     * Line segments and face quads drawn per frame across every scan. A section is up to 867
     * segments, so this keeps very common blocks from stalling the frame; the nearest chunks are
     * drawn first and farther sections are omitted once it is spent.
     */
    static final int FRAME_BUDGET = 262_144;

    private long[] ringCosts = new long[0];
    // The sections in view this frame, in the order they were found, and what each would cost.
    private final LongArrayList visibleSections = new LongArrayList();
    private final List<List<Mesh>> visibleMeshes = new ArrayList<>();
    private final IntArrayList visibleRings = new IntArrayList();
    private final LongArrayList visibleCosts = new LongArrayList();

    private interface SectionVisitor {
        void visit(long section, List<Mesh> meshes, int ring);
    }

    /** {@code faceAlpha} is negative when faces are off; per-scan colors keep their own RGB. */
    void extract(
            LevelExtractionContext context,
            List<String> scanIds,
            int defaultColor,
            int faceAlpha,
            float width,
            boolean throughWalls) {
        frame++;
        try {
            draw(context, scanIds, defaultColor, faceAlpha, width, throughWalls);
        } finally {
            releaseUndrawn(frame - KEEP_PREPARED_FRAMES);
        }
    }

    /** Lets go of every prepared mesh, while scans are not drawn. */
    void releasePrepared() {
        releaseUndrawn(Long.MAX_VALUE);
    }

    private void releaseUndrawn(long before) {
        for (int i = preparedMeshes.size() - 1; i >= 0; i--) {
            Mesh mesh = preparedMeshes.get(i);
            if (mesh.drawnFrame >= before) continue;
            mesh.prepared = null;
            Mesh last = preparedMeshes.removeLast();
            if (i < preparedMeshes.size()) preparedMeshes.set(i, last);
        }
    }

    private void draw(
            LevelExtractionContext context,
            List<String> scanIds,
            int defaultColor,
            int faceAlpha,
            float width,
            boolean throughWalls) {
        if (scanIds.isEmpty()) return;
        int radius = Minecraft.getInstance().options.getEffectiveRenderDistance() + 1;
        var camera = context.camera().position();
        int cx = SectionPos.posToSectionCoord(camera.x),
                cz = SectionPos.posToSectionCoord(camera.z);
        var frustum = context.camera().getCullFrustum();
        boolean faces = faceAlpha >= 0;
        if (ringCosts.length != radius + 1) ringCosts = new long[radius + 1];
        Arrays.fill(ringCosts, 0);
        // One walk over the sections in view: what is drawn is picked from what it found.
        long total = 0;
        try {
            visit(
                    scanIds,
                    cx,
                    cz,
                    radius,
                    frustum,
                    (section, values, ring) -> {
                        long cost = cost(values, faces);
                        ringCosts[ring] += cost;
                        visibleSections.add(section);
                        visibleMeshes.add(values);
                        visibleRings.add(ring);
                        visibleCosts.add(cost);
                    });
            for (int ring = 0; ring <= radius; ring++) total += ringCosts[ring];
            if (total == 0) return;
            // Draw whole rings while they fit, then the next ring until the budget runs out.
            int limit = radius;
            long remaining = FRAME_BUDGET;
            if (total > FRAME_BUDGET) {
                for (int ring = 0; ring <= radius; ring++) {
                    if (ringCosts[ring] > remaining) {
                        limit = ring;
                        break;
                    }
                    remaining -= ringCosts[ring];
                }
            }
            long partial = total > FRAME_BUDGET ? remaining : Long.MAX_VALUE;
            try (var ignored = Gizmos.withCollector(collector)) {
                for (int i = 0; i < visibleSections.size(); i++) {
                    int ring = visibleRings.getInt(i);
                    if (ring > limit) continue;
                    if (ring == limit && total > FRAME_BUDGET) {
                        long cost = visibleCosts.getLong(i);
                        if (cost > partial) continue;
                        partial -= cost;
                    }
                    long section = visibleSections.getLong(i);
                    int x = SectionPos.x(section) << 4,
                            y = SectionPos.y(section) << 4,
                            z = SectionPos.z(section) << 4;
                    for (Mesh mesh : visibleMeshes.get(i)) {
                        int color = mesh.color == null ? defaultColor : mesh.color;
                        int fill = Strokes.fill(faces, Setting.withAlpha(color, faceAlpha));
                        if (mesh.prepared == null) preparedMeshes.add(mesh);
                        mesh.drawnFrame = frame;
                        var properties = Gizmos.addGizmo(mesh.gizmo(x, y, z, color, width, fill));
                        if (throughWalls) properties.setAlwaysOnTop();
                    }
                }
            }
            Minecraft.getInstance().levelRenderer.addMainThreadGizmos(collector.drainGizmos());
        } finally {
            visibleSections.clear();
            visibleMeshes.clear();
            visibleRings.clear();
            visibleCosts.clear();
        }
    }

    private static long cost(List<Mesh> meshes, boolean faces) {
        long cost = 0;
        for (Mesh mesh : meshes) cost += mesh.edges.length + (faces ? mesh.faces.length : 0);
        return cost;
    }

    /** Small scans iterate their own chunks; large ones walk the chunks in view distance. */
    private void visit(
            List<String> scanIds,
            int cx,
            int cz,
            int radius,
            Frustum frustum,
            SectionVisitor visitor) {
        long viewChunks = (2L * radius + 1) * (2L * radius + 1);
        for (String scanId : scanIds) {
            Map<Long, List<Mesh>> meshes = byScan.get(scanId);
            Map<Long, Set<Long>> chunks = byChunk.get(scanId);
            if (meshes == null || chunks == null || chunks.isEmpty()) continue;
            if (chunks.size() < viewChunks) {
                for (var entry : chunks.entrySet()) {
                    int ring =
                            Math.max(
                                    Math.abs(ChunkPos.getX(entry.getKey()) - cx),
                                    Math.abs(ChunkPos.getZ(entry.getKey()) - cz));
                    if (ring <= radius)
                        visitChunk(entry.getValue(), meshes, ring, frustum, visitor);
                }
                continue;
            }
            for (int chunkX = cx - radius; chunkX <= cx + radius; chunkX++)
                for (int chunkZ = cz - radius; chunkZ <= cz + radius; chunkZ++) {
                    Set<Long> sections = chunks.get(ChunkPos.pack(chunkX, chunkZ));
                    int ring = Math.max(Math.abs(chunkX - cx), Math.abs(chunkZ - cz));
                    if (sections != null) visitChunk(sections, meshes, ring, frustum, visitor);
                }
        }
    }

    private static void visitChunk(
            Set<Long> sections,
            Map<Long, List<Mesh>> meshes,
            int ring,
            Frustum frustum,
            SectionVisitor visitor) {
        for (long section : sections) {
            List<Mesh> values = meshes.get(section);
            if (values == null) continue;
            int x = SectionPos.x(section) << 4,
                    y = SectionPos.y(section) << 4,
                    z = SectionPos.z(section) << 4;
            if (frustum.isVisible(new AABB(x, y, z, x + 16, y + 16, z + 16)))
                visitor.visit(section, values, ring);
        }
    }
}
