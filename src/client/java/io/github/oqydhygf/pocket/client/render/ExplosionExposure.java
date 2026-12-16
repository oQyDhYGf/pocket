package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.data.EntityTypeFilter;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.collection.NearestSelection;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.visualization.ExposureSamples;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoProperties;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jspecify.annotations.Nullable;

/**
 * Live grids and immutable exposure snapshots for received explosions: exact when the server runs
 * this mod, otherwise estimated from the client's entity positions and blocks.
 */
final class ExplosionExposure {
    static final int MAX_LIVE_POINTS = 8_192;
    static final int MAX_CAPTURE_POINTS_PER_TICK = 8_192;
    static final int MAX_RETAINED_POINTS = 32_768;

    record Target(Entity entity, String type, Vec3 position, List<Vec3> points) {}

    record Sample(Vec3 position, boolean exposed) {}

    static final class Snapshot {
        private final String type;
        private final Vec3 entityPosition, labelPosition;
        private final List<Sample> samples;
        private final int exposed;
        private String percentage;
        private String labelTemplate, labelText;
        private Appearance appearance;

        private record Appearance(
                Vec3 origin,
                int exposedColor,
                int blockedColor,
                float size,
                float width,
                String label,
                int labelColor,
                float labelScale,
                PreparedGizmo gizmo) {}

        Snapshot(String type, Vec3 entityPosition, Vec3 labelPosition, List<Sample> samples) {
            this.type = type;
            this.entityPosition = entityPosition;
            this.labelPosition = labelPosition;
            this.samples = List.copyOf(samples);
            exposed = (int) samples.stream().filter(Sample::exposed).count();
        }

        String type() {
            return type;
        }

        Vec3 entityPosition() {
            return entityPosition;
        }

        List<Sample> samples() {
            return samples;
        }

        PreparedGizmo prepare(Vec3 origin, PocketSettings settings, float alpha) {
            int exposedColor = ARGB.multiplyAlpha(settings.exposureExposedColor.get(), alpha);
            int blockedColor = ARGB.multiplyAlpha(settings.exposureBlockedColor.get(), alpha);
            float size = Strokes.width(settings.exposurePointSize.get());
            float width = Strokes.width(settings.exposureLineThickness.get());
            String label = null;
            if (settings.exposureLabels.get()) {
                String template = UiText.text("Exposed: %s/%s (%s%%)");
                if (!template.equals(labelTemplate)) {
                    if (percentage == null)
                        percentage =
                                String.format(
                                        Locale.ROOT, "%.1f", 100.0 * exposed / samples.size());
                    labelTemplate = template;
                    // A translation with mismatched placeholders falls back to English here.
                    labelText =
                            UiText.format(
                                    "Exposed: %s/%s (%s%%)", exposed, samples.size(), percentage);
                }
                label = labelText;
            }
            int labelColor = ARGB.multiplyAlpha(settings.exposureLabelColor.get(), alpha);
            float labelScale = settings.exposureLabelScale.get().floatValue();
            Appearance previous = appearance;
            if (previous != null
                    && previous.origin().equals(origin)
                    && previous.exposedColor() == exposedColor
                    && previous.blockedColor() == blockedColor
                    && previous.size() == size
                    && previous.width() == width
                    && Objects.equals(previous.label(), label)
                    && previous.labelColor() == labelColor
                    && previous.labelScale() == labelScale) return previous.gizmo();
            var text =
                    label == null
                            ? null
                            : new TextGizmo(
                                    labelPosition,
                                    label,
                                    TextGizmo.Style.forColorAndCentered(labelColor)
                                            .withScale(labelScale));
            var prepared =
                    new PreparedGizmo(
                            List.of(
                                    new ExposureGizmo(
                                            origin,
                                            samples,
                                            exposedColor,
                                            blockedColor,
                                            width,
                                            size,
                                            text)));
            appearance =
                    new Appearance(
                            origin,
                            exposedColor,
                            blockedColor,
                            size,
                            width,
                            label,
                            labelColor,
                            labelScale,
                            prepared);
            return prepared;
        }
    }

    private record Observation(List<Snapshot> snapshots, int points) {}

    private final PocketSettings settings;
    private final ServerData server;
    private List<Target> targets = List.of();
    private List<Entity> inspected = List.of();
    private final Map<OverlayRenderer.Explosion, Observation> observations =
            new IdentityHashMap<>();
    private final ArrayDeque<OverlayRenderer.Explosion> observationOrder = new ArrayDeque<>();
    private int retainedPoints;
    private int capturePointsRemaining = MAX_CAPTURE_POINTS_PER_TICK;
    private final EntityTypeFilter types = new EntityTypeFilter();

    ExplosionExposure(PocketSettings settings) {
        this(settings, ServerData.INACTIVE);
    }

    ExplosionExposure(PocketSettings settings, ServerData server) {
        this.settings = settings;
        this.server = server;
    }

    List<Target> targets() {
        return targets;
    }

    List<Entity> inspectedEntities() {
        return inspected;
    }

    List<Snapshot> snapshots(OverlayRenderer.Explosion explosion) {
        Observation observation = observations.get(explosion);
        return observation == null ? List.of() : observation.snapshots();
    }

    void reset() {
        targets = List.of();
        inspected = List.of();
        capturePointsRemaining = MAX_CAPTURE_POINTS_PER_TICK;
        clearObservations();
    }

    private void clearObservations() {
        observations.clear();
        observationOrder.clear();
        retainedPoints = 0;
    }

    void forget(OverlayRenderer.Explosion explosion) {
        Observation removed = observations.remove(explosion);
        if (removed == null) return;
        retainedPoints -= removed.points();
        observationOrder.removeIf(retained -> retained == explosion);
    }

    void tick(Minecraft client) {
        capturePointsRemaining = MAX_CAPTURE_POINTS_PER_TICK;
        inspected = List.of();
        targets = select(client, null, null, MAX_LIVE_POINTS);
        if (!settings.exposureActive() || !settings.exposureRays.get()) clearObservations();
    }

    private void updateFilter() {
        types.update(settings.exposureTypes.get());
    }

    private boolean includes(String type) {
        return types.includes(type);
    }

    private static String type(Entity entity) {
        return EntityTypeFilter.typeId(entity.getType());
    }

    private static String type(EntityType<?> type) {
        return EntityTypeFilter.typeId(type);
    }

    private List<Target> select(
            Minecraft client,
            OverlayRenderer.Explosion explosion,
            @Nullable UUID source,
            int pointBudget) {
        updateFilter();
        if (client.level == null
                || client.player == null
                || !settings.exposureActive()
                || pointBudget <= 0) return List.of();
        Vec3 camera = client.gameRenderer.mainCamera().position();
        double distanceSquared = Math.pow(settings.exposureDistance.get(), 2);
        Comparator<Entity> order =
                Comparator.comparingDouble(entity -> server.distanceToSqr(entity, camera));
        var queries =
                new NearestSelection<Entity>(server.active() ? SyncPayloads.MAX_WATCHED : 0, order);
        var nearest =
                new NearestSelection<Entity>(settings.exposureEntityLimit.get().intValue(), order);
        for (Entity entity : client.level.entitiesForRendering()) {
            if (entity.isRemoved() || entity.getUUID().equals(source) || !includes(type(entity)))
                continue;
            queries.add(entity);
            if (server.distanceToSqr(entity, camera) <= distanceSquared
                    && (explosion == null
                            || ExposureSamples.inRange(
                                    server.position(entity),
                                    explosion.center(),
                                    explosion.power()))) nearest.add(entity);
        }
        if (explosion == null) inspected = queries.sorted();
        var selected = new ArrayList<Target>();
        for (Entity entity : nearest.sorted()) {
            var points = ExposureSamples.points(server.box(entity), pointBudget);
            if (points.isEmpty()) continue;
            pointBudget -= points.size();
            selected.add(new Target(entity, type(entity), server.position(entity), points));
        }
        return List.copyOf(selected);
    }

    /** Estimates from the client's view, leaving out the source, which vanilla never hits. */
    void capture(OverlayRenderer.Explosion explosion, Minecraft client, @Nullable UUID source) {
        if (!settings.exposureActive() || !settings.exposureRays.get()) return;
        var snapshots = new ArrayList<Snapshot>();
        int capturedPoints = 0;
        for (Target target : select(client, explosion, source, capturePointsRemaining)) {
            var samples = new ArrayList<Sample>();
            var collisionContext = CollisionContext.of(target.entity());
            for (Vec3 point : target.points()) {
                var collision =
                        client.level.clip(
                                new ClipContext(
                                        point,
                                        explosion.center(),
                                        ClipContext.Block.COLLIDER,
                                        ClipContext.Fluid.NONE,
                                        collisionContext));
                samples.add(new Sample(point, collision.getType() == HitResult.Type.MISS));
            }
            snapshots.add(
                    new Snapshot(
                            target.type(),
                            target.entity().position(),
                            labelPosition(target.entity().getBoundingBox()),
                            List.copyOf(samples)));
            capturedPoints += samples.size();
        }
        retain(explosion, snapshots, capturedPoints);
    }

    /** Uses the server's samples, taken where the entities really were when it exploded. */
    void capture(
            OverlayRenderer.Explosion explosion,
            Minecraft client,
            List<SyncPayloads.Exposed> server) {
        if (!settings.exposureActive() || !settings.exposureRays.get()) return;
        updateFilter();
        Vec3 camera = client.gameRenderer.mainCamera().position();
        double distanceSquared = Math.pow(settings.exposureDistance.get(), 2);
        var nearest =
                new NearestSelection<SyncPayloads.Exposed>(
                        settings.exposureEntityLimit.get().intValue(),
                        Comparator.comparingDouble(
                                entity -> entity.position().distanceToSqr(camera)));
        for (SyncPayloads.Exposed entity : server)
            if (includes(type(entity.type()))
                    && entity.position().distanceToSqr(camera) <= distanceSquared)
                nearest.add(entity);
        var snapshots = new ArrayList<Snapshot>();
        int capturedPoints = 0;
        for (SyncPayloads.Exposed entity : nearest.sorted()) {
            var points =
                    ExposureSamples.points(entity.box(), capturePointsRemaining - capturedPoints);
            // The server sampled the same vanilla grid; skip anything that does not line up.
            if (points.isEmpty() || points.size() != entity.samples()) continue;
            var samples = new ArrayList<Sample>(points.size());
            for (int i = 0; i < points.size(); i++)
                samples.add(new Sample(points.get(i), entity.exposed().get(i)));
            snapshots.add(
                    new Snapshot(
                            type(entity.type()),
                            entity.position(),
                            labelPosition(entity.box()),
                            samples));
            capturedPoints += samples.size();
        }
        retain(explosion, snapshots, capturedPoints);
    }

    private static Vec3 labelPosition(AABB box) {
        return new Vec3(box.getCenter().x, box.maxY + 0.25, box.getCenter().z);
    }

    private void retain(
            OverlayRenderer.Explosion explosion, List<Snapshot> snapshots, int capturedPoints) {
        capturePointsRemaining -= capturedPoints;
        if (snapshots.isEmpty()) return;
        forget(explosion);
        while (retainedPoints + capturedPoints > MAX_RETAINED_POINTS)
            forget(observationOrder.getFirst());
        observations.put(explosion, new Observation(List.copyOf(snapshots), capturedPoints));
        observationOrder.addLast(explosion);
        retainedPoints += capturedPoints;
    }

    void drawPoints(Vec3 camera, float partialTick) {
        if (!settings.exposureActive()) return;
        updateFilter();
        double distanceSquared = Math.pow(settings.exposureDistance.get(), 2);
        for (Target target : targets) {
            if (target.entity().isRemoved()
                    || !includes(target.type())
                    || server.distanceToSqr(target.entity(), camera) > distanceSquared) continue;
            Vec3 interpolation =
                    server.snapshot(target.entity()) == null
                            ? target.entity().getPosition(partialTick).subtract(target.position())
                            : Vec3.ZERO;
            for (Vec3 point : target.points())
                style(
                        Gizmos.point(
                                point.add(interpolation),
                                settings.exposurePointColor.get(),
                                Strokes.width(settings.exposurePointSize.get())));
        }
    }

    void drawExplosion(OverlayRenderer.Explosion explosion, Vec3 camera, float alpha) {
        if (!settings.exposureActive() || !settings.exposureRays.get() || alpha <= 0) return;
        updateFilter();
        double distanceSquared = Math.pow(settings.exposureDistance.get(), 2);
        for (Snapshot snapshot : snapshots(explosion)) {
            if (!includes(snapshot.type())
                    || snapshot.entityPosition().distanceToSqr(camera) > distanceSquared) continue;
            style(Gizmos.addGizmo(snapshot.prepare(explosion.center(), settings, alpha)));
        }
    }

    private void style(GizmoProperties properties) {
        if (settings.exposureThroughWalls.get()) properties.setAlwaysOnTop();
    }
}
