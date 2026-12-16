package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.data.EntityDataRegistry;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.collection.NearestSelection;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.visualization.ExpandedSearchBounds;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import io.github.oqydhygf.pocket.visualization.ExplosionLifetime;
import io.github.oqydhygf.pocket.visualization.SectionMarkers;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoProperties;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class OverlayRenderer {
    record Explosion(Vec3 center, float power, long tick, ExplosionKind kind, AABB sourceBox) {}

    private final PocketSettings settings;
    private final BlockRangeRegistry blockRanges;
    private final MobRangeRegistry mobRanges;
    private final MobFollowRanges followRanges;
    private final EntityDataRegistry entityData;
    private final ServerData server;
    private final ArrayDeque<Explosion> explosions = new ArrayDeque<>();
    private final ExplosionSources explosionSources = new ExplosionSources();
    private final EnumMap<ExplosionKind, Setting<Boolean>> explosionKinds =
            new EnumMap<>(ExplosionKind.class);
    private final SimpleGizmoCollector collector = new SimpleGizmoCollector();
    private final SectionMarkers sectionMarkers = new SectionMarkers();
    private final BlockRangeScanner blockScanner;
    private final EntityTracker entityTracker;
    private final ExplosionExposure exposure;
    private final BlockHitboxRenderer blockHitboxes;
    private final NetherOverlay nether;
    private ClientLevel world;
    private long explosionTicks;
    private List<Entity> entityRangeTargets = List.of();
    private List<Entity> entityRangeCandidates = List.of();

    public OverlayRenderer(
            PocketSettings settings,
            BlockRangeRegistry blockRanges,
            EntityDataRegistry entityData) {
        this(settings, blockRanges, entityData, ServerData.INACTIVE);
    }

    public OverlayRenderer(
            PocketSettings settings,
            BlockRangeRegistry blockRanges,
            EntityDataRegistry entityData,
            ServerData server) {
        this.settings = settings;
        this.server = server;
        this.followRanges = new MobFollowRanges(server);
        this.blockRanges = blockRanges;
        this.mobRanges = new MobRangeRegistry(settings, server);
        this.blockScanner = new BlockRangeScanner(settings, blockRanges);
        this.entityData = entityData;
        this.entityTracker = new EntityTracker(settings, server);
        this.exposure = new ExplosionExposure(settings, server);
        this.blockHitboxes = new BlockHitboxRenderer(settings, server);
        this.nether = new NetherOverlay(settings);
        for (ExplosionKind kind : ExplosionKind.values())
            explosionKinds.put(
                    kind,
                    settings.toggle(
                                    "explosions.types." + kind.key,
                                    "Explosions",
                                    kind.label,
                                    // Each type's name says what it includes; only the catch-all
                                    // needs explaining.
                                    kind == ExplosionKind.OTHER
                                            ? "Explosions whose source is not recognized. Without the server mod, every type is estimated."
                                            : "",
                                    true)
                            .inSection("Explosion types", 20)
                            .requires(settings.explosionOverlays));
    }

    int activeExplosionCount() {
        return explosions.size();
    }

    public NetherOverlay nether() {
        return nether;
    }

    EntityTracker entityTracker() {
        return entityTracker;
    }

    ExplosionExposure exposure() {
        return exposure;
    }

    private boolean recordsExplosions() {
        return settings.explosionsActive()
                && (settings.explosions.get()
                        || settings.explosionExposure.get() && settings.exposureRays.get());
    }

    List<Explosion> activeExplosions() {
        return List.copyOf(explosions);
    }

    int trackedBlockCount() {
        return blockScanner.targets().size();
    }

    List<BlockRangeRegistry.Range> trackedBlockRanges() {
        return blockScanner.targets().stream()
                .filter(target -> target.valid(world))
                .map(target -> target.range(world))
                .filter(Objects::nonNull)
                .toList();
    }

    MobRangeRegistry mobRanges() {
        return mobRanges;
    }

    List<Entity> trackedEntityRanges() {
        return entityRangeTargets;
    }

    /** Loaded tracker candidates, queried before display limits to recover client drift. */
    public List<Entity> trackedHistoryEntities() {
        return entityTracker.candidates();
    }

    /** Query candidates before display limits: client drift must not prevent server discovery. */
    public List<Entity> inspectedEntities() {
        List<Entity> exposed = exposure.inspectedEntities();
        if (exposed.isEmpty()) return entityRangeCandidates;
        if (entityRangeCandidates.isEmpty()) return exposed;
        List<Entity> all = new ArrayList<>(entityRangeCandidates.size() + exposed.size());
        all.addAll(entityRangeCandidates);
        all.addAll(exposed);
        return all;
    }

    List<MobRangeRegistry.Range> mobRanges(Entity entity) {
        return mobRanges.ranges(entity, followRanges.get(entity));
    }

    private void checkWorld(ClientLevel level) {
        if (world == level) return;
        world = level;
        explosionTicks = 0;
        explosions.clear();
        explosionSources.clear();
        WireSphereGizmo.clearGeometryCache();
        BlockSphereGizmo.clearGeometryCache();
        blockScanner.reset(level);
        entityRangeTargets = List.of();
        entityRangeCandidates = List.of();
        entityTracker.reset(level);
        exposure.reset();
        blockHitboxes.reset(level);
    }

    public void rememberExplosionSource(Entity entity) {
        checkWorld(Minecraft.getInstance().level);
        if (world != null && recordsExplosions()) explosionSources.remember(entity, explosionTicks);
    }

    /** Uses the server's description when it has this mod; otherwise estimates the source. */
    public void receiveExplosion(ClientboundExplodePacket packet) {
        if (!server.active()) {
            recordExplosion(packet);
            return;
        }
        SyncPayloads.Explosion known = server.takeExplosion(packet);
        if (known == null) record(packet, ExplosionKind.OTHER, null, List.of());
        else record(packet, known.kind(), known.source(), known.exposure());
    }

    /** Client-side estimate: matches the packet to a recently seen source entity. */
    public void recordExplosion(ClientboundExplodePacket packet) {
        record(packet, null, null, null);
    }

    private void record(
            ClientboundExplodePacket packet,
            ExplosionKind kind,
            AABB sourceBox,
            List<SyncPayloads.Exposed> serverExposure) {
        ClientLevel level = Minecraft.getInstance().level;
        checkWorld(level);
        float power = packet.radius();
        if (level == null || !recordsExplosions() || !Float.isFinite(power) || power <= 0) return;
        if (settings.explosionHold.get() + settings.explosionFade.get() == 0) return;
        UUID source = null;
        if (kind == null) {
            ExplosionSources.Hint hint = explosionSources.resolve(packet, level, explosionTicks);
            kind = hint.kind();
            sourceBox = hint.box();
            source = hint.source();
        }
        if (!explosionKinds.get(kind).get()) return;
        int limit = settings.explosionLimit.get().intValue();
        while (explosions.size() >= limit) exposure.forget(explosions.removeFirst());
        var explosion = new Explosion(packet.center(), power, explosionTicks, kind, sourceBox);
        explosions.addLast(explosion);
        if (serverExposure == null) exposure.capture(explosion, Minecraft.getInstance(), source);
        else exposure.capture(explosion, Minecraft.getInstance(), serverExposure);
    }

    public void tick(Minecraft client) {
        checkWorld(client.level);
        entityTracker.tick(client);
        exposure.tick(client);
        blockHitboxes.tick(client);
        nether.tick(client);
        server.requestPistons(client, blockHitboxes.drainPistonQueries());
        server.requestShulkers(client, blockHitboxes.drainShulkerQueries());
        if (world == null) return;
        // Server time synchronization may jump forward or backward. Count elapsed game
        // ticks locally so a fresh indicator keeps its configured hold/fade duration.
        if (!client.isPaused() && world.tickRateManager().runsNormally()) explosionTicks++;
        if (!recordsExplosions()) {
            explosions.clear();
            explosionSources.clear();
        } else if (!server.active() || !server.access().explosions()) {
            // Servers with this mod name the source, unless their settings keep it from this
            // player; only estimates need the snapshots.
            explosionSources.tick(world, explosionTicks);
        }
        double lifetime = settings.explosionHold.get() + settings.explosionFade.get();
        explosions.removeIf(
                explosion -> {
                    if ((explosionTicks - explosion.tick) / 20.0 < lifetime) return false;
                    exposure.forget(explosion);
                    return true;
                });
        while (explosions.size() > settings.explosionLimit.get().intValue())
            exposure.forget(explosions.removeFirst());

        Vec3 origin = client.gameRenderer.mainCamera().position();
        entityRangeTargets = selectEntityRanges(origin);
        // A disabled Ranges tab must not keep scanning chunks for targets it will not draw.
        if (settings.rangesActive()) blockScanner.tick(origin);
        else if (blockScanner.busy() || !blockScanner.targets().isEmpty())
            blockScanner.reset(world);
    }

    public void extract(LevelExtractionContext context) {
        Minecraft client = Minecraft.getInstance();
        checkWorld(context.level());
        if (world == null || !settings.overlays.get()) return;
        Vec3 camera = context.camera().position();
        beginSectionFrame(camera, context.camera().getCullFrustum()::isVisible);
        float partialTick = context.deltaTracker().getGameTimeDeltaPartialTick(false);
        // END_EXTRACTION runs after vanilla drains its main-thread gizmos. Submit our own
        // immutable gizmos to the renderer directly so they appear in the current frame.
        try (var ignored = Gizmos.withCollector(collector)) {
            blockHitboxes.draw(
                    client, camera, context.camera().getCullFrustum()::isVisible, partialTick);
            exposure.drawPoints(camera, partialTick);
            drawExplosions(camera, partialTick);
            double distanceSq = settings.rangeDistance.get() * settings.rangeDistance.get();
            boolean ranges = settings.rangesActive();
            for (BlockRangeScanner.Target target :
                    ranges ? blockScanner.targets() : List.<BlockRangeScanner.Target>of()) {
                if (!target.enabled().get()
                        || !target.valid(world)
                        || Vec3.atCenterOf(target.position()).distanceToSqr(camera) > distanceSq)
                    continue;
                var range = target.range(world);
                if (range == null) continue;
                drawRange(range);
                rangeStyle(
                        Gizmos.cuboid(
                                target.position(),
                                Strokes.box(
                                        ARGB.multiplyAlpha(
                                                settings.blockMarkerColor.get(), 2.0F / 3),
                                        1,
                                        0)));
            }
            drawEntities(client, camera, partialTick);
            entityTracker.draw(camera);
            nether.draw(client, camera);
        }
        client.levelRenderer.addMainThreadGizmos(collector.drainGizmos());
    }

    void beginSectionFrame(Vec3 camera, Predicate<AABB> visible) {
        double distance = SectionMarkers.DISTANCE;
        sectionMarkers.reset(new AABB(camera, camera).inflate(distance), visible);
    }

    void drawExplosions(Vec3 camera, float partialTick) {
        for (Explosion explosion : explosions) {
            if (!explosionKinds.get(explosion.kind()).get()) continue;
            double age = (explosionTicks - explosion.tick + partialTick) / 20.0;
            float alpha =
                    ExplosionLifetime.alpha(
                            age, settings.explosionHold.get(), settings.explosionFade.get());
            if (alpha <= 0) continue;
            exposure.drawExplosion(explosion, camera, alpha);
            if (!settings.explosions.get()
                    || explosion.center.distanceToSqr(camera)
                            > Math.pow(settings.explosionDistance.get(), 2)) continue;
            double radius =
                    explosion.power
                            * (PocketSettings.RADIUS_ENTITY_EFFECT.equals(
                                            settings.explosionRadius.get())
                                    ? 2
                                    : 1);
            int color = ARGB.multiplyAlpha(settings.explosionColor.get(), alpha);
            sphere(
                    explosion.center,
                    radius,
                    color,
                    settings.explosionLineThickness.get(),
                    Strokes.fill(ARGB.multiplyAlpha(settings.explosionColor.faceColor(), alpha)),
                    settings.explosionThroughWalls.get());
            visibility(
                    Gizmos.point(explosion.center, color, 5), settings.explosionThroughWalls.get());
            if (settings.explosionSourceHitbox.get() && explosion.sourceBox() != null)
                visibility(
                        Gizmos.cuboid(
                                explosion.sourceBox(),
                                Strokes.box(
                                        ARGB.multiplyAlpha(
                                                settings.explosionSourceHitboxColor.get(), alpha),
                                        settings.explosionSourceHitboxLineThickness.get(),
                                        Strokes.fill(
                                                ARGB.multiplyAlpha(
                                                        settings.explosionSourceHitboxColor
                                                                .faceColor(),
                                                        alpha)))),
                        settings.explosionSourceHitboxThroughWalls.get());
            if (settings.explosionLabels.get())
                label(
                        UiText.format("Explosion: %.2f blocks", radius),
                        explosion.center.add(0, radius + 0.25, 0),
                        color,
                        0.25F,
                        settings.explosionThroughWalls.get());
        }
    }

    void drawRange(BlockRangeRegistry.Range range) {
        if (range == null) return;
        int fill = Strokes.fill(range.fill());
        if (range.box() != null) searchBox(range.box(), range.color(), fill);
        else if (range.blocks())
            visibility(
                    Gizmos.addGizmo(
                            new BlockSphereGizmo(
                                    BlockPos.containing(range.origin()),
                                    (int) range.radius(),
                                    range.color(),
                                    Strokes.width(settings.rangeLineThickness.get()),
                                    fill)),
                    settings.rangeThroughWalls.get());
        else sphere(range.origin(), range.radius(), range.color(), fill);
        if (settings.rangeLabels.get())
            label(
                    range.box() == null
                            ? UiText.text(range.label())
                            : UiText.format("%s *", UiText.text(range.label())),
                    range.origin().add(0, 1.3, 0),
                    range.color(),
                    0.25F);
    }

    private List<Entity> selectEntityRanges(Vec3 camera) {
        entityRangeCandidates = List.of();
        if (!settings.rangesActive()) return List.of();
        if (!settings.itemMerging.get()
                && !blockRanges.hopperMinecarts.get()
                && mobRanges.definitions().stream().noneMatch(MobRangeRegistry.Definition::active))
            return List.of();
        int limit = settings.itemLimit.get().intValue();
        double distanceSquared = Math.pow(settings.rangeDistance.get(), 2);
        Comparator<Entity> nearest =
                Comparator.comparingDouble(entity -> server.distanceToSqr(entity, camera));
        NearestSelection<Entity> selected = new NearestSelection<>(limit, nearest);
        NearestSelection<Entity> candidates =
                new NearestSelection<>(server.active() ? SyncPayloads.MAX_WATCHED : 0, nearest);
        for (Entity entity : world.entitiesForRendering()) {
            boolean applicable =
                    settings.itemMerging.get() && entity instanceof ItemEntity
                            || blockRanges.hopperMinecarts.get() && entity instanceof MinecartHopper
                            || mobRanges.enabledFor(entity);
            if (!applicable || entity.isRemoved()) continue;
            candidates.add(entity);
            if (server.distanceToSqr(entity, camera) <= distanceSquared) selected.add(entity);
        }
        entityRangeCandidates = candidates.sorted();
        return selected.sorted();
    }

    void drawEntities(Minecraft client, Vec3 camera, float partialTick) {
        int drawnRanges = 0;
        double rangeDistanceSq = Math.pow(settings.rangeDistance.get(), 2);
        for (Entity entity : entityRangeTargets) {
            if (entity.isRemoved()) continue;
            Vec3 position = server.renderPosition(entity, partialTick);
            Vec3 interpolation =
                    server.snapshot(entity) == null
                            ? position.subtract(entity.position())
                            : Vec3.ZERO;
            AABB box = server.box(entity);
            if (drawnRanges < settings.itemLimit.get().intValue()
                    && server.distanceToSqr(entity, camera) <= rangeDistanceSq) {
                if (settings.itemMerging.get() && entity instanceof ItemEntity) {
                    searchBox(
                            box.inflate(0.5, 0, 0.5).move(interpolation),
                            settings.itemMergeColor.get(),
                            Strokes.fill(settings.itemMergeColor.faceColor()));
                    drawnRanges++;
                } else if (blockRanges.hopperMinecarts.get()
                        && entity instanceof MinecartHopper hopper) {
                    Vec3 origin = server.position(entity);
                    // Vanilla's suction shape is fixed; its world origin comes from the snapshot.
                    searchBox(
                            hopper.getSuckAabb()
                                    .move(origin.x - 0.5, origin.y, origin.z - 0.5)
                                    .move(interpolation),
                            blockRanges.minecartSuctionColor.get(),
                            Strokes.fill(blockRanges.minecartSuctionColor.faceColor()));
                    searchBox(
                            box.inflate(0.25, 0, 0.25).move(interpolation),
                            blockRanges.minecartPickupColor.get(),
                            Strokes.fill(blockRanges.minecartPickupColor.faceColor()));
                    if (settings.rangeLabels.get())
                        label(
                                UiText.text("Hopper minecart pickup *"),
                                position.add(0, 1.3, 0),
                                blockRanges.minecartSuctionColor.get(),
                                0.25F);
                    drawnRanges++;
                } else if (mobRanges.enabledFor(entity)) {
                    List<MobRangeRegistry.Range> ranges = mobRanges(entity);
                    for (int i = 0; i < ranges.size(); i++)
                        drawMobRange(
                                ranges.get(i),
                                interpolation,
                                position.add(
                                        0,
                                        box.maxY
                                                - server.position(entity).y
                                                + 0.35
                                                + (ranges.size() - i - 1) * 0.3,
                                        0));
                    drawnRanges++;
                }
            }
        }
        if (!settings.entityDataActive()) return;
        double entityDistanceSq = Math.pow(settings.entityDistance.get(), 2);
        for (EntityDataRegistry.Label data : entityData.labels()) {
            Entity entity = data.entity();
            if (entity.isRemoved() || server.distanceToSqr(entity, camera) > entityDistanceSq)
                continue;
            Vec3 position = server.renderPosition(entity, partialTick);
            List<EntityDataRegistry.Value> lines = data.values();
            float scale = settings.textScale.get().floatValue();
            double rowHeight = scale * 0.8;
            // Put the first field at the top, with the last field just above the entity.
            for (int i = 0; i < lines.size(); i++) {
                EntityDataRegistry.Value value = lines.get(i);
                int color =
                        value.color(
                                settings.entityLabelColor.get(),
                                settings.entityTrueColor.get(),
                                settings.entityFalseColor.get());
                label(
                        value.text(),
                        position.add(
                                0,
                                server.box(entity).maxY
                                        - server.position(entity).y
                                        + 0.35
                                        + (lines.size() - i - 1) * rowHeight,
                                0),
                        color,
                        scale,
                        settings.entityThroughWalls.get());
            }
        }
    }

    void drawMobRange(MobRangeRegistry.Range range, Vec3 interpolation) {
        drawMobRange(range, interpolation, range.origin().add(interpolation).add(0, 2.5, 0));
    }

    private void drawMobRange(
            MobRangeRegistry.Range range, Vec3 interpolation, Vec3 labelPosition) {
        Vec3 origin = range.origin().add(interpolation);
        Vec3 boxTranslation =
                range.blockAligned()
                        ? new Vec3(
                                Math.floor(origin.x) - Math.floor(range.origin().x),
                                Math.floor(origin.y) - Math.floor(range.origin().y),
                                Math.floor(origin.z) - Math.floor(range.origin().z))
                        : interpolation;
        int fill = Strokes.fill(range.fill());
        if (range.boxes().isEmpty()) sphere(origin, range.radius(), range.color(), fill);
        else
            for (AABB box : range.boxes()) {
                AABB interpolated = box.move(boxTranslation);
                if (range.expandedSearch()) searchBox(interpolated, range.color(), fill);
                else
                    rangeStyle(
                            Gizmos.cuboid(
                                    interpolated,
                                    Strokes.box(
                                            range.color(),
                                            settings.rangeLineThickness.get(),
                                            fill)));
            }
        if (!settings.rangeLabels.get()) return;
        String measurement;
        if (range.offsets() != null) {
            measurement = range.offsets();
        } else if (range.boxes().isEmpty()) {
            measurement = measurement(range.radius());
        } else {
            AABB box = range.boxes().getFirst().move(boxTranslation);
            measurement =
                    measurement(box.getXsize())
                            + " × "
                            + measurement(box.getYsize())
                            + " × "
                            + measurement(box.getZsize());
        }
        label(UiText.format("%s blocks", measurement), labelPosition, range.color(), 0.25F);
    }

    private static String measurement(double value) {
        // Keep actual hitbox dimensions without trailing zeros or behavior names.
        return String.format(Locale.ROOT, "%.2f", value).replaceFirst("\\.?0+$", "");
    }

    private void sphere(Vec3 center, double radius, int color, int fill) {
        sphere(
                center,
                radius,
                color,
                settings.rangeLineThickness.get(),
                fill,
                settings.rangeThroughWalls.get());
    }

    private void sphere(
            Vec3 center,
            double radius,
            int color,
            double lineThickness,
            int fill,
            boolean throughWalls) {
        visibility(
                Gizmos.addGizmo(
                        new WireSphereGizmo(
                                center,
                                radius,
                                color,
                                settings.sphereSegments.get().intValue(),
                                settings.sphereLineDensity.get().intValue(),
                                Strokes.width(lineThickness),
                                fill)),
                throughWalls);
    }

    /** Faces fill only the search box itself, never its padding or subchunk markers. */
    private void searchBox(AABB box, int color, int fill) {
        double thickness = settings.rangeLineThickness.get();
        rangeStyle(Gizmos.cuboid(box, Strokes.box(color, thickness, fill)));
        if (settings.expandedSearch.get()) {
            AABB expanded = ExpandedSearchBounds.of(box);
            rangeStyle(
                    Gizmos.cuboid(
                            expanded, Strokes.box(ARGB.multiplyAlpha(color, 0.5F), thickness, 0)));
            sectionMarkers.emit(
                    expanded,
                    section ->
                            rangeStyle(
                                    Gizmos.cuboid(
                                            section,
                                            Strokes.box(
                                                    ARGB.multiplyAlpha(color, 0.25F),
                                                    thickness,
                                                    0))));
        }
    }

    private void label(String text, Vec3 position, int color, float scale) {
        label(text, position, color, scale, settings.rangeThroughWalls.get());
    }

    private void label(String text, Vec3 position, int color, float scale, boolean throughWalls) {
        visibility(
                Gizmos.billboardText(
                        text,
                        position,
                        TextGizmo.Style.forColorAndCentered(color).withScale(scale)),
                throughWalls);
    }

    private void rangeStyle(GizmoProperties properties) {
        visibility(properties, settings.rangeThroughWalls.get());
    }

    private static void visibility(GizmoProperties properties, boolean throughWalls) {
        if (throughWalls) properties.setAlwaysOnTop();
    }
}
