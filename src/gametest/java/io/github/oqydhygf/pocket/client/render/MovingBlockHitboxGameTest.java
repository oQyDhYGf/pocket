package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.encyclopedia.VoxelCells;
import io.github.oqydhygf.pocket.client.mixin.VoxelShapeAccessor;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.GizmoPrimitives;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Checks moving grids against native occupancy and independently generated cuboid strokes. */
final class MovingBlockHitboxGameTest {
    private record Movement(List<AABB> cells, Direction direction, boolean extending) {}

    static void verify(Minecraft client) {
        var pos = new BlockPos(0, 8, 0);
        var previous = client.level.getBlockState(pos);
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-moving-hitboxes.json"), ignored -> {}));
        settings.blockHitboxes.edit("true");
        settings.blockHitboxMode.edit("Nearby blocks");
        settings.blockHitboxRadius.edit("1");
        settings.blockHitboxLimit.edit("1");
        var renderer = new BlockHitboxRenderer(settings);
        var sampled = new HashSet<Movement>();
        int states = 0, movements = 0;
        try {
            var moving = Blocks.MOVING_PISTON.defaultBlockState();
            client.level.setBlock(pos, moving, 18);
            composter(client, renderer, settings, pos, moving);
            for (var block : BuiltInRegistries.BLOCK) {
                for (var state : block.getStateDefinition().getPossibleStates()) {
                    if (state.isAir()) continue;
                    boolean movable = false;
                    VoxelShape shape = null;
                    List<AABB> sourceCells = null;
                    for (var direction : Direction.values()) {
                        for (boolean extending : new boolean[] {true, false}) {
                            var movement = extending ? direction : direction.getOpposite();
                            if (!PistonBaseBlock.isPushable(
                                    state, client.level, pos, movement, false, direction)) continue;
                            movable = true;
                            if (shape == null) {
                                shape = state.getCollisionShape(client.level, pos);
                                sourceCells = cells(shape);
                            }
                            // Many block states share a grid; exercise each distinct grid in every
                            // legal direction and extension/retraction, without repeating its
                            // lines.
                            if (!sampled.add(new Movement(sourceCells, direction, extending)))
                                continue;
                            var piston =
                                    new PistonMovingBlockEntity(
                                            pos, moving, state, direction, extending, false);
                            var data = piston.getUpdateTag(client.level.registryAccess());
                            for (float progress : new float[] {0, 0.5F, 1}) {
                                data.putFloat("progress", progress);
                                piston.loadCustomOnly(
                                        TagValueInput.create(
                                                ProblemReporter.DISCARDING,
                                                client.level.registryAccess(),
                                                data));
                                client.level.setBlockEntity(piston);
                                var expected = piston.getCollisionShape(client.level, pos);
                                var translated =
                                        shape.move(
                                                piston.getXOff(1),
                                                piston.getYOff(1),
                                                piston.getZOff(1));
                                check(
                                        !Shapes.joinIsNotEmpty(
                                                expected, translated, BooleanOp.NOT_SAME),
                                        "Movement must preserve collision volume for " + state);
                                assertDrawn(client, renderer, settings, pos, expected);
                                movements++;
                            }
                        }
                    }
                    if (movable) states++;
                }
            }
            Pocket.LOGGER.info(
                    "Moving hitbox audit: {} movable states, {} distinct directional grids, {} movement snapshots; all native cells and emitted lines matched",
                    states,
                    sampled.size(),
                    movements);
        } finally {
            // Removing the synthetic entity first avoids finalTick placing its carried block.
            client.level.removeBlockEntity(pos);
            client.level.setBlock(pos, previous, 18);
        }
    }

    private static void composter(
            Minecraft client,
            BlockHitboxRenderer renderer,
            PocketSettings settings,
            BlockPos pos,
            BlockState moving) {
        var state = Blocks.COMPOSTER.defaultBlockState();
        var stationary = state.getCollisionShape(client.level, pos);
        var piston = new PistonMovingBlockEntity(pos, moving, state, Direction.EAST, true, false);
        var data = piston.getUpdateTag(client.level.registryAccess());
        data.putFloat("progress", 0.5F);
        piston.loadCustomOnly(
                TagValueInput.create(
                        ProblemReporter.DISCARDING, client.level.registryAccess(), data));
        client.level.setBlockEntity(piston);
        var nativeMoving = piston.getCollisionShape(client.level, pos);
        var translated = stationary.move(-0.5, 0, 0);
        check(
                !Shapes.joinIsNotEmpty(nativeMoving, translated, BooleanOp.NOT_SAME),
                "The moving composter must retain the stationary composter's collision volume");
        check(
                cells(nativeMoving).size() < cells(stationary).size(),
                "Vanilla's moving composter must expose the reduced native grid from optimization");
        assertDrawn(client, renderer, settings, pos, nativeMoving);
        Pocket.LOGGER.info(
                "Composter collision grid: {} stationary cells, {} moving cells at half extension; identical translated collision volume",
                cells(stationary).size(),
                cells(nativeMoving).size());
    }

    private static void assertDrawn(
            Minecraft client,
            BlockHitboxRenderer renderer,
            PocketSettings settings,
            BlockPos pos,
            VoxelShape expected) {
        var expectedCells = cells(expected);
        for (String context : List.of("Inspection", "Player")) {
            settings.blockHitboxContext.edit(context);
            // A point inside the native bounds selects even thin and offset collision shapes.
            Vec3 camera =
                    expected.isEmpty()
                            ? Vec3.atCenterOf(pos)
                            : expected.bounds().getCenter().add(pos.getX(), pos.getY(), pos.getZ());
            renderer.tick(client, camera);
            check(
                    sameCells(VoxelCells.boxes(renderer.shape(client, pos)), expectedCells),
                    "The overlay must preserve every occupied moving collision cell");
            var collector = new SimpleGizmoCollector();
            try (var ignored = Gizmos.withCollector(collector)) {
                renderer.draw(client, camera, bounds -> true);
            }
            var drawn = RenderTestSupport.logical(collector.drainGizmos());
            check(
                    drawn.size() == (expected.isEmpty() ? 0 : 1),
                    "Each moving collision must draw exactly when nonempty");
            if (expected.isEmpty()) continue;
            var gizmo = (InternalHitboxGizmo) drawn.getFirst().gizmo();
            check(
                    gizmo.position.equals(pos) && sameCells(gizmo.boxes, expectedCells),
                    "Submitted moving cells must retain all native coordinates and subdivisions");
            var actualLines = new Lines();
            gizmo.emit(actualLines, 1);
            var expectedLines = new Lines();
            for (var cell : expectedCells)
                new CuboidGizmo(
                                cell.move(pos),
                                GizmoStyle.stroke(
                                        settings.blockHitboxColor.get(),
                                        Strokes.width(settings.blockHitboxLineThickness.get())),
                                false)
                        .emit(expectedLines, 1);
            check(
                    actualLines.edges.equals(expectedLines.edges)
                            && actualLines.count == actualLines.edges.size(),
                    "Every native cell edge must be emitted once, including internal moving edges");
        }
    }

    private static boolean sameCells(List<AABB> actual, List<AABB> expected) {
        return actual.size() == expected.size()
                && new HashSet<>(actual).equals(new HashSet<>(expected));
    }

    private static List<AABB> cells(VoxelShape shape) {
        var grid = ((VoxelShapeAccessor) shape).pocket$voxels();
        var xs = shape.getCoords(Direction.Axis.X);
        var ys = shape.getCoords(Direction.Axis.Y);
        var zs = shape.getCoords(Direction.Axis.Z);
        var result = new ArrayList<AABB>();
        for (int x = 0; x < grid.getXSize(); x++)
            for (int y = 0; y < grid.getYSize(); y++)
                for (int z = 0; z < grid.getZSize(); z++)
                    if (grid.isFull(x, y, z))
                        result.add(
                                new AABB(
                                        xs.getDouble(x),
                                        ys.getDouble(y),
                                        zs.getDouble(z),
                                        xs.getDouble(x + 1),
                                        ys.getDouble(y + 1),
                                        zs.getDouble(z + 1)));
        return result;
    }

    private static final class Lines implements GizmoPrimitives {
        private record Edge(Set<Vec3> endpoints, int color, float width) {}

        final Set<Edge> edges = new HashSet<>();
        int count;

        @Override
        public void addLine(Vec3 from, Vec3 to, int color, float width) {
            edges.add(new Edge(Set.of(from, to), color, width));
            count++;
        }

        @Override
        public void addPoint(Vec3 point, int color, float size) {
            throw new AssertionError("Unexpected point");
        }

        @Override
        public void addText(Vec3 point, String text, TextGizmo.Style style) {
            throw new AssertionError("Unexpected text");
        }

        @Override
        public void addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            throw new AssertionError("Unexpected quad");
        }

        @Override
        public void addTriangleFan(Vec3[] points, int color) {
            throw new AssertionError("Unexpected triangle fan");
        }
    }
}
