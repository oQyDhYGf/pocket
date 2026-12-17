package io.github.oqydhygf.pocket.client.render;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.EntityMetric;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.BlockEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.EntityEncyclopediaScreen;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

/** Entity encyclopedia, scaled chunk borders, and portal linking through a real portal trip. */
@SuppressWarnings("UnstableApiUsage")
public final class NetherGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        entityEncyclopedia(context);
        try (TestSingleplayerContext game = GameTestSupport.createWorld(context)) {
            // In a world the preview shows the real entity.
            context.runOnClient(
                    client -> {
                        client.gui.setScreen(
                                new EntityEncyclopediaScreen(PocketClient.settingsHub()));
                    });
            context.waitTick();
            context.runOnClient(
                    client -> GameTestSupport.search(client.gui.screen()).setValue("zombie"));
            context.getInput().setCursorPos(0, 0);
            context.waitTicks(2);
            context.takeScreenshot("entity-encyclopedia-model");
            context.runOnClient(client -> client.gui.setScreen(null));
            blockPreviews(context);
            portalTrip(context, game);
        }
        // The disconnect hook runs on the client thread once the connection has closed.
        context.waitFor(client -> PocketClient.overlays().nether().selected() == null, 200);
    }

    private static void entityEncyclopedia(ClientGameTestContext context) {
        context.runOnClient(
                client ->
                        client.gui.setScreen(
                                new EntityEncyclopediaScreen(PocketClient.settingsHub())));
        context.waitTick();
        context.runOnClient(
                client -> {
                    var screen = (EntityEncyclopediaScreen) client.gui.screen();
                    check(screen.matchingCount() > 100, "Every entity type must be listed");
                    GameTestSupport.search(screen).setValue("zombie");
                    var zombie = screen.shownRows().getFirst();
                    check(
                            zombie != null && zombie.id().equals("minecraft:zombie"),
                            "An exact name match must come first: " + zombie);
                    check(
                            zombie.value(EntityMetric.WIDTH).display().equals("0.6")
                                    && zombie.value(EntityMetric.LENGTH).display().equals("0.6")
                                    && zombie.value(EntityMetric.HEIGHT).display().equals("1.95")
                                    && zombie.value(EntityMetric.MAX_HEALTH).display().equals("20"),
                            "Zombie size and health must come from the game");
                    GameTestSupport.search(screen).setValue("arrow");
                    var arrow = screen.shownRows().getFirst();
                    check(
                            arrow != null
                                    && !arrow.living()
                                    && !arrow.value(EntityMetric.MAX_HEALTH).available(),
                            "Projectiles have no attributes");
                    GameTestSupport.search(screen).setValue("zombie");
                });
        fullscreenShots(context, "entity-encyclopedia");
        // The narrowest GUI Minecraft allows (320 wide) switches between list and details.
        context.getInput().resizeWindow(640, 480);
        context.waitTick();
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("entity-encyclopedia-compact-list");
        context.runOnClient(
                client -> {
                    var screen = (EntityEncyclopediaScreen) client.gui.screen();
                    check(screen.width <= 330, "The compact check needs a narrow GUI");
                    // Choosing an entity opens its details in place of the list.
                    GameTestSupport.search(screen).setValue("ender dragon");
                });
        GameTestSupport.clickButton(context, "Ender Dragon");
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("entity-encyclopedia-compact-details");
        context.runOnClient(
                client -> {
                    client.options.guiScale().set(0);
                    client.resizeGui();
                    client.gui.setScreen(null);
                });
        context.getInput().resizeWindow(1280, 720);
    }

    /** Asymmetric blocks show whether the model and its outlines share one orientation. */
    private static void blockPreviews(ClientGameTestContext context) {
        context.runOnClient(client -> client.gui.setScreen(new BlockEncyclopediaScreen(null)));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete(), 1200);
        context.getInput().setCursorPos(0, 0);
        for (String block : new String[] {"oak_stairs", "stone_button", "composter"}) {
            context.runOnClient(
                    client -> GameTestSupport.search(client.gui.screen()).setValue(block));
            context.waitFor(
                    client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete(),
                    1200);
            context.runOnClient(
                    client -> {
                        var screen = (BlockEncyclopediaScreen) client.gui.screen();
                        screen.openRow(screen.shownRows().getFirst());
                    });
            context.waitTicks(2);
            context.takeScreenshot("preview-" + block);
        }
        context.runOnClient(client -> client.gui.setScreen(null));
    }

    private static void portalTrip(ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        GameTestSupport.prepareGround(game);
        // An Overworld portal at x 0..1, z 10, and two Nether portals: one 5 blocks from its
        // scaled position, one 11 blocks away on the other side.
        server.runCommand("fill -1 4 10 2 8 10 minecraft:obsidian");
        server.runCommand("fill 0 5 10 1 7 10 minecraft:nether_portal[axis=x]");
        server.runCommand("execute in minecraft:the_nether run forceload add -48 -48 48 48");
        server.runCommand(
                "execute in minecraft:the_nether run fill -24 64 -12 24 80 12 minecraft:air");
        server.runCommand(
                "execute in minecraft:the_nether run fill -24 63 -12 24 63 12 minecraft:netherrack");
        server.runCommand(
                "execute in minecraft:the_nether run fill 4 64 3 7 68 3 minecraft:obsidian");
        server.runCommand(
                "execute in minecraft:the_nether run fill 5 65 3 6 67 3 minecraft:nether_portal[axis=x]");
        server.runCommand(
                "execute in minecraft:the_nether run fill -13 64 1 -10 68 1 minecraft:obsidian");
        server.runCommand(
                "execute in minecraft:the_nether run fill -12 65 1 -11 67 1 minecraft:nether_portal[axis=x]");
        GameTestSupport.setToggle(context, "portals.enabled", true);
        GameTestSupport.setToggle(context, "portals.chunks.enabled", true);
        server.runCommand("tp @a 8 5 6 127 -25");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(5);
        context.takeScreenshot("nether-chunk-grid-overworld");

        server.runCommand("tp @a 0.5 5 10.5 0 0");
        context.waitFor(
                client -> client.level != null && client.level.dimension() == Level.NETHER, 600);
        context.waitFor(
                client -> {
                    var nether = PocketClient.overlays().nether();
                    return nether.analysis() != null && !nether.analysis().linked().isEmpty();
                },
                200);
        context.runOnClient(
                client -> {
                    var nether = PocketClient.overlays().nether();
                    var selected = nether.selected();
                    check(
                            selected != null
                                    && selected.dimension() == Level.OVERWORLD
                                    && selected.min().equals(new BlockPos(0, 5, 10))
                                    && selected.max().equals(new BlockPos(1, 7, 10)),
                            "Travelling through a portal must select it: " + selected);
                    var analysis = nether.analysis();
                    AABB near = new AABB(5, 65, 3, 7, 68, 4);
                    check(
                            analysis.linked().equals(List.of(near)),
                            "The nearer portal is the link: " + analysis.linked());
                    check(
                            analysis.others().equals(List.of(new AABB(-12, 65, 1, -10, 68, 2))),
                            "The farther portal is in range but not linked: " + analysis.others());
                    check(!analysis.buildsNew(), "Every entry position finds a portal");
                    // The game itself must agree: we arrived in the linked portal.
                    var player = client.player.position();
                    check(
                            near.inflate(1).contains(player),
                            "The player must arrive at the linked portal, not " + player);
                });
        server.runCommand("execute in minecraft:the_nether run tp @a 0.5 64 -9 -20 15");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(5);
        context.takeScreenshot("portal-linking-nether");

        GameTestSupport.setToggle(context, "portals.enabled", false);
        GameTestSupport.setToggle(context, "portals.chunks.enabled", false);
        server.runCommand("execute in minecraft:the_nether run forceload remove all");
    }
}
