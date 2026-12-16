package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Short-lived snapshots survive client-side source removal without retaining entities. */
final class ExplosionSources {
    record Source(
            ExplosionKind kind,
            Vec3 origin,
            AABB box,
            Vec3 synchronizedOrigin,
            Vec3 motion,
            long tick) {}

    /**
     * The estimated kind and, when a source matched, its hitbox and UUID. Exposure leaves that
     * entity out: vanilla never damages or pushes an explosion's own source.
     */
    record Hint(ExplosionKind kind, AABB box, UUID source) {}

    private record SourceKey(UUID uuid, ExplosionKind kind) {}

    private static final int MAX_SOURCES = 512;
    private static final int RETAIN_TICKS = 5;
    private static final int MOVEMENT_TICKS = 3;
    private static final double POSITION_TOLERANCE = 2;

    /** Far beyond any source's matching sweep; farther entities keep this tick's scan. */
    private static final double RESCAN_RADIUS = 24;

    private final Map<SourceKey, Source> sources = new LinkedHashMap<>();

    void clear() {
        sources.clear();
    }

    void tick(ClientLevel level, long tick) {
        sources.values().removeIf(source -> tick - source.tick() > RETAIN_TICKS);
        for (Entity entity : level.entitiesForRendering()) remember(entity, tick);
    }

    void remember(Entity entity, long tick) {
        ExplosionKind kind = ExplosionKind.of(entity.getType());
        if (ExplosionKind.anchored(entity, kind)) remember(entity, kind, tick);
        if (entity instanceof LivingEntity living && living.hasEffect(MobEffects.WIND_CHARGED))
            remember(entity, ExplosionKind.WIND_CHARGED, tick);
    }

    private void remember(Entity entity, ExplosionKind kind, long tick) {
        double offset = ExplosionKind.originOffset(entity, kind);
        Vec3 origin = entity.position().add(0, offset, 0);
        // Visible positions can lag the last server update by several interpolation ticks.
        var interpolation = entity.getInterpolation();
        Vec3 synchronizedPosition =
                interpolation == null ? entity.position() : interpolation.position();
        Vec3 motion = entity.getDeltaMovement();
        if (entity instanceof AbstractMinecart cart
                && cart.getBehavior() instanceof NewMinecartBehavior behavior) {
            var steps =
                    behavior.lerpSteps.isEmpty() ? behavior.currentLerpSteps : behavior.lerpSteps;
            if (!steps.isEmpty()) {
                var last = steps.getLast();
                synchronizedPosition = last.position();
                motion = last.movement();
            }
        }
        SourceKey key = new SourceKey(entity.getUUID(), kind);
        sources.remove(key);
        sources.put(
                key,
                new Source(
                        kind,
                        origin,
                        entity.getBoundingBox(),
                        synchronizedPosition.add(0, offset, 0),
                        motion,
                        tick));
        while (sources.size() > MAX_SOURCES) sources.remove(sources.keySet().iterator().next());
    }

    Hint resolve(ClientboundExplodePacket packet, ClientLevel level, long tick) {
        // Refresh only possible sources: a TNT chain would otherwise rescan every entity per blast.
        // Re-remembering them also keeps them ahead of the MAX_SOURCES eviction.
        sources.values().removeIf(source -> tick - source.tick() > RETAIN_TICKS);
        double size = RESCAN_RADIUS * 2;
        for (Entity entity :
                level.getEntities((Entity) null, AABB.ofSize(packet.center(), size, size, size)))
            remember(entity, tick);
        // Vanilla mace Wind Burst shares the player projectile's sound, but has power 3.5.
        if (packet.explosionSound().equals(SoundEvents.WIND_CHARGE_BURST)
                && packet.radius() == 3.5F) return new Hint(ExplosionKind.OTHER, null, null);
        ExplosionKind known =
                packet.explosionSound().equals(SoundEvents.WIND_CHARGE_BURST)
                        ? ExplosionKind.WIND_CHARGE
                        : packet.explosionSound().equals(SoundEvents.BREEZE_WIND_CHARGE_BURST)
                                ? packet.radius() > 3
                                        ? ExplosionKind.WIND_CHARGED
                                        : ExplosionKind.BREEZE_WIND_CHARGE
                                : null;
        Map.Entry<SourceKey, Source> nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (var entry : sources.entrySet()) {
            Source source = entry.getValue();
            if (known != null
                    && source.kind() != known
                    && !(known == ExplosionKind.BREEZE_WIND_CHARGE
                            && source.kind() == ExplosionKind.WIND_CHARGED)) continue;
            if (known == null
                    && (source.kind() == ExplosionKind.WIND_CHARGE
                            || source.kind() == ExplosionKind.BREEZE_WIND_CHARGE
                            || source.kind() == ExplosionKind.WIND_CHARGED)) continue;
            double distance = distanceToMovement(source, packet.center());
            if (distance <= POSITION_TOLERANCE * POSITION_TOLERANCE && distance < best) {
                nearest = entry;
                best = distance;
            }
        }
        if (nearest == null) {
            return new Hint(known == null ? ExplosionKind.OTHER : known, null, null);
        }
        Source source = nearest.getValue();
        AABB box = source.box().move(packet.center().subtract(source.origin()));
        return new Hint(source.kind(), box, nearest.getKey().uuid());
    }

    private static double distanceToMovement(Source source, Vec3 center) {
        double distance = source.origin().distanceToSqr(center);
        // Sweep a short movement path, keeping the allowance narrow across that path. This
        // covers fast falls/projectiles without treating every nearby blast as that entity.
        Vec3 movement = source.motion().scale(MOVEMENT_TICKS);
        distance =
                Math.min(
                        distance,
                        distanceToSegment(
                                center,
                                source.synchronizedOrigin().subtract(movement),
                                source.synchronizedOrigin().add(movement)));
        // Include pending interpolation, but don't sweep across unrelated teleport locations.
        if (source.origin().distanceToSqr(source.synchronizedOrigin())
                <= Math.pow(movement.length() * 2 + POSITION_TOLERANCE, 2))
            distance =
                    Math.min(
                            distance,
                            distanceToSegment(
                                    center, source.origin(), source.synchronizedOrigin()));
        return distance;
    }

    private static double distanceToSegment(Vec3 point, Vec3 start, Vec3 end) {
        Vec3 segment = end.subtract(start);
        double length = segment.lengthSqr();
        if (length == 0) return point.distanceToSqr(start);
        double fraction = Math.clamp(point.subtract(start).dot(segment) / length, 0, 1);
        return point.distanceToSqr(start.add(segment.scale(fraction)));
    }
}
