package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.encyclopedia.VoxelCells;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.collection.NearestSelection;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Queries live world shapes; entity-dependent and moving-block shapes are never cached by state.
 */
final class BlockHitboxRenderer {
    static final double SEARCH_MARGIN = 1;

    private record Appearance(VoxelShape shape, int color, float width, PreparedGizmo gizmo) {}

    private record Nearby(BlockPos position, double distanceSquared) {}

    private final PocketSettings settings;
    private final ServerData server;
    private final Set<BlockPos> queriedPistons = new HashSet<>();
    private final Set<BlockPos> queriedShulkers = new HashSet<>();
    private final Map<BlockPos, Appearance> appearances = new HashMap<>();
    private ClientLevel world;
    private BlockHitboxShapes shapes;
    private List<BlockPos> nearby = List.of();

    BlockHitboxRenderer(PocketSettings settings) {
        this(settings, ServerData.INACTIVE);
    }

    BlockHitboxRenderer(PocketSettings settings, ServerData server) {
        this.settings = settings;
        this.server = server;
    }

    List<BlockPos> drainPistonQueries() {
        var positions = List.copyOf(queriedPistons);
        queriedPistons.clear();
        return positions;
    }

    List<BlockPos> drainShulkerQueries() {
        var positions = List.copyOf(queriedShulkers);
        queriedShulkers.clear();
        return positions;
    }

    List<BlockPos> targets() {
        return nearby;
    }

    void reset(ClientLevel level) {
        world = level;
        shapes = level == null ? null : new BlockHitboxShapes(level);
        nearby = List.of();
        appearances.clear();
        queriedPistons.clear();
        queriedShulkers.clear();
    }

    void tick(Minecraft client) {
        tick(client, client.gameRenderer.mainCamera().position());
    }

    void tick(Minecraft client, Vec3 camera) {
        if (world != client.level) reset(client.level);
        if (world == null || client.player == null || !settings.blockHitboxesActive()) {
            nearby = List.of();
            appearances.clear();
            queriedPistons.clear();
            queriedShulkers.clear();
            return;
        }
        if (!PocketSettings.HITBOXES_NEARBY.equals(settings.blockHitboxMode.get())) {
            nearby = List.of();
            return;
        }
        double radius = settings.blockHitboxRadius.get(), radiusSq = radius * radius;
        double searchRadius = radius + SEARCH_MARGIN;
        var nearest =
                new NearestSelection<Nearby>(
                        settings.blockHitboxLimit.get().intValue(),
                        Comparator.comparingDouble(Nearby::distanceSquared));
        for (BlockPos pos :
                BlockPos.betweenClosed(
                        BlockPos.containing(
                                camera.x - searchRadius,
                                camera.y - searchRadius,
                                camera.z - searchRadius),
                        BlockPos.containing(
                                camera.x + searchRadius,
                                camera.y + searchRadius,
                                camera.z + searchRadius))) {
            if (!loaded(pos)) continue;
            var state = world.getBlockState(pos);
            if (state.isAir()) continue;
            VoxelShape collision = shape(client, pos);
            if (collision.isEmpty()
                    || collision.bounds().move(pos).distanceToSqr(camera) > radiusSq) continue;
            double distance = distanceSquared(collision, pos, camera);
            if (distance <= radiusSq) nearest.add(new Nearby(pos.immutable(), distance));
        }
        nearby = nearest.sorted().stream().map(Nearby::position).toList();
    }

    void draw(Minecraft client, Vec3 camera, Predicate<AABB> visible) {
        draw(client, camera, visible, 1);
    }

    void draw(Minecraft client, Vec3 camera, Predicate<AABB> visible, float partialTick) {
        if (world != client.level) reset(client.level);
        if (world == null || client.player == null || !settings.blockHitboxesActive()) {
            appearances.clear();
            return;
        }
        List<BlockPos> selected = nearby;
        boolean area = PocketSettings.HITBOXES_NEARBY.equals(settings.blockHitboxMode.get());
        if (!area) {
            BlockPos target = target(client, partialTick);
            selected = target == null ? List.of() : List.of(target);
        }
        appearances.keySet().retainAll(selected);
        int color = settings.blockHitboxColor.get();
        if (color >>> 24 == 0) return;
        float width = Strokes.width(settings.blockHitboxLineThickness.get());
        double radiusSq = Math.pow(settings.blockHitboxRadius.get(), 2);
        for (BlockPos pos : selected) {
            if (!loaded(pos)) continue;
            VoxelShape shape = shape(client, pos);
            if (shape.isEmpty()
                    || area && distanceSquared(shape, pos, camera) > radiusSq
                    || !visible.test(shape.bounds().move(pos))) {
                appearances.remove(pos);
                continue;
            }
            Appearance cached = appearances.get(pos);
            if (cached == null
                    || cached.shape() != shape
                    || cached.color() != color
                    || cached.width() != width) {
                cached =
                        new Appearance(
                                shape,
                                color,
                                width,
                                new PreparedGizmo(
                                        List.of(
                                                new InternalHitboxGizmo(
                                                        VoxelCells.boxes(shape),
                                                        pos,
                                                        color,
                                                        width))));
                appearances.put(pos.immutable(), cached);
            }
            var properties = Gizmos.addGizmo(cached.gizmo());
            if (settings.blockHitboxThroughWalls.get()) properties.setAlwaysOnTop();
        }
    }

    private boolean loaded(BlockPos pos) {
        return world.getChunkSource()
                        .getChunk(pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.FULL, false)
                != null;
    }

    VoxelShape shape(Minecraft client, BlockPos pos) {
        var state = world.getBlockState(pos);
        if (state.is(Blocks.MOVING_PISTON)) {
            queriedPistons.add(pos.immutable());
            VoxelShape exact = server.pistonShape(world, pos);
            if (exact != null) return exact;
        }
        if (state.getBlock() instanceof ShulkerBoxBlock) {
            queriedShulkers.add(pos.immutable());
            VoxelShape exact = server.shulkerShape(world, pos);
            if (exact != null) return exact;
        }
        return shapes.get(
                state,
                pos,
                client.player,
                PocketSettings.CONTEXT_PLAYER.equals(settings.blockHitboxContext.get()));
    }

    /** Include collisions with no outline and shapes extending into a neighboring cell. */
    BlockPos target(Minecraft client, float partialTick) {
        var entity = client.getCameraEntity();
        if (entity == null) return null;
        Vec3 from = entity.getEyePosition(partialTick);
        double reach = client.player.blockInteractionRange();
        double distanceSq = reach * reach;
        BlockPos selected = null;
        if (client.hitResult != null && client.hitResult.getType() != HitResult.Type.MISS) {
            distanceSq = Math.min(distanceSq, from.distanceToSqr(client.hitResult.getLocation()));
            if (client.hitResult instanceof BlockHitResult hit
                    && loaded(hit.getBlockPos())
                    && !shape(client, hit.getBlockPos()).isEmpty()) selected = hit.getBlockPos();
        }
        Vec3 to = from.add(entity.getViewVector(partialTick).scale(Math.sqrt(distanceSq)));
        // Vanilla's largest static overhangs are half a block; moving pistons can be offset
        // a full block from their owning cell. A cell traversal alone misses these shapes.
        AABB search = new AABB(from, to).inflate(SEARCH_MARGIN);
        for (BlockPos pos :
                BlockPos.betweenClosed(
                        BlockPos.containing(search.minX, search.minY, search.minZ),
                        BlockPos.containing(search.maxX, search.maxY, search.maxZ))) {
            if (!loaded(pos) || world.getBlockState(pos).isAir()) continue;
            VoxelShape collision = shape(client, pos);
            var hit = collision.clip(from, to, pos);
            if (hit == null) continue;
            double distance = from.distanceToSqr(hit.getLocation());
            if (distance < distanceSq) {
                distanceSq = distance;
                selected = pos.immutable();
            }
        }
        return selected;
    }

    private static double distanceSquared(VoxelShape shape, BlockPos pos, Vec3 camera) {
        Vec3 local = camera.subtract(pos.getX(), pos.getY(), pos.getZ());
        return shape.closestPointTo(local)
                .map(point -> point.distanceToSqr(local))
                .orElse(Double.POSITIVE_INFINITY);
    }
}
