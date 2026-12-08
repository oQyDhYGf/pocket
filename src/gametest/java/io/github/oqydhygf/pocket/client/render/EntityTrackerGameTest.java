package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.CuboidGizmo;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

@SuppressWarnings("UnstableApiUsage")
public final class EntityTrackerGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(client -> PreparedGeometryGameTest.verify());
        try (var game = createWorld(context)) {
            prepareGround(game);
            game.getServer()
                    .runCommand(
                            "summon minecraft:pig 0.5 5 5.5 {NoAI:1b,NoGravity:1b,Tags:[\"tracker-trail\"]}");
            game.getServer().runCommand("summon minecraft:pig 4.5 5 5.5 {NoAI:1b,NoGravity:1b}");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> {
                        int pigs = 0;
                        for (Entity entity : client.level.entitiesForRendering())
                            if (entity instanceof Pig) pigs++;
                        return pigs == 2;
                    });
            context.runOnClient(
                    client -> {
                        verifyIntersectionBudget(client);
                        var settings =
                                new PocketSettings(
                                        new ConfigStore(
                                                Path.of("unused-tracker.json"), message -> {}));
                        var tracker = new EntityTracker(settings);
                        settings.entityTracker.edit("true");
                        tracker.tick(client);
                        check(
                                tracker.tracks().size() == 2
                                        && tracker.tracks().stream()
                                                .noneMatch(
                                                        track -> track.entity() instanceof Player),
                                "An empty filter must track non-player entities and exclude players even when the local player is nearest");
                        tracker.reset(client.level);
                        settings.trackerTypes.edit(" minecraft:pig ");
                        settings.trackerHistoryTicks.edit("3");
                        settings.trackerLimit.edit("1");
                        tracker.tick(client);
                        check(
                                tracker.tracks().size() == 1,
                                "Track only the nearest matching entity");
                        var pig = (Pig) tracker.tracks().getFirst().entity();
                        AABB adult = pig.getBoundingBox();
                        pig.setPos(1.5, 5, 5.5);
                        tracker.tick(client);
                        check(
                                tracker.tracks().getFirst().positions().equals(List.of(adult)),
                                "The first past hitbox must exactly match the actual entity bounds");
                        AABB moved = pig.getBoundingBox();
                        pig.setPos(2.5, 5, 5.5);
                        pig.setBaby(true);
                        pig.refreshDimensions();
                        AABB baby = pig.getBoundingBox();
                        check(
                                baby.getXsize() < adult.getXsize(),
                                "The fixture must actually change the entity dimensions");
                        tracker.tick(client);
                        check(
                                tracker.tracks()
                                        .getFirst()
                                        .positions()
                                        .equals(List.of(adult, moved)),
                                "Old hitboxes must retain their original size after the entity becomes a baby");
                        pig.setPos(3.0, 5, 5.5);
                        tracker.tick(client);
                        check(
                                tracker.tracks()
                                        .getFirst()
                                        .positions()
                                        .equals(List.of(adult, moved, baby)),
                                "The tick setting must retain and render every past hitbox in the window");
                        settings.trackerBlockIntersections.edit("true");
                        settings.trackerColor.edit("#12AB3480");
                        settings.trackerLineThickness.edit("3");
                        settings.trackerThroughWalls.edit("false");
                        settings.trackerIntersectionColor.edit("#AB123480");
                        settings.trackerIntersectionLineThickness.edit("5");
                        settings.trackerIntersectionThroughWalls.edit("true");
                        var gizmos = draw(tracker, client.gameRenderer.mainCamera().position());
                        var past =
                                gizmos.stream()
                                        .filter(
                                                g ->
                                                        ((CuboidGizmo) g.gizmo()).style().stroke()
                                                                == settings.trackerColor.get())
                                        .toList();
                        var intersections =
                                gizmos.stream()
                                        .filter(
                                                g ->
                                                        ((CuboidGizmo) g.gizmo()).style().stroke()
                                                                == settings.trackerIntersectionColor
                                                                        .get())
                                        .toList();
                        check(
                                past.size() == 3
                                        && past.stream()
                                                .allMatch(
                                                        g ->
                                                                !g.isAlwaysOnTop()
                                                                        && ((CuboidGizmo) g.gizmo())
                                                                                        .style()
                                                                                        .strokeWidth()
                                                                                == 3F),
                                "History must use its own color, alpha, whole-pixel width and visibility");
                        var expected = new HashSet<AABB>();
                        EntityTracker.intersectedBlocks(pig.getBoundingBox())
                                .forEach(cell -> expected.add(new AABB(cell)));
                        check(
                                intersections.size() == expected.size()
                                        && intersections.stream()
                                                .allMatch(
                                                        g ->
                                                                expected.contains(
                                                                                ((CuboidGizmo)
                                                                                                g
                                                                                                        .gizmo())
                                                                                        .aabb())
                                                                        && g.isAlwaysOnTop()
                                                                        && ((CuboidGizmo) g.gizmo())
                                                                                        .style()
                                                                                        .strokeWidth()
                                                                                == 5F),
                                "Block intersections must highlight exactly the current cells, never cells from old hitboxes, with independent styling");
                        check(
                                gizmos.stream()
                                        .noneMatch(
                                                g -> ((CuboidGizmo) g.gizmo()).style().hasFill()),
                                "Faces must stay off until requested");
                        settings.trackerColor.faceFill().edit("true");
                        settings.trackerColor.faceOpacity().edit("40");
                        settings.trackerIntersectionColor.faceFill().edit("true");
                        var filled = draw(tracker, client.gameRenderer.mainCamera().position());
                        check(
                                filled.stream()
                                        .allMatch(
                                                g -> {
                                                    var style = ((CuboidGizmo) g.gizmo()).style();
                                                    return style.stroke()
                                                                    == settings.trackerColor.get()
                                                            ? style.fill() == 0x2812AB34
                                                            : style.fill()
                                                                    == settings
                                                                            .trackerIntersectionColor
                                                                            .faceColor();
                                                }),
                                "History and intersections faces must use their colors with their own face opacity");
                        settings.trackerColor.faceFill().edit("false");
                        settings.trackerIntersectionColor.faceFill().edit("false");
                        settings.trackerBlockIntersections.edit("false");
                        check(
                                draw(tracker, Vec3.ZERO).size() == 3,
                                "Turning off intersections must retain history outlines");
                        settings.trackerCurrentTick.edit("true");
                        tracker.tick(client);
                        check(
                                tracker.tracks().getFirst().positions().size() == 4
                                        && tracker.tracks()
                                                .getFirst()
                                                .positions()
                                                .getLast()
                                                .equals(pig.getBoundingBox())
                                        && draw(tracker, Vec3.ZERO).size() == 4,
                                "Including the current tick must add one hitbox to all three past ticks");
                        check(
                                draw(tracker, Vec3.ZERO).stream()
                                        .allMatch(
                                                g -> {
                                                    var style = ((CuboidGizmo) g.gizmo()).style();
                                                    return style.stroke()
                                                                    == settings.trackerColor.get()
                                                            && style.strokeWidth() == 3F
                                                            && !g.isAlwaysOnTop();
                                                }),
                                "The current tick must share history styling and visibility");
                        settings.trackerCurrentTick.edit("false");
                        tracker.tick(client);
                        var beforeFreeze = tracker.tracks().getFirst().positions();
                        var tickRate = client.level.tickRateManager();
                        boolean wasFrozen = tickRate.isFrozen();
                        try {
                            tickRate.setFrozen(true);
                            tickRate.tick();
                            for (int i = 0; i < 50; i++) tracker.tick(client);
                            check(
                                    tracker.tracks().getFirst().positions().equals(beforeFreeze),
                                    "Frozen client updates must neither consume nor duplicate history");
                            settings.trackerCurrentTick.edit("true");
                            for (int i = 0; i < 50; i++) tracker.tick(client);
                            var visible = tracker.tracks().getFirst().positions();
                            check(
                                    visible.size() == beforeFreeze.size() + 1
                                            && visible.subList(0, beforeFreeze.size())
                                                    .equals(beforeFreeze)
                                            && visible.getLast().equals(pig.getBoundingBox()),
                                    "A frozen current hitbox must not consume or duplicate the past-tick trail");
                            var fresh = new EntityTracker(settings);
                            fresh.tick(client);
                            check(
                                    fresh.tracks()
                                                    .getFirst()
                                                    .positions()
                                                    .equals(List.of(pig.getBoundingBox()))
                                            && draw(fresh, Vec3.ZERO).size() == 1,
                                    "The current hitbox must render when tracking starts while ticks are frozen");
                            settings.trackerCurrentTick.edit("false");
                            tracker.tick(client);
                            check(
                                    tracker.tracks().getFirst().positions().equals(beforeFreeze),
                                    "Turning off the current tick must preserve all frozen history");
                        } finally {
                            tickRate.setFrozen(wasFrozen);
                            tickRate.tick();
                        }
                        settings.trackerHistoryTicks.edit("1");
                        tracker.tick(client);
                        check(
                                tracker.tracks().getFirst().positions().size() == 1
                                        && draw(tracker, Vec3.ZERO).size() == 1,
                                "Reducing past ticks must also reduce the rendered count immediately");
                        settings.trackerHistoryTicks.edit("0");
                        tracker.tick(client);
                        check(
                                tracker.tracks().getFirst().positions().isEmpty()
                                        && draw(tracker, Vec3.ZERO).isEmpty(),
                                "Zero past ticks must hide every historical hitbox");
                        settings.trackerCurrentTick.edit("true");
                        tracker.tick(client);
                        check(
                                tracker.tracks()
                                                .getFirst()
                                                .positions()
                                                .equals(List.of(pig.getBoundingBox()))
                                        && draw(tracker, Vec3.ZERO).size() == 1,
                                "Zero past ticks with current tick enabled must draw only the current hitbox");
                        settings.trackerCurrentTick.edit("false");
                        settings.trackerHistoryTicks.edit("1");
                        settings.trackerDistance.edit("1");
                        tracker.tick(client);
                        check(
                                tracker.tracks().isEmpty(),
                                "Out-of-range entities must lose their history");
                        settings.trackerDistance.edit("32");
                        settings.trackerTypes.edit("item");
                        tracker.tick(client);
                        check(
                                tracker.tracks().isEmpty(),
                                "Changing the entity filter must remove excluded histories");
                        settings.trackerTypes.edit("player");
                        tracker.tick(client);
                        check(
                                tracker.tracks().size() == 1
                                        && tracker.tracks().getFirst().entity() == client.player,
                                "Players must include the local player when requested");
                        settings.entityTracker.edit("false");
                        tracker.tick(client);
                        check(
                                tracker.tracks().isEmpty() && draw(tracker, Vec3.ZERO).isEmpty(),
                                "Disabling the tracker must clear its history and stop all rendering");
                        settings.entityTracker.edit("true");
                        tracker.tick(client);
                        check(
                                tracker.tracks().getFirst().positions().isEmpty(),
                                "Re-enabling must start fresh without old history");
                        tracker.reset(null);
                        check(tracker.tracks().isEmpty(), "World changes must clear all histories");
                        settings.trackerTypes.edit("");
                        tracker.tick(client);
                        check(
                                tracker.tracks().stream()
                                        .noneMatch(track -> track.entity() instanceof Player),
                                "Clearing an explicit player filter must stop tracking players");
                    });
            String[] items = {"stone", "dirt", "sand", "gravel", "cobblestone"};
            for (int i = 0; i < items.length; i++)
                game.getServer()
                        .runCommand(
                                "summon minecraft:item "
                                        + (8.5 + i * 2)
                                        + " 5 9.5 {Item:{id:\"minecraft:"
                                        + items[i]
                                        + "\",count:1},NoGravity:1b,PickupDelay:32767}");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> {
                        int count = 0;
                        for (Entity entity : client.level.entitiesForRendering())
                            if (entity instanceof ItemEntity) count++;
                        return count == items.length;
                    });
            context.runOnClient(
                    client -> {
                        var settings =
                                new PocketSettings(
                                        new ConfigStore(
                                                Path.of("unused-tracker-items.json"),
                                                message -> {}));
                        var tracker = new EntityTracker(settings);
                        settings.entityTracker.edit("true");
                        settings.trackerTypes.edit("item");
                        tracker.tick(client);
                        tracker.tick(client);
                        check(
                                tracker.tracks().size() == items.length
                                        && tracker.tracks().stream()
                                                .allMatch(track -> track.positions().size() == 1),
                                "Every item must have one past hitbox");
                        Function<AABB, Entity> owner =
                                box ->
                                        tracker.tracks().stream()
                                                .filter(track -> track.positions().contains(box))
                                                .findFirst()
                                                .orElseThrow()
                                                .entity();
                        check(
                                draw(tracker, Vec3.ZERO).stream()
                                        .allMatch(
                                                g ->
                                                        ((CuboidGizmo) g.gizmo()).style().stroke()
                                                                == settings.trackerColor.get()),
                                "Items use the history color until ID groups are enabled");
                        String[] groups = {"#FF000180", "#00FF02", "#0003FF", "#FFFF04"};
                        for (int group = 0; group < groups.length; group++) {
                            settings.trackerItemGroupColors.get(group).edit(groups[group]);
                            settings.trackerItemGroupColors
                                    .get(group)
                                    .faceOpacity()
                                    .edit(Integer.toString(10 + group));
                        }
                        settings.trackerItemGroups.edit("true");
                        settings.trackerColor.faceFill().edit("true");
                        // Each group color has its own Faces switch.
                        settings.trackerItemGroupColors.forEach(
                                color -> color.faceFill().edit("true"));
                        var grouped = draw(tracker, Vec3.ZERO);
                        var seen = new HashSet<Integer>();
                        check(
                                grouped.size() == items.length
                                        && grouped.stream()
                                                .allMatch(
                                                        g -> {
                                                            var cuboid = (CuboidGizmo) g.gizmo();
                                                            int group =
                                                                    Math.floorMod(
                                                                            owner.apply(
                                                                                            cuboid
                                                                                                    .aabb())
                                                                                    .getId(),
                                                                            4);
                                                            seen.add(group);
                                                            var color =
                                                                    settings.trackerItemGroupColors
                                                                            .get(group);
                                                            return cuboid.style().stroke()
                                                                            == color.get()
                                                                    && cuboid.style().fill()
                                                                            == color.faceColor()
                                                                    && color.faceColor() >>> 24
                                                                            == 10 + group;
                                                        }),
                                "Each item must use its entity ID mod 4 group color and face opacity");
                        check(seen.size() > 1, "The fixture must cover several ID groups");
                        settings.overlays.edit("false");
                        check(
                                draw(tracker, Vec3.ZERO).isEmpty(),
                                "The global overlay switch must hide tracked hitboxes");
                    });
            context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
            clickButton(context, "Entity tracker");
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        PocketClient.settings().entityTracker.edit("true");
                        field(client.gui.screen(), "Past ticks").setValue("0");
                        check(
                                PocketClient.settings().trackerHistoryTicks.get() == 0,
                                "The Past ticks field must accept zero in the tracker settings");
                        search(client.gui.screen()).setValue("Include current tick");
                        check(
                                PocketClient.settings().store.settings().stream()
                                        .filter(
                                                setting ->
                                                        setting.category().equals("Entity tracker"))
                                        .noneMatch(
                                                setting ->
                                                        (setting.label()
                                                                        + " "
                                                                        + setting.section()
                                                                        + " "
                                                                        + setting.description())
                                                                .toLowerCase(Locale.ROOT)
                                                                .contains("debug")),
                                "Tracker UI text must describe block intersections without developer-tool terminology");
                    });
            clickButton(context, "Off");
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.settings().trackerCurrentTick.get(),
                                    "The current-tick setting must be editable through the regular tracker settings"));
            context.takeScreenshot("pocket-entity-tracker-current-tick");
            clickButton(context, "On");
            context.runOnClient(client -> search(client.gui.screen()).setValue(""));
            context.takeScreenshot("pocket-entity-tracker-settings");
            context.getInput().resizeWindow(640, 480);
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        search(client.gui.screen()).setValue("Block intersections");
                    });
            context.takeScreenshot("pocket-entity-tracker-intersections-compact");
            context.runOnClient(
                    client -> {
                        search(client.gui.screen()).setValue("ID mod 4");
                        checkLayout(client.gui.screen());
                    });
            context.takeScreenshot("pocket-entity-tracker-item-groups-compact");
            context.getInput().resizeWindow(1280, 720);
            context.runOnClient(client -> search(client.gui.screen()).setValue("ID mod 4"));
            context.takeScreenshot("pocket-entity-tracker-item-groups");
            context.runOnClient(client -> search(client.gui.screen()).setValue(""));
            clickButton(context, "Ranges");
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.takeScreenshot("pocket-settings-ranges-general");
            clickButton(context, "Rendering");
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.takeScreenshot("pocket-settings-rendering-general");
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
            game.getServer().runCommand("tp @a 2.5 6 -3 0 12");
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.entityTracker.edit("true");
                        settings.trackerTypes.edit("pig");
                        settings.trackerBlockIntersections.edit("true");
                        settings.trackerHistoryTicks.edit("30");
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            context.waitFor(
                    client ->
                            PocketClient.overlays().entityTracker().tracks().stream()
                                    .anyMatch(track -> track.positions().size() >= 10));
            for (int i = 0; i < 6; i++) {
                game.getServer()
                        .runCommand("tp @e[tag=tracker-trail] " + (0.5 + i * 0.6) + " 5 5.5");
                game.getConnection().waitForClientboundPackets();
                context.waitTicks(2);
            }
            game.getConnection().waitForChunksRender();
            context.takeScreenshot("pocket-entity-tracker-blocks");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().trackerColor.faceFill().edit("true");
                        PocketClient.settings().trackerIntersectionColor.faceFill().edit("true");
                    });
            context.waitTicks(1);
            context.takeScreenshot("pocket-entity-tracker-blocks-faces");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().trackerColor.faceFill().edit("false");
                        PocketClient.settings().trackerIntersectionColor.faceFill().edit("false");
                    });
        }
    }

    private static void verifyIntersectionBudget(Minecraft client) {
        var pigs = new ArrayList<Pig>();
        for (var entity : client.level.entitiesForRendering())
            if (entity instanceof Pig pig) pigs.add(pig);
        var original = pigs.stream().map(Entity::getBoundingBox).toList();
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-tracker-budget.json"), message -> {}));
        settings.entityTracker.edit("true");
        settings.trackerTypes.edit("pig");
        settings.trackerHistoryTicks.edit("0");
        settings.trackerCurrentTick.edit("true");
        settings.trackerBlockIntersections.edit("true");
        settings.trackerIntersectionColor.faceFill().edit("true");
        settings.trackerDistance.edit("128");
        var tracker = new EntityTracker(settings);
        try {
            // Same volume as a size-127 slime at scale 16, centered within drawing distance.
            double half = 0.52F * 127 * 16 / 2;
            pigs.get(0).setBoundingBox(new AABB(-half, -half, -half, half, half, half));
            var small = new AABB(1, 0, 1, 2, 1, 2);
            pigs.get(1).setBoundingBox(small);
            tracker.tick(client);
            var oversized = draw(tracker, Vec3.ZERO);
            var cells =
                    oversized.stream()
                            .filter(
                                    g ->
                                            ((CuboidGizmo) g.gizmo()).style().stroke()
                                                    == settings.trackerIntersectionColor.get())
                            .toList();
            check(
                    oversized.size() == 3
                            && cells.size() == 1
                            && ((CuboidGizmo) cells.getFirst().gizmo()).aabb().equals(small),
                    "Oversized grids must be skipped while current hitboxes and smaller entities still render");

            pigs.get(0).setBoundingBox(new AABB(0, 0, 0, 16, 16, 16));
            pigs.get(1).setBoundingBox(new AABB(16, 0, 0, 32, 16, 16));
            tracker.tick(client);
            for (int frame = 0; frame < 2; frame++) {
                var drawn = draw(tracker, Vec3.ZERO);
                check(
                        drawn.size() == EntityTracker.MAX_INTERSECTION_CELLS + 2,
                        "The cell budget must be shared by all entities and reset on the next frame");
            }
        } finally {
            for (int i = 0; i < pigs.size(); i++) pigs.get(i).setBoundingBox(original.get(i));
        }
    }

    private static List<SimpleGizmoCollector.GizmoInstance> draw(
            EntityTracker tracker, Vec3 camera) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            tracker.draw(camera);
        }
        return RenderTestSupport.logical(collector.drainGizmos());
    }
}
