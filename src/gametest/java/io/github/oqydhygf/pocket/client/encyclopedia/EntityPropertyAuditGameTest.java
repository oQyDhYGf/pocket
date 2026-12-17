package io.github.oqydhygf.pocket.client.encyclopedia;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.EntityEncyclopediaScreen;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.flag.FeatureFlags;

/** Entity facts checked against what the game does with each type, before and in a world. */
@SuppressWarnings("UnstableApiUsage")
public final class EntityPropertyAuditGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        io.github.oqydhygf.pocket.client.screen.EncyclopediaUiGameTest.entities(context);
        context.runOnClient(
                client -> {
                    var entries =
                            EntityEncyclopedia.entries(FeatureFlags.DEFAULT_FLAGS, type -> null);
                    typeFacts(entries);
                    // Without a world, the bosses and stationary monsters still never despawn.
                    for (String id : List.of("ender_dragon", "wither", "warden", "elder_guardian"))
                        number(entries, id, EntityMetric.DESPAWN_DISTANCE, Double.NaN);
                });
        try (TestSingleplayerContext game = GameTestSupport.createWorld(context)) {
            context.runOnClient(
                    client ->
                            client.gui.setScreen(
                                    new EntityEncyclopediaScreen(PocketClient.settingsHub())));
            context.waitTick();
            context.runOnClient(
                    client -> {
                        var screen = (EntityEncyclopediaScreen) client.gui.screen();
                        // Each sample mob decides for itself in a world.
                        despawn(screen, "Ender Dragon", Double.NaN);
                        despawn(screen, "Wither", Double.NaN);
                        despawn(screen, "Warden", Double.NaN);
                        despawn(screen, "Zombie", 128);
                        despawn(screen, "Cod", 64);
                        despawn(screen, "Cat", 128);
                        despawn(screen, "Chicken", Double.NaN);
                        client.gui.setScreen(null);
                    });
        }
    }

    private static void typeFacts(List<EntityEncyclopedia.Entry> entries) {
        flag(entries, "piglin", EntityMetric.FRIENDLY, true);
        flag(entries, "zombie_horse", EntityMetric.FRIENDLY, true);
        flag(entries, "zombie", EntityMetric.FRIENDLY, false);
        flag(entries, "cow", EntityMetric.FRIENDLY, true);
        number(entries, "villager", EntityMetric.FRIENDLY, Double.NaN);
        flag(entries, "piglin", EntityMetric.PEACEFUL, true);
        flag(entries, "zombie", EntityMetric.PEACEFUL, false);
        flag(entries, "shulker_bullet", EntityMetric.PEACEFUL, false);
        flag(entries, "cow", EntityMetric.SPAWNS_FAR, true);
        flag(entries, "cod", EntityMetric.SPAWNS_FAR, false);
        number(entries, "arrow", EntityMetric.SPAWNS_FAR, Double.NaN);
        flag(entries, "zombie", EntityMetric.SCALABLE, true);
        flag(entries, "oak_boat", EntityMetric.SCALABLE, false);
        number(entries, "oak_boat", EntityMetric.RIDER_HEIGHT, 0.1875);
        number(entries, "oak_chest_boat", EntityMetric.RIDER_HEIGHT, 0.1875);
        number(entries, "bamboo_raft", EntityMetric.RIDER_HEIGHT, 0.5);
        number(entries, "camel", EntityMetric.RIDER_HEIGHT, 2);
        number(entries, "zombie", EntityMetric.NAME_TAG_HEIGHT, 2.45);
        number(entries, "zombie", EntityMetric.WIDTH, 0.6);
        number(entries, "zombie", EntityMetric.MAX_HEALTH, 20);
        number(entries, "marker", EntityMetric.TRACKING_RANGE, Double.NaN);
        number(entries, "item_frame", EntityMetric.UPDATE_INTERVAL, Double.NaN);
        number(entries, "magma_cube", EntityMetric.SPAWN_WIDTH, 2.08);
        number(entries, "player", EntityMetric.RIDING_OFFSET, -0.6);
        number(entries, "item", EntityMetric.MOB_CAP, Double.NaN);
        check(
                !EntityMetric.WIDTH.note(entry(entries, "slime")).isEmpty()
                        && !EntityMetric.MAX_HEALTH.note(entry(entries, "horse")).isEmpty()
                        && EntityMetric.WIDTH.note(entry(entries, "zombie")).isEmpty(),
                "Types that change at spawn must say so, and only those");
    }

    private static void despawn(EntityEncyclopediaScreen screen, String name, double expected) {
        GameTestSupport.search(screen).setValue(name);
        var entry = screen.shownRows().isEmpty() ? null : screen.shownRows().getFirst();
        check(entry != null && entry.name().equals(name), "Could not select " + name);
        check(
                same(entry.value(EntityMetric.DESPAWN_DISTANCE), expected),
                name
                        + " despawn distance should be "
                        + expected
                        + ", got "
                        + entry.value(EntityMetric.DESPAWN_DISTANCE).display());
    }

    private static EntityEncyclopedia.Entry entry(
            List<EntityEncyclopedia.Entry> entries, String id) {
        return entries.stream()
                .filter(entry -> entry.id().equals("minecraft:" + id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No entity type " + id));
    }

    private static void flag(
            List<EntityEncyclopedia.Entry> entries,
            String id,
            EntityMetric metric,
            boolean expected) {
        var value = entry(entries, id).value(metric);
        check(
                value.available() && value.yes() == expected,
                id + " " + metric + " should be " + expected + ", got " + value.display());
    }

    private static void number(
            List<EntityEncyclopedia.Entry> entries,
            String id,
            EntityMetric metric,
            double expected) {
        var value = entry(entries, id).value(metric);
        check(
                same(value, expected),
                id + " " + metric + " should be " + expected + ", got " + value.display());
    }

    /** NaN expects no value. */
    private static boolean same(MetricValue value, double expected) {
        if (Double.isNaN(expected)) return !value.available();
        return value.available() && Math.abs(value.min() - expected) < 1e-4;
    }
}
