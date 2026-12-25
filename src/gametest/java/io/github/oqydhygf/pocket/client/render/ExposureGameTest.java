package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.data.EntityDataRegistry;
import io.github.oqydhygf.pocket.client.screen.CategoryDropdownScreen;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.visualization.ExplosionKind;
import io.github.oqydhygf.pocket.visualization.ExposureSamples;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.StreamSupport;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.LineGizmo;
import net.minecraft.gizmos.PointGizmo;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Real-client exposure parity, packet capture, rendering styles and snapshot lifecycle. */
@SuppressWarnings("UnstableApiUsage")
public final class ExposureGameTest implements FabricClientGameTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, 5.6, 9.5);
    private static final BlockPos COVER = new BlockPos(0, 5, 7);

    @Override
    public void runTest(ClientGameTestContext context) {
        try (var game = createWorld(context)) {
            prepareGround(game);
            game.getServer()
                    .runCommand(
                            "summon minecraft:pig 0.5 5 5.5 {NoAI:1b,NoGravity:1b,Invulnerable:1b}");
            game.getServer()
                    .runCommand(
                            "summon minecraft:pig 12.5 5 5.5 {NoAI:1b,NoGravity:1b,Invulnerable:1b}");
            game.getServer().runCommand("setblock 0 5 7 minecraft:stone_slab[type=bottom]");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client -> {
                        int count = 0;
                        for (var entity : client.level.entitiesForRendering())
                            if (entity instanceof Pig) count++;
                        return count == 2
                                && client.level.getBlockState(COVER).is(Blocks.STONE_SLAB);
                    });
            context.runOnClient(ExposureGameTest::verifyMechanics);
            context.runOnClient(ExposureGameTest::verifyAuditRegressions);
            context.runOnClient(ExposureGameTest::verifySourceExclusion);

            context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
            clickButton(context, "Explosions");
            openExposureSection(context);
            context.takeScreenshot("pocket-exposure-settings");
            context.getInput().resizeWindow(640, 480);
            openExposureSection(context);
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.takeScreenshot("pocket-exposure-settings-compact");
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
            game.getServer().runCommand("tp @a -4 7 1 -40 15");
            game.getConnection().waitForClientboundPackets();
            context.runOnClient(
                    client -> {
                        var settings = PocketClient.settings();
                        settings.explosions.edit("false");
                        settings.explosionExposure.edit("true");
                        settings.exposureTypes.edit("pig");
                        settings.exposurePointSize.edit("4");
                        settings.exposureLabels.edit("true");
                        settings.explosionHold.edit("10");
                        settings.explosionFade.edit("1");
                        if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                    });
            context.waitFor(client -> PocketClient.overlays().exposure().targets().size() == 2);
            game.getConnection().waitForChunksRender();
            context.takeScreenshot("pocket-exposure-points");
            game.getServer()
                    .runOnServer(
                            server ->
                                    server.overworld()
                                            .explode(
                                                    null,
                                                    ORIGIN.x,
                                                    ORIGIN.y,
                                                    ORIGIN.z,
                                                    4,
                                                    Level.ExplosionInteraction.NONE));
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            PocketClient.overlays().activeExplosions().stream()
                                    .anyMatch(
                                            explosion ->
                                                    !PocketClient.overlays()
                                                            .exposure()
                                                            .snapshots(explosion)
                                                            .isEmpty()));
            context.runOnClient(
                    client -> {
                        check(
                                !PocketClient.settings().explosions.get(),
                                "Actual explosion packets must capture exposure with spheres disabled");
                        var explosion = PocketClient.overlays().activeExplosions().getLast();
                        check(
                                explosion.center().distanceTo(ORIGIN) < 1e-6,
                                "Exposure rays must retain the received explosion origin");
                        var samples =
                                PocketClient.overlays()
                                        .exposure()
                                        .snapshots(explosion)
                                        .getFirst()
                                        .samples();
                        check(
                                samples.stream().anyMatch(ExplosionExposure.Sample::exposed)
                                        && samples.stream().anyMatch(sample -> !sample.exposed()),
                                "An actual explosion behind partial cover must retain exposed and blocked samples");
                    });
            context.waitTicks(3);
            context.takeScreenshot("pocket-exposure-rays");
            context.runOnClient(
                    client -> {
                        PocketClient.settings().explosionHold.edit("0");
                        PocketClient.settings().explosionFade.edit("0");
                    });
            context.waitFor(client -> PocketClient.overlays().activeExplosionCount() == 0);
        }
        context.waitFor(client -> client.level == null);
        context.runOnClient(
                client -> {
                    PocketClient.overlays().tick(client);
                    check(
                            PocketClient.overlays().exposure().targets().isEmpty(),
                            "Disconnecting must release sampled entity references");
                });
    }

    private static void verifyMechanics(Minecraft client) {
        PreparedGeometryGameTest.verify();
        var settings =
                new PocketSettings(new ConfigStore(Path.of("unused-exposure.json"), ignored -> {}));
        var overlays =
                new OverlayRenderer(
                        settings,
                        new BlockRangeRegistry(settings),
                        new EntityDataRegistry(settings),
                        ServerData.INACTIVE);
        var exposure = overlays.exposure();
        check(!settings.explosionExposure.get(), "Exposure sampling must default to OFF");
        settings.explosionExposure.edit("true");
        overlays.tick(client);
        check(
                exposure.targets().stream().anyMatch(target -> target.entity() == client.player),
                "The default exposure filter must include players along with other entities");
        settings.exposureEntityLimit.edit("1");
        overlays.tick(client);
        check(
                exposure.targets().size() == 1
                        && exposure.targets().getFirst().entity() == client.player,
                "Exposure entity limits must select nearest to the camera first");
        settings.exposureEntityLimit.edit("32");
        settings.exposureTypes.edit(" minecraft:pig ");
        overlays.tick(client);
        check(
                exposure.targets().size() == 2,
                "The normalized type filter must sample only matching entities");
        var pig = exposure.targets().getFirst().entity();
        settings.exposureRays.edit("false");
        overlays.recordExplosion(packet(ORIGIN, 4));
        check(
                overlays.activeExplosionCount() == 0
                        && !collect(() -> exposure.drawPoints(Vec3.ZERO, 1)).isEmpty(),
                "Point-only mode must render without capturing explosions or requiring spheres");
        settings.exposureRays.edit("true");
        settings.exposurePointSize.edit("5");
        settings.exposurePointColor.edit("#12345680");
        settings.exposureExposedColor.edit("#12AB3480");
        settings.exposureBlockedColor.edit("#AB123480");
        settings.exposureLineThickness.edit("3");
        settings.exposureThroughWalls.edit("false");
        var live = collect(() -> exposure.drawPoints(Vec3.ZERO, 1));
        check(
                live.stream()
                        .allMatch(
                                g ->
                                        g.gizmo() instanceof PointGizmo point
                                                && point.color()
                                                        == settings.exposurePointColor.get()
                                                && point.size() == 5F
                                                && !g.isAlwaysOnTop()),
                "Live points must honor their color, opacity, size and visibility");
        overlays.recordExplosion(packet(ORIGIN, 1));
        check(
                exposure.snapshots(overlays.activeExplosions().getLast()).isEmpty(),
                "Entities outside twice the explosion power must have no exposure rays");
        overlays.recordExplosion(packet(ORIGIN, 4));
        var explosion = overlays.activeExplosions().getLast();
        var snapshots = exposure.snapshots(explosion);
        check(
                snapshots.size() == 1,
                "Only the in-range matching entity should be sampled for the blast");
        var samples = snapshots.getFirst().samples();
        long exposed = samples.stream().filter(ExplosionExposure.Sample::exposed).count();
        float vanilla = ServerExplosion.getSeenPercent(ORIGIN, pig);
        check(
                vanilla > 0 && vanilla < 1 && (float) exposed / samples.size() == vanilla,
                "Partial collision-shape exposure must exactly match vanilla getSeenPercent");
        var rendered = collect(() -> overlays.drawExplosions(Vec3.ZERO, 0));
        check(
                rendered.size() == samples.size() * 2
                        && rendered.stream()
                                .noneMatch(SimpleGizmoCollector.GizmoInstance::isAlwaysOnTop),
                "Each frozen sample needs exactly one point and one ray when spheres are OFF");
        for (int i = 0; i < samples.size(); i++) {
            var ray = (LineGizmo) rendered.get(i * 2).gizmo();
            var point = (PointGizmo) rendered.get(i * 2 + 1).gizmo();
            int color =
                    samples.get(i).exposed()
                            ? settings.exposureExposedColor.get()
                            : settings.exposureBlockedColor.get();
            check(
                    ray.start().equals(ORIGIN)
                            && ray.end().equals(samples.get(i).position())
                            && ray.color() == color
                            && ray.width() == 3F
                            && point.pos().equals(ray.end())
                            && point.color() == color
                            && point.size() == 5F,
                    "Both point and origin-to-sample ray must use the sample's exposed or blocked style");
        }
        var faded = collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 0.5F));
        check(
                faded.stream()
                        .allMatch(
                                g ->
                                        (g.gizmo() instanceof LineGizmo ray
                                                                ? ray.color()
                                                                : ((PointGizmo) g.gizmo()).color())
                                                        >>> 24
                                                == 64),
                "Exposure rays and points must fade their configured alpha together");
        settings.exposureLabels.edit("true");
        settings.exposureLabelColor.edit("#F0E0D080");
        settings.exposureLabelScale.edit("0.4");
        var labelled = collect(() -> overlays.drawExplosions(Vec3.ZERO, 0));
        check(
                labelled.size() == rendered.size() + 1
                        && labelled.getLast().gizmo() instanceof TextGizmo,
                "Enabling labels on an existing snapshot must add one label per ray grid");
        var label = (TextGizmo) labelled.getLast().gizmo();
        var box = pig.getBoundingBox();
        check(
                label.text()
                                .equals(
                                        String.format(
                                                Locale.ROOT,
                                                "Exposed: %d/%d (%.1f%%)",
                                                exposed,
                                                samples.size(),
                                                100.0 * exposed / samples.size()))
                        && label.pos()
                                .equals(
                                        new Vec3(
                                                box.getCenter().x,
                                                box.maxY + 0.25,
                                                box.getCenter().z))
                        && label.style().color() == settings.exposureLabelColor.get()
                        && label.style().scale() == 0.4F
                        && !labelled.getLast().isAlwaysOnTop(),
                "Labels must show the frozen exposed count, total and percentage above the actual hitbox with configured style: "
                        + label);
        var fadedLabel =
                (TextGizmo)
                        collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 0.5F))
                                .getLast()
                                .gizmo();
        check(
                fadedLabel.style().color() >>> 24 == 64,
                "Exposure labels must fade their configured opacity with the rays");
        withTranslations(
                Map.of("Exposed: %s/%s (%s%%)", "Visible %s of %s [%s%%]"),
                () -> {
                    var translated =
                            (TextGizmo)
                                    collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 1))
                                            .getLast()
                                            .gizmo();
                    check(
                            translated.text().startsWith("Visible ")
                                    && translated.text().endsWith("%]"),
                            "Cached exposure labels must respond to runtime language changes");
                });
        check(
                ((TextGizmo)
                                collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 1))
                                        .getLast()
                                        .gizmo())
                        .equals(label),
                "Returning to the original language must restore the label immediately");
        settings.exposurePointSize.edit("6");
        settings.exposureLineThickness.edit("4");
        var restyled = collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 1));
        check(
                ((LineGizmo) restyled.getFirst().gizmo()).width() == 4F
                        && ((PointGizmo) restyled.get(1).gizmo()).size() == 6,
                "Prepared exposure geometry must react immediately to point and line style changes");
        settings.exposurePointSize.edit("5");
        settings.exposureLineThickness.edit("3");
        settings.exposureLabels.edit("false");
        check(
                collect(() -> overlays.drawExplosions(Vec3.ZERO, 0)).size() == rendered.size(),
                "Disabling labels must leave the ray grid unchanged");
        settings.exposureLabels.edit("true");
        settings.exposureRays.edit("false");
        check(
                collect(() -> overlays.drawExplosions(Vec3.ZERO, 0)).isEmpty(),
                "Labels must be hidden whenever rays are disabled, even with a retained snapshot");
        settings.exposureRays.edit("true");
        check(
                collect(() -> exposure.drawExplosion(explosion, new Vec3(100, 0, 0), 1)).isEmpty()
                        && collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 0)).isEmpty(),
                "Labels must not outlive their rays or exceed the exposure display distance");
        settings.exposureThroughWalls.edit("true");
        check(
                collect(() -> exposure.drawExplosion(explosion, Vec3.ZERO, 1)).stream()
                        .allMatch(SimpleGizmoCollector.GizmoInstance::isAlwaysOnTop),
                "Through-wall display must apply to points, rays and labels");
        var typeToggle =
                settings.store.settings().stream()
                        .filter(setting -> setting.key().equals("explosions.types.other"))
                        .findFirst()
                        .orElseThrow();
        int before = overlays.activeExplosionCount();
        typeToggle.edit("false");
        overlays.recordExplosion(packet(ORIGIN, 4));
        check(
                overlays.activeExplosionCount() == before
                        && collect(() -> overlays.drawExplosions(Vec3.ZERO, 0)).isEmpty(),
                "Shared explosion type filters must prevent capture and hide retained exposure rays");
        typeToggle.edit("true");
        var originalState = client.level.getBlockState(COVER);
        var originalPosition = pig.position();
        try {
            for (var block : List.of(Blocks.WATER, Blocks.SHORT_GRASS, Blocks.STONE)) {
                client.level.setBlock(COVER, block.defaultBlockState(), 3);
                overlays.recordExplosion(packet(ORIGIN, 4));
                var current = exposure.snapshots(overlays.activeExplosions().getLast()).getFirst();
                boolean shouldExpose = block != Blocks.STONE;
                check(
                        current.samples().stream()
                                .allMatch(sample -> sample.exposed() == shouldExpose),
                        "Exposure must ignore fluids/non-colliding outlines and respect full collision shapes");
                var currentLabel =
                        (TextGizmo)
                                collect(
                                                () ->
                                                        exposure.drawExplosion(
                                                                overlays.activeExplosions()
                                                                        .getLast(),
                                                                Vec3.ZERO,
                                                                1))
                                        .getLast()
                                        .gizmo();
                check(
                        currentLabel
                                .text()
                                .equals(
                                        String.format(
                                                Locale.ROOT,
                                                "Exposed: %d/%d (%.1f%%)",
                                                shouldExpose ? current.samples().size() : 0,
                                                current.samples().size(),
                                                shouldExpose ? 100.0 : 0.0)),
                        "Fully exposed and fully blocked grids must show 100% and 0% respectively");
            }
            pig.setPos(originalPosition.add(2, 0, 0));
            overlays.tick(client);
            check(
                    exposure.snapshots(explosion).equals(snapshots)
                            && ((TextGizmo)
                                            collect(
                                                            () ->
                                                                    exposure.drawExplosion(
                                                                            explosion, Vec3.ZERO,
                                                                            1))
                                                    .getLast()
                                                    .gizmo())
                                    .equals(label),
                    "Later entity motion or block updates must not change captured samples, label positions or exposure");
        } finally {
            pig.setPos(originalPosition);
            client.level.setBlock(COVER, originalState, 3);
        }
        settings.exposureTypes.edit("item");
        overlays.tick(client);
        check(
                exposure.targets().isEmpty()
                        && collect(() -> overlays.drawExplosions(Vec3.ZERO, 0)).isEmpty(),
                "A changed entity filter must hide live and frozen samples immediately");
        settings.exposureTypes.edit("pig");
        settings.explosionLimit.edit("1");
        overlays.recordExplosion(packet(ORIGIN, 4));
        check(
                overlays.activeExplosionCount() == 1 && exposure.snapshots(explosion).isEmpty(),
                "Evicting a retained explosion must release its exposure snapshot");
        var retained = overlays.activeExplosions().getLast();
        settings.explosions.edit("true");
        settings.explosionExposure.edit("false");
        overlays.tick(client);
        check(
                exposure.targets().isEmpty() && exposure.snapshots(retained).isEmpty(),
                "Disabling exposure must discard snapshots even while sphere records remain");
        settings.explosionExposure.edit("true");
        overlays.tick(client);
        check(
                exposure.snapshots(retained).isEmpty(),
                "Re-enabling must not fabricate exposure for old explosions");
        settings.explosionHold.edit("0");
        settings.explosionFade.edit("0");
        overlays.tick(client);
        check(
                overlays.activeExplosionCount() == 0,
                "Shared hold/fade controls must expire captured explosions");
        settings.exposureDistance.edit("1");
        overlays.tick(client);
        check(exposure.targets().isEmpty(), "Display distance must bound live sampling");
    }

    private static void verifyAuditRegressions(Minecraft client) {
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-exposure-audit.json"), ignored -> {}));
        var overlays =
                new OverlayRenderer(
                        settings,
                        new BlockRangeRegistry(settings),
                        new EntityDataRegistry(settings),
                        ServerData.INACTIVE);
        var exposure = overlays.exposure();
        settings.explosionExposure.edit("true");
        settings.exposureTypes.edit("pig");
        settings.explosionHold.edit("60");
        settings.exposureEntityLimit.edit("1");
        overlays.tick(client);
        var near = exposure.targets().getFirst().entity();
        var far =
                StreamSupport.stream(client.level.entitiesForRendering().spliterator(), false)
                        .filter(entity -> entity instanceof Pig && entity != near)
                        .findFirst()
                        .orElseThrow();
        overlays.recordExplosion(packet(far.position().add(0, 1, 0), 1));
        check(
                exposure.snapshots(overlays.activeExplosions().getLast()).size() == 1,
                "Out-of-blast camera-near entities must not consume the blast target limit");

        var position = near.position();
        double oldX = near.xo, oldY = near.yo, oldZ = near.zo;
        try {
            near.xo = position.x - 2;
            near.yo = position.y;
            near.zo = position.z;
            overlays.tick(client);
            var target = exposure.targets().getFirst();
            var point =
                    (PointGizmo)
                            collect(() -> exposure.drawPoints(Vec3.ZERO, 1)).getFirst().gizmo();
            check(
                    point.pos().equals(target.points().getFirst()),
                    "The current-tick live grid must remain exact at partial tick one");
            overlays.recordExplosion(packet(position.add(0, 1, 0), 1));
            var frozen = overlays.activeExplosions().getLast();
            var snapshot = exposure.snapshots(frozen).getFirst();
            var halfway =
                    (PointGizmo)
                            collect(() -> exposure.drawPoints(Vec3.ZERO, 0.5F)).getFirst().gizmo();
            check(
                    halfway.pos().distanceTo(target.points().getFirst().add(-1, 0, 0)) < 1e-10,
                    "Live points must follow the entity's interpolated render position");
            check(
                    exposure.snapshots(frozen).getFirst().equals(snapshot)
                            && snapshot.samples()
                                    .getFirst()
                                    .position()
                                    .equals(target.points().getFirst()),
                    "Live interpolation must not translate frozen explosion samples");
        } finally {
            near.xo = oldX;
            near.yo = oldY;
            near.zo = oldZ;
        }

        var nearBox = near.getBoundingBox();
        var farBox = far.getBoundingBox();
        try {
            settings.exposureEntityLimit.edit("128");
            near.setBoundingBox(new AABB(-6.5, 0, -6.5, 6.5, 2, 6.5).move(near.position()));
            far.setBoundingBox(new AABB(-6.5, 0, -6.5, 6.5, 2, 6.5).move(far.position()));
            overlays.tick(client);
            int gridSize =
                    ExposureSamples.points(near.getBoundingBox(), ExposureSamples.MAX_POINTS)
                            .size();
            check(
                    gridSize * 2 > ExplosionExposure.MAX_LIVE_POINTS
                            && gridSize <= ExplosionExposure.MAX_LIVE_POINTS,
                    "Workload fixture must fit one grid but exceed the aggregate limit with two");
            check(
                    exposure.targets().size() == 1
                            && exposure.targets().getFirst().points().size() == gridSize
                            && collect(() -> exposure.drawPoints(Vec3.ZERO, 1)).size() == gridSize,
                    "Live workload limiting must keep whole grids instead of partial sampling");

            var blast = packet(position.add(0, 1, 0), 8);
            int start = overlays.activeExplosionCount();
            for (int i = 0; i < 3; i++) overlays.recordExplosion(blast);
            var burst = overlays.activeExplosions().subList(start, overlays.activeExplosionCount());
            int burstPoints =
                    burst.stream()
                            .flatMap(explosion -> exposure.snapshots(explosion).stream())
                            .mapToInt(snapshot -> snapshot.samples().size())
                            .sum();
            check(
                    burstPoints == gridSize
                            && burstPoints <= ExplosionExposure.MAX_CAPTURE_POINTS_PER_TICK,
                    "Packets arriving in one tick must share a collision sample budget");
            var oldest = burst.getFirst();
            settings.explosions.edit("true");
            for (int i = 0; i < 12; i++) {
                overlays.tick(client);
                overlays.recordExplosion(blast);
                var newest = overlays.activeExplosions().getLast();
                check(
                        exposure.snapshots(newest).getFirst().samples().size() == gridSize,
                        "A new tick must replenish capture capacity and preserve the whole grid");
                int retained =
                        overlays.activeExplosions().stream()
                                .flatMap(explosion -> exposure.snapshots(explosion).stream())
                                .mapToInt(snapshot -> snapshot.samples().size())
                                .sum();
                check(
                        retained <= ExplosionExposure.MAX_RETAINED_POINTS,
                        "Frozen samples must remain within the aggregate retention ceiling");
            }
            check(
                    exposure.snapshots(oldest).isEmpty()
                            && overlays.activeExplosions().stream().anyMatch(e -> e == oldest),
                    "Sample-budget eviction must remove old observations while preserving sphere records");
            settings.exposureRays.edit("false");
            overlays.tick(client);
            check(
                    overlays.activeExplosions().stream()
                            .allMatch(explosion -> exposure.snapshots(explosion).isEmpty()),
                    "Disabling rays must release all retained samples and retention accounting");
            settings.exposureRays.edit("true");
            overlays.tick(client);
            overlays.recordExplosion(blast);
            check(
                    exposure.snapshots(overlays.activeExplosions().getLast())
                                    .getFirst()
                                    .samples()
                                    .size()
                            == gridSize,
                    "Capture must recover after clearing the retained sample budget");
        } finally {
            near.setBoundingBox(nearBox);
            far.setBoundingBox(farBox);
        }

        exposure.reset();
        overlays.tick(client);
        var identicalBlast = packet(position.add(0, 1, 0), 1);
        overlays.recordExplosion(identicalBlast);
        var first = overlays.activeExplosions().getLast();
        overlays.recordExplosion(identicalBlast);
        var second = overlays.activeExplosions().getLast();
        check(
                first != second
                        && first.equals(second)
                        && !exposure.snapshots(first).isEmpty()
                        && !exposure.snapshots(second).isEmpty(),
                "Identical packets in the same tick must retain distinct exposure observations");
        exposure.forget(first);
        check(
                exposure.snapshots(first).isEmpty() && !exposure.snapshots(second).isEmpty(),
                "Forgetting an observation must use identity, preserving an identical later blast");
        exposure.reset();
        check(
                exposure.targets().isEmpty() && exposure.snapshots(second).isEmpty(),
                "Reset must release live references and all retained observations");
    }

    /** Vanilla never damages or pushes an explosion's own source, so estimates leave it out. */
    private static void verifySourceExclusion(Minecraft client) {
        var settings =
                new PocketSettings(
                        new ConfigStore(Path.of("unused-exposure-source.json"), ignored -> {}));
        var overlays =
                new OverlayRenderer(
                        settings,
                        new BlockRangeRegistry(settings),
                        new EntityDataRegistry(settings),
                        ServerData.INACTIVE);
        var exposure = overlays.exposure();
        settings.explosionExposure.edit("true");
        settings.exposureTypes.edit("creeper");
        var exploding = EntityTypes.CREEPER.create(client.level, EntitySpawnReason.COMMAND);
        var bystander = EntityTypes.CREEPER.create(client.level, EntitySpawnReason.COMMAND);
        exploding.setId(200_000);
        bystander.setId(200_001);
        exploding.setPos(8.5, 5, -2.5);
        bystander.setPos(11.5, 5, -2.5);
        client.level.addEntity(exploding);
        client.level.addEntity(bystander);
        try {
            overlays.tick(client);
            check(
                    exposure.targets().size() == 2,
                    "Both creepers must be sampled before either explodes");
            // Vanilla sends the creeper's burst before removing it, so it is still loaded here.
            overlays.recordExplosion(packet(exploding.position(), 3));
            var explosion = overlays.activeExplosions().getLast();
            var snapshots = exposure.snapshots(explosion);
            check(
                    explosion.kind() == ExplosionKind.CREEPER
                            && snapshots.size() == 1
                            && snapshots.getFirst().entityPosition().equals(bystander.position()),
                    "Estimated exposure must leave out the exploding creeper but keep its neighbor");
        } finally {
            for (Entity entity : List.of(exploding, bystander))
                new ClientboundRemoveEntitiesPacket(entity.getId())
                        .handle(client.player.connection);
        }
    }

    private static ClientboundExplodePacket packet(Vec3 origin, float power) {
        return new ClientboundExplodePacket(
                origin,
                power,
                0,
                Optional.empty(),
                ParticleTypes.EXPLOSION_EMITTER,
                SoundEvents.GENERIC_EXPLODE,
                WeightedList.of());
    }

    private static void openExposureSection(ClientGameTestContext context) {
        context.clickScreenButton("Sections");
        context.waitForScreen(CategoryDropdownScreen.class);
        clickButton(context, "Exposure sampling");
        context.waitForScreen(PocketSettingsScreen.class);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
    }

    private static List<SimpleGizmoCollector.GizmoInstance> collect(Runnable draw) {
        var collector = new SimpleGizmoCollector();
        try (var ignored = Gizmos.withCollector(collector)) {
            draw.run();
        }
        return RenderTestSupport.logical(collector.drainGizmos());
    }
}
