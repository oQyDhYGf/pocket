package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.data.EntityTypeFilter;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.collection.NearestSelection;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Records real per-tick bounds and renders them without moving old boxes with the entity. When the
 * server runs this mod, the boxes are the server's, stamped with its game time; otherwise they are
 * the client's (interpolated) bounds, stamped with locally counted ticks.
 */
public final class EntityTracker {
    static final int MAX_INTERSECTION_CELLS = 4096;

    /**
     * History boxes drawn per frame. The settings allow 128 entities x 1,200 ticks; nearer entities
     * and newer boxes are kept, so a few long trails still draw in full.
     */
    static final int MAX_HISTORY_BOXES = 32_768;

    record Track(
            Entity entity,
            HitboxHistory history,
            List<AABB> positions,
            List<HistoryGizmo.Box> boxes) {}

    private final PocketSettings settings;
    private final ServerData server;
    private final Map<UUID, Track> histories = new HashMap<>();
    private List<Track> tracks = List.of();
    private List<Entity> candidates = List.of();
    private ClientLevel world;
    private long ticks;
    private boolean serverBoxes;
    private final EntityTypeFilter types = new EntityTypeFilter();

    public EntityTracker(PocketSettings settings) {
        this(settings, ServerData.INACTIVE);
    }

    EntityTracker(PocketSettings settings, ServerData server) {
        this.settings = settings;
        this.server = server;
    }

    List<Track> tracks() {
        return tracks;
    }

    List<Entity> candidates() {
        return candidates;
    }

    void reset(ClientLevel level) {
        world = level;
        ticks = 0;
        serverBoxes = false;
        histories.clear();
        tracks = List.of();
        candidates = List.of();
    }

    public void tick(Minecraft client) {
        if (world != client.level) reset(client.level);
        if (world == null || client.player == null || !settings.trackerActive()) {
            histories.clear();
            tracks = List.of();
            candidates = List.of();
            return;
        }
        if (serverBoxes != server.active()) {
            // Local tick counts and server game times can't share one history.
            reset(world);
            serverBoxes = server.active();
        }
        boolean advancing =
                !serverBoxes && !client.isPaused() && world.tickRateManager().runsNormally();
        if (advancing) ticks++;
        if (serverBoxes) ticks = server.gameTime();
        types.update(settings.trackerTypes.get());
        Vec3 camera = client.gameRenderer.mainCamera().position();
        double distanceSquared = Math.pow(settings.trackerDistance.get(), 2);
        Comparator<Entity> order =
                Comparator.comparingDouble(entity -> distanceToSqr(entity, camera));
        var queries =
                new NearestSelection<Entity>(serverBoxes ? SyncPayloads.MAX_WATCHED : 0, order);
        var nearest = new NearestSelection<Entity>(settings.trackerLimit.get().intValue(), order);
        for (Entity entity : world.entitiesForRendering()) {
            if (!matches(entity)) continue;
            queries.add(entity);
            if (distanceToSqr(entity, camera) <= distanceSquared) nearest.add(entity);
        }
        candidates = queries.sorted();
        List<Entity> selected = nearest.sorted();
        Set<UUID> ids = new HashSet<>();
        int pastTicks = settings.trackerHistoryTicks.get().intValue();
        tracks =
                selected.stream()
                        .map(
                                entity -> {
                                    UUID id = entity.getUUID();
                                    ids.add(id);
                                    Track previous = histories.get(id);
                                    HitboxHistory history =
                                            previous != null && previous.entity() == entity
                                                    ? previous.history()
                                                    : new HitboxHistory();
                                    if (serverBoxes)
                                        for (var box : server.drainBoxes(entity))
                                            history.record(box.tick(), box.box(), pastTicks);
                                    else if (advancing)
                                        history.record(ticks, entity.getBoundingBox(), pastTicks);
                                    AABB current = null;
                                    if (settings.trackerCurrentTick.get()) {
                                        var snapshot = server.snapshot(entity);
                                        current =
                                                snapshot == null
                                                        ? entity.getBoundingBox()
                                                        : snapshot.box();
                                    }
                                    var boxes = history.boxes(ticks, pastTicks, current);
                                    Track track =
                                            new Track(
                                                    entity,
                                                    history,
                                                    HitboxHistory.bounds(boxes),
                                                    boxes);
                                    histories.put(id, track);
                                    return track;
                                })
                        .toList();
        histories.keySet().retainAll(ids);
    }

    private boolean eligible(Entity entity, Vec3 camera, double distanceSquared) {
        return matches(entity) && distanceToSqr(entity, camera) <= distanceSquared;
    }

    private boolean matches(Entity entity) {
        return !entity.isRemoved()
                && (types.isEmpty() ? !(entity instanceof Player) : types.contains(entity));
    }

    private double distanceToSqr(Entity entity, Vec3 camera) {
        // Client prediction can keep moving after the server entity enters a non-ticking chunk.
        // Select and cull using the same authoritative bounds that supply the history.
        var snapshot = server.snapshot(entity);
        return snapshot == null
                ? entity.distanceToSqr(camera)
                : snapshot.box().getCenter().distanceToSqr(camera);
    }

    /** Item entities use their ID-mod-4 group color when that override is on. */
    Setting<Integer> historyColor(Entity entity) {
        return settings.trackerItemGroups.get() && entity instanceof ItemEntity
                ? settings.trackerItemGroupColors.get(
                        Math.floorMod(entity.getId(), PocketSettings.ITEM_GROUPS))
                : settings.trackerColor;
    }

    void draw(Vec3 camera) {
        if (!settings.trackerActive()) return;
        double distanceSquared = Math.pow(settings.trackerDistance.get(), 2);
        var intersections = new IntersectionFrame();
        float historyWidth = Strokes.width(settings.trackerLineThickness.get());
        // Tracks are nearest first; boxes are oldest first, ending with the current tick.
        List<Track> visible = new ArrayList<>();
        List<List<HistoryGizmo.Box>> drawn = new ArrayList<>();
        int remaining = MAX_HISTORY_BOXES;
        for (Track track : tracks) {
            if (!eligible(track.entity(), camera, distanceSquared)) continue;
            List<HistoryGizmo.Box> boxes = track.boxes();
            if (boxes.size() > remaining)
                boxes = boxes.subList(boxes.size() - remaining, boxes.size());
            remaining -= boxes.size();
            visible.add(track);
            drawn.add(boxes);
        }
        // Reserve storage in the group (opaque or translucent) each outline will use.
        int opaqueLines = 0, translucentLines = 0;
        for (int i = 0; i < visible.size(); i++) {
            int color = historyColor(visible.get(i).entity()).get();
            if (color >>> 24 == 0) continue;
            for (HistoryGizmo.Box box : drawn.get(i))
                if (box.center.distanceToSqr(camera) <= distanceSquared) {
                    if (color >>> 24 == 255) opaqueLines += 12;
                    else translucentLines += 12;
                }
        }
        reserve(0xFF000000, opaqueLines);
        reserve(0x80000000, translucentLines);
        for (int i = 0; i < visible.size(); i++) {
            Track track = visible.get(i);
            if (!drawn.get(i).isEmpty()) {
                Setting<Integer> color = historyColor(track.entity());
                var properties =
                        Gizmos.addGizmo(
                                new HistoryGizmo(
                                        drawn.get(i),
                                        camera,
                                        distanceSquared,
                                        color.get(),
                                        historyWidth,
                                        Strokes.fill(color.faceColor())));
                if (settings.trackerThroughWalls.get()) properties.setAlwaysOnTop();
            }
            if (!settings.trackerBlockIntersections.get()) continue;
            // Inspect only live bounds. Do not visit the blocks of historical hitboxes.
            var snapshot = server.snapshot(track.entity());
            AABB live = snapshot == null ? track.entity().getBoundingBox() : snapshot.box();
            intersections.emit(
                    live,
                    cell -> {
                        var properties =
                                Gizmos.cuboid(
                                        cell,
                                        Strokes.box(
                                                settings.trackerIntersectionColor.get(),
                                                settings.trackerIntersectionLineThickness.get(),
                                                Strokes.fill(
                                                        settings.trackerIntersectionColor
                                                                .faceColor())));
                        if (settings.trackerIntersectionThroughWalls.get())
                            properties.setAlwaysOnTop();
                    });
        }
    }

    private void reserve(int color, int lines) {
        if (lines == 0) return;
        var reservation = Gizmos.addGizmo(new LineReservation(color, lines));
        if (settings.trackerThroughWalls.get()) reservation.setAlwaysOnTop();
    }

    static Iterable<BlockPos> intersectedBlocks(AABB box) {
        return intersectedBlocks(box, MAX_INTERSECTION_CELLS);
    }

    private static Iterable<BlockPos> intersectedBlocks(AABB box, int budget) {
        if (budget <= 0
                || !Double.isFinite(box.minX)
                || !Double.isFinite(box.minY)
                || !Double.isFinite(box.minZ)
                || !Double.isFinite(box.maxX)
                || !Double.isFinite(box.maxY)
                || !Double.isFinite(box.maxZ)
                || box.getXsize() <= 0
                || box.getYsize() <= 0
                || box.getZsize() <= 0) return List.of();
        // Strict intersection: touching a cell face alone does not occupy that cell.
        double minX = Math.floor(box.minX),
                minY = Math.floor(box.minY),
                minZ = Math.floor(box.minZ);
        double maxX = Math.ceil(box.maxX) - 1,
                maxY = Math.ceil(box.maxY) - 1,
                maxZ = Math.ceil(box.maxZ) - 1;
        if (minX < Integer.MIN_VALUE
                || minY < Integer.MIN_VALUE
                || minZ < Integer.MIN_VALUE
                || maxX > Integer.MAX_VALUE
                || maxY > Integer.MAX_VALUE
                || maxZ > Integer.MAX_VALUE) return List.of();
        long x = (long) maxX - (long) minX + 1,
                y = (long) maxY - (long) minY + 1,
                z = (long) maxZ - (long) minZ + 1;
        // Check the whole grid before constructing an iterator; division avoids volume overflow.
        if (x <= 0 || y <= 0 || z <= 0 || x > budget || y > budget / x || z > budget / x / y)
            return List.of();
        return BlockPos.betweenClosed(
                (int) minX, (int) minY, (int) minZ, (int) maxX, (int) maxY, (int) maxZ);
    }

    /** Shared traversal and geometry limits, including visits to overlapping entities' cells. */
    static final class IntersectionFrame {
        private final Set<Long> drawn = new HashSet<>();
        private int remaining = MAX_INTERSECTION_CELLS;

        void emit(AABB box, Consumer<BlockPos> draw) {
            for (BlockPos cell : intersectedBlocks(box, remaining)) {
                remaining--;
                if (drawn.add(cell.asLong())) draw.accept(cell);
            }
        }
    }
}
