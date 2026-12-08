package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.visualization.PortalLinking;
import io.github.oqydhygf.pocket.visualization.ScaledChunkGrid;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gizmos.GizmoProperties;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Nether-scaled chunk borders and the linking range of a selected nether portal. The selection
 * outlives dimension changes, so a portal chosen on one side is analyzed on the other.
 */
public final class NetherOverlay {
    /** Vanilla's largest portal interior is 21 by 21. */
    private static final int MAX_PORTAL_BLOCKS = 21 * 21;

    /**
     * The client stands in the portal until the server moves it, so the level changes right after
     * the last contact; a lagging server gets a few seconds. Older contacts are not travel.
     */
    private static final long TRAVEL_WINDOW_MILLIS = 10_000;

    private static final int RESCAN_TICKS = 20;

    /** A portal interior, with the coordinate scale of the dimension it is in. */
    public record Portal(
            ResourceKey<Level> dimension,
            BlockPos min,
            BlockPos max,
            Direction.Axis axis,
            double scale) {
        AABB box() {
            return new AABB(
                    min.getX(),
                    min.getY(),
                    min.getZ(),
                    max.getX() + 1,
                    max.getY() + 1,
                    max.getZ() + 1);
        }

        ResourceKey<Level> destination() {
            return dimension == Level.NETHER ? Level.OVERWORLD : Level.NETHER;
        }
    }

    /** What the selected portal reaches in the loaded part of the destination. */
    record Analysis(
            PortalLinking.Targets targets,
            int radius,
            List<AABB> linked,
            List<AABB> others,
            boolean buildsNew,
            boolean partlyUnloaded) {}

    private record Contact(Portal portal, long millis) {}

    private final PocketSettings settings;
    private ClientLevel world;
    private Portal selected;
    private Contact contact;
    private Analysis analysis;
    private int rescan;
    private int recheck;

    NetherOverlay(PocketSettings settings) {
        this.settings = settings;
    }

    public Portal selected() {
        return selected;
    }

    Analysis analysis() {
        return analysis;
    }

    /** Forgets everything; the next server starts without a selection. */
    public void clear() {
        selected = null;
        contact = null;
        analysis = null;
    }

    void tick(Minecraft client) {
        ClientLevel level = client.level;
        if (level != world) {
            ClientLevel previous = world;
            world = level;
            analysis = null;
            rescan = 0;
            if (level != null && previous != null && contact != null) arrived(level);
        }
        if (level == null || client.player == null) return;
        // Dying in a portal and respawning on the other side is not travel.
        if (client.player.isDeadOrDying()) contact = null;
        else if (settings.portalLinking.get() && settings.portalAutoSelect.get()) {
            BlockPos touched = touchedPortal(client.player);
            if (touched != null) {
                long now = System.currentTimeMillis();
                boolean same =
                        contact != null
                                && contact.portal().dimension() == level.dimension()
                                && contact.portal().box().contains(Vec3.atCenterOf(touched));
                contact = new Contact(same ? contact.portal() : portalAt(level, touched), now);
            }
        }
        if (!settings.portalLinkingActive() || selected == null) {
            analysis = null;
            return;
        }
        if (level.dimension() == selected.dimension() && --recheck <= 0) {
            recheck = RESCAN_TICKS;
            selected = current(level, selected);
        }
        if (selected == null || level.dimension() != selected.destination()) {
            analysis = null;
            return;
        }
        if (analysis == null || --rescan <= 0) {
            rescan = RESCAN_TICKS;
            analysis =
                    analyze(
                            level,
                            selected,
                            client.player.getDimensions(Pose.STANDING),
                            client.player.chunkPosition(),
                            client.options.getEffectiveRenderDistance() + 3);
        }
    }

    /**
     * The selected portal as it stands now: rebuilt where its blocks changed shape, forgotten once
     * none are left. Unloaded portals keep their last known shape.
     */
    private static Portal current(ClientLevel level, Portal portal) {
        if (!level.hasChunk(portal.min().getX() >> 4, portal.min().getZ() >> 4)
                || !level.hasChunk(portal.max().getX() >> 4, portal.max().getZ() >> 4))
            return portal;
        for (BlockPos pos : BlockPos.betweenClosed(portal.min(), portal.max()))
            if (level.getBlockState(pos).is(Blocks.NETHER_PORTAL)) {
                Portal current = portalAt(level, pos.immutable());
                return current.equals(portal) ? portal : current;
            }
        return null;
    }

    private void arrived(ClientLevel level) {
        Contact last = contact;
        contact = null;
        if (!settings.portalLinking.get()
                || !settings.portalAutoSelect.get()
                || System.currentTimeMillis() - last.millis() > TRAVEL_WINDOW_MILLIS
                || level.dimension() != last.portal().destination()) return;
        selected = last.portal();
    }

    /** Selects the portal the player stands in or looks at; returns a message for the player. */
    public Component selectTargeted(Minecraft client) {
        BlockPos pos =
                client.player == null || client.level == null ? null : touchedPortal(client.player);
        if (pos == null
                && client.level != null
                && client.hitResult instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK
                && client.level.getBlockState(hit.getBlockPos()).is(Blocks.NETHER_PORTAL))
            pos = hit.getBlockPos();
        if (pos == null)
            return UiText.component("Look at a Nether portal or stand in one to select it.");
        selected = portalAt(client.level, pos);
        analysis = null;
        return UiText.component(
                settings.portalLinking.get()
                        ? "Selected the portal at %s, %s, %s."
                        : "Selected the portal at %s, %s, %s. Turn on Portal linking range to see where it leads.",
                selected.min().getX(),
                selected.min().getY(),
                selected.min().getZ());
    }

    public Component clearSelection() {
        boolean had = selected != null;
        selected = null;
        analysis = null;
        return UiText.component(had ? "Portal selection cleared." : "No portal is selected.");
    }

    /** A portal block the player's hitbox overlaps, as vanilla's inside check sees it. */
    private static BlockPos touchedPortal(Entity player) {
        AABB box = player.getBoundingBox().deflate(1.0E-5);
        for (BlockPos pos : BlockPos.betweenClosed(box))
            if (player.level().getBlockState(pos).is(Blocks.NETHER_PORTAL)) return pos.immutable();
        return null;
    }

    /** The connected portal plane around one block, bounded like vanilla's largest frame. */
    public static Portal portalAt(Level level, BlockPos start) {
        BlockState state = level.getBlockState(start);
        Direction.Axis axis =
                state.hasProperty(NetherPortalBlock.AXIS)
                        ? state.getValue(NetherPortalBlock.AXIS)
                        : Direction.Axis.X;
        Direction along = Direction.get(Direction.AxisDirection.POSITIVE, axis);
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start.immutable());
        seen.add(start.immutable());
        int minX = start.getX(), minY = start.getY(), minZ = start.getZ();
        int maxX = minX, maxY = minY, maxZ = minZ;
        while (!queue.isEmpty() && seen.size() <= MAX_PORTAL_BLOCKS) {
            BlockPos pos = queue.poll();
            minX = Math.min(minX, pos.getX());
            minY = Math.min(minY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxY = Math.max(maxY, pos.getY());
            maxZ = Math.max(maxZ, pos.getZ());
            for (BlockPos next :
                    List.of(
                            pos.relative(along),
                            pos.relative(along.getOpposite()),
                            pos.above(),
                            pos.below())) {
                // A touching portal of the other axis is a different portal.
                if (seen.contains(next) || level.getBlockState(next) != state) continue;
                seen.add(next);
                queue.add(next);
            }
        }
        return new Portal(
                level.dimension(),
                new BlockPos(minX, minY, minZ),
                new BlockPos(maxX, maxY, maxZ),
                axis,
                level.dimensionType().coordinateScale());
    }

    /**
     * Where the portal leads for an entity of {@code entity}'s size. Only chunks within {@code
     * chunkRadius} of {@code near} can be loaded, so the search stops there.
     */
    static Analysis analyze(
            ClientLevel level,
            Portal portal,
            EntityDimensions entity,
            ChunkPos near,
            int chunkRadius) {
        double scale = portal.scale() / level.dimensionType().coordinateScale();
        var border = level.getWorldBorder();
        // Vanilla clamps into [min, max - 1e-5] and then floors.
        int borderX = Mth.floor(border.getMinX()), borderZ = Mth.floor(border.getMinZ());
        var targets =
                PortalLinking.targets(
                        new PortalLinking.Source(
                                portal.min(),
                                portal.max(),
                                portal.axis(),
                                entity.width(),
                                entity.height()),
                        scale,
                        new PortalLinking.Range(
                                borderX, Math.max(borderX, Mth.floor(border.getMaxX() - 1.0E-5F))),
                        new PortalLinking.Range(
                                borderZ, Math.max(borderZ, Mth.floor(border.getMaxZ() - 1.0E-5F))));
        int radius = PortalLinking.searchRadius(level.dimension() == Level.NETHER);
        var searchX = targets.searchX(radius);
        var searchZ = targets.searchZ(radius);
        int fromX = Math.max(searchX.min() >> 4, near.x() - chunkRadius);
        int toX = Math.min(searchX.max() >> 4, near.x() + chunkRadius);
        int fromZ = Math.max(searchZ.min() >> 4, near.z() - chunkRadius);
        int toZ = Math.min(searchZ.max() >> 4, near.z() + chunkRadius);
        boolean unloaded =
                fromX != searchX.min() >> 4
                        || toX != searchX.max() >> 4
                        || fromZ != searchZ.min() >> 4
                        || toZ != searchZ.max() >> 4;
        Map<BlockPos, Direction.Axis> blocks = new HashMap<>();
        for (int chunkX = fromX; chunkX <= toX; chunkX++)
            for (int chunkZ = fromZ; chunkZ <= toZ; chunkZ++) {
                if (!(level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false)
                        instanceof LevelChunk chunk)) {
                    unloaded = true;
                    continue;
                }
                collectPortals(level, chunk, searchX, searchZ, blocks);
            }
        blocks.keySet().removeIf(pos -> !border.isWithinBounds(pos));
        List<Set<BlockPos>> groups = groups(blocks);
        List<AABB> boxes = new ArrayList<>();
        // A full rectangle is one candidate; odd shapes made with commands go block by block.
        List<PortalLinking.Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            Set<BlockPos> group = groups.get(i);
            AABB box = bounds(group);
            boxes.add(box);
            BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
            BlockPos max = BlockPos.containing(box.maxX - 1, box.maxY - 1, box.maxZ - 1);
            if ((long) Math.round(box.getXsize() * box.getYsize() * box.getZsize()) == group.size())
                candidates.add(new PortalLinking.Candidate(min, max, i));
            else for (BlockPos pos : group) candidates.add(PortalLinking.Candidate.block(pos, i));
        }
        var links = PortalLinking.links(targets, candidates, radius);
        List<AABB> linked = new ArrayList<>(), others = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++)
            (links.chosen().contains(i) ? linked : others).add(boxes.get(i));
        return new Analysis(targets, radius, linked, others, links.buildsNew(), unloaded);
    }

    private static void collectPortals(
            ClientLevel level,
            LevelChunk chunk,
            PortalLinking.Range searchX,
            PortalLinking.Range searchZ,
            Map<BlockPos, Direction.Axis> into) {
        LevelChunkSection[] sections = chunk.getSections();
        int baseX = chunk.getPos().getMinBlockX(), baseZ = chunk.getPos().getMinBlockZ();
        for (int index = 0; index < sections.length; index++) {
            LevelChunkSection section = sections[index];
            if (section == null
                    || section.hasOnlyAir()
                    || !section.maybeHas(state -> state.is(Blocks.NETHER_PORTAL))) continue;
            int baseY = (level.getMinSectionY() + index) << 4;
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        if (!state.is(Blocks.NETHER_PORTAL)) continue;
                        int worldX = baseX + x, worldZ = baseZ + z;
                        if (worldX < searchX.min()
                                || worldX > searchX.max()
                                || worldZ < searchZ.min()
                                || worldZ > searchZ.max()) continue;
                        into.put(
                                new BlockPos(worldX, baseY + y, worldZ),
                                state.getOptionalValue(NetherPortalBlock.AXIS)
                                        .orElse(Direction.Axis.X));
                    }
        }
    }

    /**
     * Portal blocks connected within their own plane, so each frame is outlined once. Portals built
     * back to back, or touching at a corner with the other axis, stay apart.
     */
    private static List<Set<BlockPos>> groups(Map<BlockPos, Direction.Axis> blocks) {
        Set<BlockPos> remaining = new HashSet<>(blocks.keySet());
        List<Set<BlockPos>> groups = new ArrayList<>();
        while (!remaining.isEmpty()) {
            BlockPos first = remaining.iterator().next();
            remaining.remove(first);
            Direction.Axis axis = blocks.get(first);
            Direction along = Direction.get(Direction.AxisDirection.POSITIVE, axis);
            Set<BlockPos> group = new HashSet<>();
            ArrayDeque<BlockPos> queue = new ArrayDeque<>(List.of(first));
            while (!queue.isEmpty()) {
                BlockPos pos = queue.poll();
                group.add(pos);
                for (Direction direction :
                        new Direction[] {
                            along, along.getOpposite(), Direction.UP, Direction.DOWN
                        }) {
                    BlockPos next = pos.relative(direction);
                    if (blocks.get(next) == axis && remaining.remove(next)) queue.add(next);
                }
            }
            groups.add(group);
        }
        return groups;
    }

    private static AABB bounds(Set<BlockPos> group) {
        AABB box = null;
        for (BlockPos pos : group) box = box == null ? new AABB(pos) : box.minmax(new AABB(pos));
        return box;
    }

    /** Coordinate scale of the dimension nether portals lead to from {@code level}. */
    static double otherScale(ClientLevel level) {
        boolean inNether = level.dimension() == Level.NETHER;
        var key = inNether ? BuiltinDimensionTypes.OVERWORLD : BuiltinDimensionTypes.NETHER;
        return level.registryAccess()
                .lookup(Registries.DIMENSION_TYPE)
                .flatMap(registry -> registry.getOptional(key))
                .map(DimensionType::coordinateScale)
                .orElse(inNether ? 1.0 : 8.0);
    }

    void draw(Minecraft client, Vec3 camera) {
        // Until the next tick, a new level still holds the old one's state.
        if (world == null || client.level != world || client.player == null) return;
        if (settings.netherChunksActive()) drawChunkGrid(camera);
        if (settings.portalLinkingActive() && selected != null) drawPortal(camera);
    }

    /**
     * Like vanilla's chunk borders (F3 + G), scaled: posts at the corners of the chunk you are in
     * and its neighbors, and walls around your chunk with a line at every section boundary.
     */
    private void drawChunkGrid(Vec3 camera) {
        // Portals light only in these two; elsewhere the grid would describe nothing.
        if (world.dimension() != Level.OVERWORLD && world.dimension() != Level.NETHER) return;
        double thisScale = world.dimensionType().coordinateScale();
        double otherScale = otherScale(world);
        if (thisScale == otherScale) return;
        var grid = ScaledChunkGrid.between(thisScale, otherScale);
        int color = settings.netherChunkColor.get();
        if (color >>> 24 == 0) return;
        float width = Strokes.width(settings.netherChunkLineThickness.get());
        boolean through = settings.netherChunkThroughWalls.get();
        double minY = world.getMinY(), maxY = world.getMaxY() + 1;
        long cellX = grid.cell(camera.x), cellZ = grid.cell(camera.z);
        // Darker shades, not transparency: translucent lines vanish behind terrain.
        int neighbor = ARGB.scaleRGB(color, 0.7F);
        for (long i = cellX - 1; i <= cellX + 2; i++)
            for (long j = cellZ - 1; j <= cellZ + 2; j++) {
                boolean own = (i == cellX || i == cellX + 1) && (j == cellZ || j == cellZ + 1);
                double x = grid.border(i), z = grid.border(j);
                line(
                        new Vec3(x, minY, z),
                        new Vec3(x, maxY, z),
                        own ? color : neighbor,
                        width,
                        through);
            }
        double x0 = grid.border(cellX), x1 = grid.border(cellX + 1);
        double z0 = grid.border(cellZ), z1 = grid.border(cellZ + 1);
        int faint = ARGB.scaleRGB(color, 0.55F);
        // This dimension's own chunk borders along the walls, where a wall spans several.
        innerBorders(
                x0,
                x1,
                camera.x,
                x -> {
                    line(new Vec3(x, minY, z0), new Vec3(x, maxY, z0), faint, 1, through);
                    line(new Vec3(x, minY, z1), new Vec3(x, maxY, z1), faint, 1, through);
                });
        innerBorders(
                z0,
                z1,
                camera.z,
                z -> {
                    line(new Vec3(x0, minY, z), new Vec3(x0, maxY, z), faint, 1, through);
                    line(new Vec3(x1, minY, z), new Vec3(x1, maxY, z), faint, 1, through);
                });
        for (double y = Math.ceil(minY / 16) * 16; y <= maxY; y += 16) {
            line(new Vec3(x0, y, z0), new Vec3(x1, y, z0), faint, width, through);
            line(new Vec3(x0, y, z1), new Vec3(x1, y, z1), faint, width, through);
            line(new Vec3(x0, y, z0), new Vec3(x0, y, z1), faint, width, through);
            line(new Vec3(x1, y, z0), new Vec3(x1, y, z1), faint, width, through);
        }
    }

    /**
     * This dimension's chunk borders strictly between {@code from} and {@code to}, within 128
     * blocks of {@code near}: custom coordinate scales can make a wall very long.
     */
    private static void innerBorders(double from, double to, double near, DoubleConsumer border) {
        double first = Math.max(Math.floor(from / 16) + 1, Math.floor((near - 128) / 16)) * 16;
        double last = Math.min(to, near + 128);
        for (double at = first; at < last; at += 16) border.accept(at);
    }

    private void drawPortal(Vec3 camera) {
        float width = Strokes.width(settings.portalLineThickness.get());
        boolean through = settings.portalThroughWalls.get();
        int target = settings.portalTargetColor.get();
        int targetFill = Strokes.fill(settings.portalTargetColor.faceColor());
        boolean labels = settings.portalLabels.get();
        if (world.dimension() == selected.dimension()) {
            AABB box = selected.box();
            style(Gizmos.cuboid(box, Strokes.style(target, width, targetFill)), through);
            return;
        }
        Analysis result = analysis;
        if (result == null) return;
        var targets = result.targets();
        AABB targetBox =
                new AABB(
                        targets.x().min(),
                        targets.y().min(),
                        targets.z().min(),
                        targets.x().max() + 1,
                        targets.y().max() + 1,
                        targets.z().max() + 1);
        var searchX = targets.searchX(result.radius());
        var searchZ = targets.searchZ(result.radius());
        AABB search =
                new AABB(
                        searchX.min(),
                        world.getMinY(),
                        searchZ.min(),
                        searchX.max() + 1,
                        world.getMaxY() + 1,
                        searchZ.max() + 1);
        int searchColor = settings.portalSearchColor.get();
        style(Gizmos.cuboid(search, Strokes.style(searchColor, width, 0)), through);
        // The square again at the target height, where it is easiest to read.
        double y = targetBox.minY + 0.02;
        line(
                new Vec3(search.minX, y, search.minZ),
                new Vec3(search.maxX, y, search.minZ),
                searchColor,
                width,
                through);
        line(
                new Vec3(search.minX, y, search.maxZ),
                new Vec3(search.maxX, y, search.maxZ),
                searchColor,
                width,
                through);
        line(
                new Vec3(search.minX, y, search.minZ),
                new Vec3(search.minX, y, search.maxZ),
                searchColor,
                width,
                through);
        line(
                new Vec3(search.maxX, y, search.minZ),
                new Vec3(search.maxX, y, search.maxZ),
                searchColor,
                width,
                through);
        style(Gizmos.cuboid(targetBox, Strokes.style(target, width, targetFill)), through);
        int linkColor = settings.portalLinkColor.get();
        for (AABB linked : result.linked())
            style(Gizmos.cuboid(linked.inflate(0.05), Strokes.style(linkColor, width, 0)), through);
        int faint = ARGB.multiplyAlpha(searchColor, 0.5F);
        for (AABB other : result.others())
            style(Gizmos.cuboid(other.inflate(0.05), Strokes.style(faint, width, 0)), through);
        if (!labels) return;
        List<String> lines = new ArrayList<>();
        lines.add(
                UiText.format(
                        "Target X %s, Y %s, Z %s",
                        span(targets.x()), span(targets.y()), span(targets.z())));
        // The server also knows portals in chunks this client has not loaded.
        boolean unloaded = result.partlyUnloaded();
        if (result.linked().isEmpty() && result.buildsNew())
            lines.add(
                    UiText.text(
                            unloaded
                                    ? "No loaded portal in range"
                                    : "No portal in range: creates a new one"));
        else if (result.buildsNew())
            lines.add(
                    UiText.text(
                            unloaded
                                    ? "Some positions find no loaded portal"
                                    : "Some positions create a new portal"));
        else if (result.linked().size() > 1)
            lines.add(UiText.text("Link depends on where you stand"));
        if (result.partlyUnloaded()) lines.add(UiText.text("Search area partly unloaded"));
        labels(
                lines,
                new Vec3(targetBox.getCenter().x, targetBox.maxY + 0.6, targetBox.getCenter().z),
                target,
                camera,
                through);
        for (AABB linked : result.linked()) {
            Vec3 at = new Vec3(linked.getCenter().x, linked.maxY + 0.5, linked.getCenter().z);
            label(UiText.text("Links here"), at, linkColor, scaleFor(camera, at), through);
        }
    }

    /** Stacked lines with the first on top, all ending just above {@code bottom}. */
    private static void labels(
            List<String> lines, Vec3 bottom, int color, Vec3 camera, boolean through) {
        float scale = scaleFor(camera, bottom);
        for (int i = 0; i < lines.size(); i++)
            label(
                    lines.get(i),
                    bottom.add(0, (lines.size() - 1 - i) * scale * 1.1, 0),
                    i == 0 ? color : ARGB.multiplyAlpha(color, 0.8F),
                    i == 0 ? scale : scale * 0.85F,
                    through);
    }

    private static String span(PortalLinking.Range range) {
        return range.min() == range.max()
                ? Integer.toString(range.min())
                : UiText.format("%s to %s", range.min(), range.max());
    }

    /** Labels grow with distance so far portals stay readable. */
    private static float scaleFor(Vec3 camera, Vec3 at) {
        return (float) Math.clamp(camera.distanceTo(at) * 0.025, 0.35, 4);
    }

    private static void line(Vec3 from, Vec3 to, int color, float width, boolean through) {
        style(Gizmos.line(from, to, color, width), through);
    }

    private static void label(String text, Vec3 at, int color, float scale, boolean through) {
        style(
                Gizmos.billboardText(
                        text, at, TextGizmo.Style.forColorAndCentered(color).withScale(scale)),
                through);
    }

    private static void style(GizmoProperties properties, boolean through) {
        if (through) properties.setAlwaysOnTop();
    }
}
