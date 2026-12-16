package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.prepareGround;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.setToggle;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.visualization.ExpandedSearchBounds;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

@SuppressWarnings("UnstableApiUsage")
public final class BlockRangeGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game = createWorld(context)) {
            prepareGround(game);
            context.runOnClient(
                    client -> {
                        for (Setting<?> setting : PocketClient.settings().store.settings()) {
                            if (setting.kind() == Setting.Kind.BOOLEAN
                                    && (setting.key().startsWith("blocks.")
                                            || setting.key().equals("ranges.expandedSearch")
                                            || setting.key().equals("ranges.itemMerging"))) {
                                setting.edit("true");
                            }
                        }
                    });
            game.getServer().runCommand("setblock -3 5 5 minecraft:hopper");
            game.getServer().runCommand("setblock 3 5 7 minecraft:sculk_sensor");
            game.getServer().runCommand("setblock 8 5 12 minecraft:calibrated_sculk_sensor");
            game.getServer().runCommand("setblock -2 5 3 minecraft:stone_pressure_plate");
            game.getServer().runCommand("setblock -1 5 3 minecraft:oak_pressure_plate");
            game.getServer().runCommand("setblock 0 5 3 minecraft:light_weighted_pressure_plate");
            game.getServer().runCommand("setblock 1 5 3 minecraft:heavy_weighted_pressure_plate");
            game.getServer().runCommand("setblock 4 5 3 minecraft:detector_rail");
            game.getServer().runCommand("setblock 4 4 4 minecraft:stone");
            game.getServer().runCommand("setblock 4 5 4 minecraft:stone");
            game.getServer().runCommand("setblock 4 6 4 minecraft:rail[shape=north_south]");
            game.getServer()
                    .runCommand("setblock 4 5 3 minecraft:detector_rail[shape=ascending_south]");
            game.getServer()
                    .runCommand(
                            "summon minecraft:item 1 5 5 {Item:{id:\"minecraft:stone\",count:8}}");
            game.getServer().runCommand("summon minecraft:hopper_minecart -5 5 5");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 8);
            testBlockSearches(context, game);
            testAdditionalRanges(context, game);
            testExpandedSearchRendering(context);
            context.runOnClient(
                    client -> {
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            game.getConnection().waitForChunksRender();
            context.takeScreenshot("pocket-block-ranges");
            context.runOnClient(
                    client -> {
                        GameTestSupport.setRangeFaces(true);
                    });
            context.waitTicks(1);
            context.takeScreenshot("pocket-block-ranges-faces");
            context.runOnClient(
                    client -> {
                        GameTestSupport.setRangeFaces(false);
                    });
            denseMaximumDistance(context);
        }
    }

    private static void testAdditionalRanges(
            ClientGameTestContext context, TestSingleplayerContext game) {
        game.getServer().runCommand("setblock -6 5 7 minecraft:tripwire");
        game.getServer().runCommand("setblock -8 5 10 minecraft:stone");
        game.getServer().runCommand("setblock -4 5 10 minecraft:stone");
        game.getServer().runCommand("setblock -7 5 10 minecraft:tripwire_hook[facing=east]");
        game.getServer().runCommand("setblock -5 5 10 minecraft:tripwire_hook[facing=west]");
        game.getServer().runCommand("setblock -6 5 10 minecraft:tripwire");
        game.getServer().runCommand("setblock 5 5 6 minecraft:oak_button[face=floor,facing=north]");
        game.getServer().runCommand("setblock 6 6 8 minecraft:stone");
        game.getServer()
                .runCommand("setblock 6 5 8 minecraft:bamboo_button[face=ceiling,facing=east]");
        game.getServer().runCommand("setblock 7 5 11 minecraft:stone");
        game.getServer()
                .runCommand("setblock 7 5 10 minecraft:warped_button[face=wall,facing=north]");
        game.getServer().runCommand("setblock 3 5 6 minecraft:stone_button[face=floor]");
        game.getServer()
                .runCommand("setblock 4 5 6 minecraft:polished_blackstone_button[face=floor]");
        game.getServer().runCommand("setblock -3 5 12 minecraft:sculk_shrieker");
        game.getServer().runCommand("setblock 0 5 12 minecraft:sculk_catalyst");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 15);
        context.runOnClient(
                client -> {
                    var ranges = PocketClient.overlays().trackedBlockRanges();
                    var detached = rangeAt(new BlockPos(-6, 5, 7));
                    var attached = rangeAt(new BlockPos(-6, 5, 10));
                    check(
                            !client.level
                                            .getBlockState(new BlockPos(-6, 5, 7))
                                            .getValue(TripWireBlock.ATTACHED)
                                    && client.level
                                            .getBlockState(new BlockPos(-6, 5, 10))
                                            .getValue(TripWireBlock.ATTACHED),
                            "The fixture must contain both detached string and a connected tripwire line");
                    check(
                            detached.box().equals(new AABB(-6, 5, 7, -5, 5.5, 8))
                                    && attached.box()
                                            .equals(
                                                    new AABB(
                                                            -6,
                                                            5 + 1.0 / 16,
                                                            10,
                                                            -5,
                                                            5 + 2.5 / 16,
                                                            11)),
                            "Tripwire must use vanilla's state-dependent entity detection heights");
                    check(
                            ranges.stream()
                                            .filter(
                                                    range ->
                                                            range.label()
                                                                    .startsWith(
                                                                            "Wooden button search"))
                                            .count()
                                    == 3,
                            "Floor, ceiling, and wall wooden buttons must be found, excluding stone and polished blackstone");
                    for (var range : ranges) {
                        if (range.label().startsWith("Sculk shrieker")
                                || range.label().startsWith("Sculk catalyst")) {
                            check(
                                    range.box() == null && range.radius() == 8,
                                    "Shriekers and catalysts must use 8-block event listener spheres");
                        }
                    }
                    check(
                            ranges.stream()
                                                    .filter(
                                                            range ->
                                                                    range.label()
                                                                            .startsWith(
                                                                                    "Sculk shrieker"))
                                                    .count()
                                            == 1
                                    && ranges.stream()
                                                    .filter(
                                                            range ->
                                                                    range.label()
                                                                            .startsWith(
                                                                                    "Sculk catalyst"))
                                                    .count()
                                            == 1,
                            "Both new sculk listener types must be discovered independently");
                    checkButtonStates(client);
                });
        game.getServer()
                .runCommand(
                        "setblock 5 5 6 minecraft:oak_button[face=floor,facing=north,powered=true]");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client ->
                        client.level
                                .getBlockState(new BlockPos(5, 5, 6))
                                .getValue(ButtonBlock.POWERED));
        context.runOnClient(
                client ->
                        check(
                                rangeAt(new BlockPos(5, 5, 6)).box().getYsize() == 1.0 / 16,
                                "A cached wooden button range must immediately shrink when the button becomes pressed"));
        for (var key :
                List.of(
                        "blocks.tripwire",
                        "blocks.woodenButtons",
                        "blocks.sculkShriekers",
                        "blocks.sculkCatalysts")) {
            int removed =
                    key.equals("blocks.tripwire") ? 2 : key.equals("blocks.woodenButtons") ? 3 : 1;
            setToggle(context, key, false);
            context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 15 - removed);
            setToggle(context, key, true);
            context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 15);
        }
        game.getServer()
                .runCommand("setblock 7 5 10 minecraft:stone_button[face=wall,facing=north]");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 14);
        game.getServer()
                .runCommand("setblock 7 5 10 minecraft:warped_button[face=wall,facing=north]");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 15);
    }

    private static BlockRangeRegistry.Range rangeAt(BlockPos position) {
        return PocketClient.overlays().trackedBlockRanges().stream()
                .filter(range -> BlockPos.containing(range.origin()).equals(position))
                .findFirst()
                .orElseThrow();
    }

    private static void checkButtonStates(Minecraft client) {
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-button-range-test.json"), message -> {}));
        var registry = new BlockRangeRegistry(settings);
        var buttons =
                registry.stateDefinitions().stream()
                        .filter(
                                definition ->
                                        definition.enabled().key().equals("blocks.woodenButtons"))
                        .findFirst()
                        .orElseThrow();
        BlockPos position = new BlockPos(5, 5, 6);
        int types = 0;
        for (var block : BuiltInRegistries.BLOCK) {
            if (!(block instanceof ButtonBlock)) continue;
            var state = block.defaultBlockState();
            check(
                    buttons.matches().test(state) == state.is(BlockTags.WOODEN_BUTTONS),
                    "Button matching must include every vanilla wooden family and exclude stone: "
                            + BuiltInRegistries.BLOCK.getKey(block));
            if (!state.is(BlockTags.WOODEN_BUTTONS)) continue;
            types++;
            for (var variant : block.getStateDefinition().getPossibleStates()) {
                var actual = buttons.range().apply(position, variant).box();
                var expected = variant.getShape(client.level, position).bounds().move(position);
                boolean wall = variant.getValue(ButtonBlock.FACE) == AttachFace.WALL;
                var axis = wall ? variant.getValue(ButtonBlock.FACING).getAxis() : Direction.Axis.Y;
                double depth = variant.getValue(ButtonBlock.POWERED) ? 1.0 / 16 : 2.0 / 16;
                check(
                        actual.equals(expected)
                                && axis.choose(
                                                actual.getXsize(),
                                                actual.getYsize(),
                                                actual.getZsize())
                                        == depth,
                        "Every button orientation and pressed state must use vanilla's outline box and depth");
            }
        }
        check(types >= 12, "All twelve vanilla wooden button families must be covered");
    }

    private static void testExpandedSearchRendering(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    var overlays = PocketClient.overlays();
                    var hopperToggle =
                            settings.store.settings().stream()
                                    .filter(
                                            setting ->
                                                    setting.key().equals("blocks.hopperMinecarts"))
                                    .findFirst()
                                    .orElseThrow();
                    boolean expandedSearch = settings.expandedSearch.get();
                    boolean rangeLabels = settings.rangeLabels.get();
                    boolean entityData = settings.entityData.get();
                    boolean itemMerging = settings.itemMerging.get();
                    String hopperMinecarts = hopperToggle.displayValue();
                    String thickness = settings.rangeLineThickness.displayValue();
                    String itemColor = settings.itemMergeColor.displayValue();
                    var camera = client.gameRenderer.mainCamera().position();
                    var item = findEntity(client, ItemEntity.class);
                    var hopper = findEntity(client, MinecartHopper.class);
                    var minecartColors =
                            List.of(
                                            "blocks.hopperMinecarts.suction.color",
                                            "blocks.hopperMinecarts.pickup.color")
                                    .stream()
                                    .map(
                                            key ->
                                                    (Integer)
                                                            settings.store.settings().stream()
                                                                    .filter(
                                                                            setting ->
                                                                                    setting.key()
                                                                                            .equals(
                                                                                                    key))
                                                                    .findFirst()
                                                                    .orElseThrow()
                                                                    .get())
                                    .toList();
                    try {
                        settings.rangeLabels.edit("true");
                        settings.entityData.edit("false");
                        settings.rangeLineThickness.edit("3");
                        settings.itemMergeColor.edit("#12AB3480");
                        for (boolean expanded : new boolean[] {false, true}) {
                            settings.expandedSearch.edit(Boolean.toString(expanded));
                            for (var range : overlays.trackedBlockRanges()) {
                                var collector = new SimpleGizmoCollector();
                                try (var ignored = Gizmos.withCollector(collector)) {
                                    overlays.beginSectionFrame(
                                            client.gameRenderer.mainCamera().position(),
                                            box -> true);
                                    overlays.drawRange(range);
                                }
                                var gizmos = collector.drainGizmos();
                                if (range.box() != null) {
                                    checkSearchBoxes(
                                            gizmos,
                                            List.of(range.box()),
                                            List.of(range.color()),
                                            expanded,
                                            range.label());
                                } else {
                                    check(
                                            gizmos.stream()
                                                    .noneMatch(
                                                            instance ->
                                                                    instance.gizmo()
                                                                            instanceof CuboidGizmo),
                                            "Sculk event listeners must not gain entity-query padding");
                                    check(
                                            gizmos.stream()
                                                            .filter(
                                                                    instance ->
                                                                            instance.gizmo()
                                                                                            instanceof
                                                                                            BlockSphereGizmo
                                                                                                    blocks
                                                                                    && blocks
                                                                                                    .lineThickness()
                                                                                            == 3F
                                                                                    && blocks
                                                                                                    .radius()
                                                                                            == range
                                                                                                    .radius())
                                                            .count()
                                                    == 1,
                                            "Expanded search must preserve every sculk listener radius");
                                }
                            }
                            for (float partialTick : new float[] {0, 0.5F, 1}) {
                                settings.itemMerging.edit("true");
                                hopperToggle.edit("false");
                                overlays.tick(client);
                                var collector = new SimpleGizmoCollector();
                                try (var ignored = Gizmos.withCollector(collector)) {
                                    overlays.beginSectionFrame(
                                            client.gameRenderer.mainCamera().position(),
                                            box -> true);
                                    overlays.drawEntities(client, camera, partialTick);
                                }
                                var gizmos = collector.drainGizmos();
                                checkSearchBoxes(
                                        gizmos,
                                        List.of(
                                                item.getBoundingBox()
                                                        .inflate(0.5, 0, 0.5)
                                                        .move(
                                                                item.getPosition(partialTick)
                                                                        .subtract(
                                                                                item.position()))),
                                        List.of(settings.itemMergeColor.get()),
                                        expanded,
                                        "Item merging");
                                check(
                                        gizmos.stream()
                                                .noneMatch(
                                                        instance ->
                                                                instance.gizmo()
                                                                        instanceof TextGizmo),
                                        "Item merging must render no text even when range labels are enabled");

                                settings.itemMerging.edit("false");
                                hopperToggle.edit("true");
                                overlays.tick(client);
                                collector = new SimpleGizmoCollector();
                                try (var ignored = Gizmos.withCollector(collector)) {
                                    overlays.beginSectionFrame(
                                            client.gameRenderer.mainCamera().position(),
                                            box -> true);
                                    overlays.drawEntities(client, camera, partialTick);
                                }
                                var interpolation =
                                        hopper.getPosition(partialTick).subtract(hopper.position());
                                checkSearchBoxes(
                                        collector.drainGizmos(),
                                        List.of(
                                                hopper.getSuckAabb()
                                                        .move(
                                                                hopper.getLevelX() - 0.5,
                                                                hopper.getLevelY() - 0.5,
                                                                hopper.getLevelZ() - 0.5)
                                                        .move(interpolation),
                                                hopper.getBoundingBox()
                                                        .inflate(0.25, 0, 0.25)
                                                        .move(interpolation)),
                                        minecartColors,
                                        expanded,
                                        "Both hopper-minecart queries");
                            }
                        }
                    } finally {
                        settings.expandedSearch.edit(Boolean.toString(expandedSearch));
                        settings.rangeLabels.edit(Boolean.toString(rangeLabels));
                        settings.entityData.edit(Boolean.toString(entityData));
                        settings.itemMerging.edit(Boolean.toString(itemMerging));
                        hopperToggle.edit(hopperMinecarts);
                        settings.rangeLineThickness.edit(thickness);
                        settings.itemMergeColor.edit(itemColor);
                        overlays.tick(client);
                    }
                });
    }

    private static <T extends Entity> T findEntity(Minecraft client, Class<T> type) {
        for (Entity entity : client.level.entitiesForRendering()) {
            if (type.isInstance(entity)) return type.cast(entity);
        }
        throw new AssertionError("Missing range fixture: " + type.getSimpleName());
    }

    static void checkSearchBoxes(
            List<SimpleGizmoCollector.GizmoInstance> gizmos,
            List<AABB> queries,
            List<Integer> colors,
            boolean expanded,
            String description) {
        var boxes =
                gizmos.stream()
                        .map(SimpleGizmoCollector.GizmoInstance::gizmo)
                        .filter(CuboidGizmo.class::isInstance)
                        .map(CuboidGizmo.class::cast)
                        .toList();
        Set<AABB> expectedSections = new HashSet<>();
        if (expanded)
            for (AABB query : queries)
                ExpandedSearchBounds.sections(ExpandedSearchBounds.of(query))
                        .forEach(expectedSections::add);
        int expectedBoxes = queries.size() * (expanded ? 2 : 1) + expectedSections.size();
        check(
                boxes.size() == expectedBoxes,
                description
                        + " must mark all covered subchunks and padding only when Expanded search is enabled");
        int index = 0;
        Set<AABB> seen = new HashSet<>();
        for (int i = 0; i < queries.size(); i++) {
            var query = queries.get(i);
            var inner = boxes.get(index++);
            check(
                    inner.aabb().equals(query)
                            && inner.style().stroke() == colors.get(i)
                            && inner.style().strokeWidth() == 3F,
                    description
                            + " must preserve the exact vanilla query, chosen color, and range thickness");
            if (expanded) {
                var outer = boxes.get(index++);
                var expected =
                        new AABB(
                                query.minX - 2,
                                query.minY - 4,
                                query.minZ - 2,
                                query.maxX + 2,
                                query.maxY,
                                query.maxZ + 2);
                check(
                        outer.aabb().equals(expected)
                                && outer.style().strokeWidth() == 3F
                                && outer.style().stroke()
                                        == ARGB.multiplyAlpha(colors.get(i), 0.5F),
                        description
                                + " must add fainter padding on X/Z and below without expanding the top");
                for (AABB section : ExpandedSearchBounds.sections(expected)) {
                    if (!seen.add(section)) continue;
                    var marker = boxes.get(index++);
                    check(
                            marker.aabb().equals(section)
                                    && marker.style().strokeWidth() == 3F
                                    && marker.style().stroke()
                                            == ARGB.multiplyAlpha(colors.get(i), 0.25F),
                            description
                                    + " must mark whole world-aligned subchunks using the range color and thickness");
                }
            }
        }
    }

    private record DenseFixture(
            BlockRangeScanner scanner,
            LevelChunk chunk,
            LevelChunkSection[] saved,
            int firstSection,
            Vec3 center,
            List<Double> expected) {}

    private static void denseMaximumDistance(ClientGameTestContext context) {
        DenseFixture fixture =
                context.computeOnClient(
                        client -> {
                            var settings =
                                    new PocketSettings(
                                            new ConfigStore(
                                                    Path.of("unused-dense-range-test.json"),
                                                    message -> {}));
                            var registry = new BlockRangeRegistry(settings);
                            settings.rangeDistance.edit("128");
                            settings.blockLimit.edit("16");
                            settings.store.settings().stream()
                                    .filter(
                                            setting ->
                                                    setting.key().equals("blocks.pressurePlates"))
                                    .forEach(setting -> setting.edit("true"));
                            var scanner = new BlockRangeScanner(settings, registry);
                            scanner.reset(client.level);
                            var chunk =
                                    client.level
                                            .getChunkSource()
                                            .getChunk(
                                                    0,
                                                    0,
                                                    net.minecraft.world.level.chunk.status
                                                            .ChunkStatus.FULL,
                                                    false);
                            var saved = new LevelChunkSection[7];
                            int firstSection = chunk.getSectionIndex(16);
                            var center = client.player.position();
                            var candidates = new ArrayList<BlockPos>();
                            for (int x = -2; x <= 1; x++) candidates.add(new BlockPos(x, 5, 3));
                            for (int section = 0; section < saved.length; section++) {
                                saved[section] = chunk.getSections()[firstSection + section];
                                var copy =
                                        new LevelChunkSection(
                                                saved[section].getStates().copy(),
                                                saved[section].getBiomes().copy());
                                for (int cell = 0; cell < 4096; cell++) {
                                    int x = cell & 15, z = cell >> 4 & 15, y = cell >> 8;
                                    copy.setBlockState(
                                            x,
                                            y,
                                            z,
                                            Blocks.STONE_PRESSURE_PLATE.defaultBlockState());
                                    candidates.add(new BlockPos(x, 16 + section * 16 + y, z));
                                }
                                chunk.getSections()[firstSection + section] = copy;
                            }
                            var expected =
                                    candidates.stream()
                                            .map(
                                                    position ->
                                                            Vec3.atCenterOf(position)
                                                                    .distanceToSqr(center))
                                            .filter(distance -> distance <= 128 * 128)
                                            .sorted()
                                            .limit(16)
                                            .toList();
                            return new DenseFixture(
                                    scanner, chunk, saved, firstSection, center, expected);
                        });
        var ticks = new AtomicInteger();
        var elapsed = new AtomicLong();
        var maximum = new AtomicLong();
        try {
            context.waitFor(
                    client -> {
                        long start = System.nanoTime();
                        fixture.scanner.tick(fixture.center);
                        long duration = System.nanoTime() - start;
                        elapsed.addAndGet(duration);
                        maximum.accumulateAndGet(duration, Math::max);
                        ticks.incrementAndGet();
                        return !fixture.scanner.busy();
                    },
                    300);
            context.runOnClient(
                    client -> {
                        var actual =
                                fixture.scanner.targets().stream()
                                        .map(
                                                target ->
                                                        Vec3.atCenterOf(target.position())
                                                                .distanceToSqr(fixture.center))
                                        .sorted()
                                        .toList();
                        check(
                                actual.equals(fixture.expected),
                                "Dense discovery at maximum distance must preserve the exact nearest-target limit");
                        Pocket.LOGGER.info(
                                "Range performance: 28,672 dense cells at distance 128, {} ticks, {} ms discovery, {} ms maximum tick",
                                ticks.get(),
                                elapsed.get() / 1e6,
                                maximum.get() / 1e6);
                    });
        } finally {
            context.runOnClient(
                    client -> {
                        for (int i = 0; i < fixture.saved.length; i++)
                            fixture.chunk.getSections()[fixture.firstSection + i] =
                                    fixture.saved[i];
                    });
        }
    }

    private static void testBlockSearches(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    var ranges = PocketClient.overlays().trackedBlockRanges();
                    check(
                            ranges.stream()
                                            .filter(
                                                    range ->
                                                            range.label()
                                                                    .startsWith(
                                                                            "Pressure plate search"))
                                            .count()
                                    == 4,
                            "Stone, wooden, light weighted, and heavy weighted pressure plates must all be scanned");
                    for (var range : ranges) {
                        if (range.label().startsWith("Pressure plate search")) {
                            BlockPos position = BlockPos.containing(range.origin());
                            var expected =
                                    new AABB(
                                            position.getX() + 1.0 / 16,
                                            position.getY(),
                                            position.getZ() + 1.0 / 16,
                                            position.getX() + 15.0 / 16,
                                            position.getY() + 0.25,
                                            position.getZ() + 15.0 / 16);
                            check(
                                    range.box().equals(expected),
                                    "Pressure plates must use vanilla's exact 14/16-wide, 1/4-high search box");
                        }
                    }
                    var hopperColor =
                            PocketClient.settings().store.settings().stream()
                                    .filter(setting -> setting.key().equals("blocks.hoppers.color"))
                                    .findFirst()
                                    .orElseThrow();
                    hopperColor.edit("#88CCFF");
                    check(
                            PocketClient.overlays().trackedBlockRanges().stream()
                                    .filter(range -> range.label().startsWith("Hopper pickup"))
                                    .allMatch(range -> range.color() == 0xFF88CCFF),
                            "Cached block ranges must immediately use edited colors");
                    var rail =
                            ranges.stream()
                                    .filter(
                                            range ->
                                                    range.label()
                                                            .startsWith("Detector rail search"))
                                    .findFirst()
                                    .orElseThrow();
                    check(
                            client.level
                                            .getBlockState(new BlockPos(4, 5, 3))
                                            .getValue(
                                                    net.minecraft.world.level.block
                                                            .DetectorRailBlock.SHAPE)
                                    == RailShape.ASCENDING_SOUTH,
                            "The detector-rail fixture must exercise a sloped rail");
                    check(
                            rail.box().equals(new AABB(4.2, 5, 3.2, 4.8, 5.8, 3.8)),
                            "A sloped detector rail must retain vanilla's 0.2 inset and 0.8-high search box");
                    check(
                            ranges.stream().filter(range -> range.radius() == 8).count() == 1
                                    && ranges.stream().filter(range -> range.radius() == 16).count()
                                            == 1,
                            "The combined sensor toggle must show exactly one regular and one calibrated sensor at their distinct radii");
                    check(
                            PocketClient.settings().store.settings().stream()
                                    .noneMatch(
                                            setting ->
                                                    setting.key()
                                                            .equals(
                                                                    "blocks.calibratedSculkSensors")),
                            "The obsolete calibrated-only sensor toggle must not appear in the menu");
                });
        setToggle(context, "blocks.pressurePlates", false);
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 4);
        setToggle(context, "blocks.detectorRails", false);
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 3);
        setToggle(context, "blocks.sculkSensors", false);
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 1);
        setToggle(context, "blocks.pressurePlates", true);
        setToggle(context, "blocks.detectorRails", true);
        setToggle(context, "blocks.sculkSensors", true);
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 8);
        context.runOnClient(client -> PocketClient.settings().blockLimit.edit("1"));
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 1);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.overlays()
                                        .trackedBlockRanges()
                                        .getFirst()
                                        .label()
                                        .startsWith("Pressure plate search"),
                                "The block count limit must prioritize nearby plain blocks alongside block entities"));
        context.runOnClient(client -> PocketClient.settings().blockLimit.edit("128"));
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 8);
        game.getServer().runCommand("setblock -2 5 3 minecraft:air");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 7);
        game.getServer().runCommand("setblock 4 5 3 minecraft:rail[shape=ascending_south]");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 6);
        game.getServer().runCommand("setblock -2 5 3 minecraft:stone_pressure_plate");
        game.getServer()
                .runCommand("setblock 4 5 3 minecraft:detector_rail[shape=ascending_south]");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> PocketClient.overlays().trackedBlockCount() == 8);
    }
}
