package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Short-lived snapshots survive client-side source removal without retaining entities. Sources are
 * found by where they could match, so a blast checks only the ones near it: a TNT build sets off
 * hundreds in one tick, with hundreds more still waiting.
 */
final class ExplosionSources {
    /**
     * A snapshot and where it matches: within {@link #POSITION_TOLERANCE} of its origin, of its
     * short movement path ({@code sweepStart} to {@code sweepEnd}), or, when {@code interpolates},
     * of the path from its visible origin to the one the server last sent.
     */
    record Source(
            ExplosionKind kind,
            Vec3 origin,
            AABB box,
            Vec3 synchronizedOrigin,
            Vec3 sweepStart,
            Vec3 sweepEnd,
            boolean interpolates,
            long tick) {
        /** Every point a blast may be at to match it. */
        AABB reach() {
            return new AABB(sweepStart, sweepEnd)
                    .minmax(new AABB(origin, origin))
                    .inflate(POSITION_TOLERANCE);
        }
    }

    /**
     * The estimated kind and, when a source matched, its hitbox and UUID. Exposure leaves that
     * entity out: vanilla never damages or pushes an explosion's own source.
     */
    record Hint(ExplosionKind kind, AABB box, UUID source) {}

    private record SourceKey(UUID uuid, ExplosionKind kind) {}

    /** Enough for every explosive of a large TNT build; past it the oldest are forgotten. */
    private static final int MAX_SOURCES = 8192;

    private static final int RETAIN_TICKS = 5;
    private static final int MOVEMENT_TICKS = 3;
    private static final double POSITION_TOLERANCE = 2;

    /** Far beyond any source's matching sweep; farther entities keep this tick's scan. */
    private static final double RESCAN_RADIUS = 24;

    /** Side of the cells sources are found by, in blocks. */
    private static final int CELL = 4;

    /** A source reaching more cells than this, a fast projectile's, is checked for every blast. */
    private static final int MAX_CELLS = 64;

    private final Map<SourceKey, Source> sources = new LinkedHashMap<>();

    // Sources by the cells they reach, rebuilt when the sources changed since a blast last used it.
    private final Long2ObjectOpenHashMap<List<Map.Entry<SourceKey, Source>>> cells =
            new Long2ObjectOpenHashMap<>();
    private final List<Map.Entry<SourceKey, Source>> wide = new ArrayList<>();
    private boolean indexed;
    private long expiredAt = Long.MIN_VALUE;
    private long rescannedAt = Long.MIN_VALUE;

    void clear() {
        sources.clear();
        forgetIndex();
        expiredAt = rescannedAt = Long.MIN_VALUE;
    }

    void tick(ClientLevel level, long tick) {
        expire(tick);
        for (Entity entity : level.entitiesForRendering()) remember(entity, tick);
    }

    /** Forgets old snapshots; they only age when the tick changes. */
    private void expire(long tick) {
        if (tick == expiredAt) return;
        expiredAt = tick;
        if (sources.values().removeIf(source -> tick - source.tick() > RETAIN_TICKS)) forgetIndex();
    }

    /** Empties the index, so it does not keep forgotten sources in memory. */
    private void forgetIndex() {
        indexed = false;
        cells.clear();
        wide.clear();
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
        // The movement path keeps its allowance narrow, which covers fast falls and projectiles
        // without treating every nearby blast as that entity.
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
        Vec3 synchronizedOrigin = synchronizedPosition.add(0, offset, 0);
        Vec3 movement = motion.scale(MOVEMENT_TICKS);
        // Include pending interpolation, but don't sweep across unrelated teleport locations.
        boolean interpolates =
                origin.distanceToSqr(synchronizedOrigin)
                        <= Math.pow(movement.length() * 2 + POSITION_TOLERANCE, 2);
        SourceKey key = new SourceKey(entity.getUUID(), kind);
        sources.remove(key);
        sources.put(
                key,
                new Source(
                        kind,
                        origin,
                        entity.getBoundingBox(),
                        synchronizedOrigin,
                        synchronizedOrigin.subtract(movement),
                        synchronizedOrigin.add(movement),
                        interpolates,
                        tick));
        while (sources.size() > MAX_SOURCES) sources.remove(sources.keySet().iterator().next());
        indexed = false;
    }

    Hint resolve(ClientboundExplodePacket packet, ClientLevel level, long tick) {
        expire(tick);
        // Refresh possible sources, once a tick: a TNT chain sends its blasts together, before
        // any of their entities move, so rescanning for each would only repeat the work. Their
        // movement paths cover a tick of lag. Re-remembering them also keeps them ahead of the
        // MAX_SOURCES eviction.
        if (tick != rescannedAt) {
            rescannedAt = tick;
            double size = RESCAN_RADIUS * 2;
            for (Entity entity :
                    level.getEntities(
                            (Entity) null, AABB.ofSize(packet.center(), size, size, size)))
                remember(entity, tick);
        }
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
        Vec3 center = packet.center();
        index();
        Map.Entry<SourceKey, Source> nearest = null;
        double best = Double.POSITIVE_INFINITY;
        var near = cells.get(cell(center.x, center.y, center.z));
        for (var candidates : near == null ? List.of(wide) : List.of(near, wide))
            for (var entry : candidates) {
                Source source = entry.getValue();
                if (known != null
                        && source.kind() != known
                        && !(known == ExplosionKind.BREEZE_WIND_CHARGE
                                && source.kind() == ExplosionKind.WIND_CHARGED)) continue;
                if (known == null
                        && (source.kind() == ExplosionKind.WIND_CHARGE
                                || source.kind() == ExplosionKind.BREEZE_WIND_CHARGE
                                || source.kind() == ExplosionKind.WIND_CHARGED)) continue;
                double distance = distanceToMovement(source, center);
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

    /** Files each source under every cell its reach touches, oldest first as they match. */
    private void index() {
        if (indexed) return;
        indexed = true;
        cells.clear();
        wide.clear();
        for (var entry : sources.entrySet()) {
            AABB reach = entry.getValue().reach();
            int x0 = coordinate(reach.minX), y0 = coordinate(reach.minY);
            int z0 = coordinate(reach.minZ);
            int x1 = coordinate(reach.maxX), y1 = coordinate(reach.maxY);
            int z1 = coordinate(reach.maxZ);
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_CELLS) {
                wide.add(entry);
                continue;
            }
            for (int x = x0; x <= x1; x++)
                for (int y = y0; y <= y1; y++)
                    for (int z = z0; z <= z1; z++)
                        cells.computeIfAbsent(
                                        BlockPos.asLong(x, y, z), ignored -> new ArrayList<>())
                                .add(entry);
        }
    }

    private static int coordinate(double position) {
        return Mth.floor(position / CELL);
    }

    private static long cell(double x, double y, double z) {
        return BlockPos.asLong(coordinate(x), coordinate(y), coordinate(z));
    }

    private static double distanceToMovement(Source source, Vec3 center) {
        double distance = source.origin().distanceToSqr(center);
        distance =
                Math.min(
                        distance,
                        distanceToSegment(center, source.sweepStart(), source.sweepEnd()));
        if (source.interpolates())
            distance =
                    Math.min(
                            distance,
                            distanceToSegment(
                                    center, source.origin(), source.synchronizedOrigin()));
        return distance;
    }

    private static double distanceToSegment(Vec3 point, Vec3 start, Vec3 end) {
        double sx = end.x - start.x, sy = end.y - start.y, sz = end.z - start.z;
        double px = point.x - start.x, py = point.y - start.y, pz = point.z - start.z;
        double length = sx * sx + sy * sy + sz * sz;
        double fraction =
                length == 0 ? 0 : Math.clamp((px * sx + py * sy + pz * sz) / length, 0, 1);
        double dx = px - sx * fraction, dy = py - sy * fraction, dz = pz - sz * fraction;
        return dx * dx + dy * dy + dz * dz;
    }
}
