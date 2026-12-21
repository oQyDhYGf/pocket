package io.github.oqydhygf.pocket.client.gametest;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.screen.BlockEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.EntityEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.MapScreen;
import io.github.oqydhygf.pocket.client.screen.MapScreenAccess;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.client.screen.SavedScansScreen;
import io.github.oqydhygf.pocket.client.screen.WaypointsScreen;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.config.PocketSettings;
import java.util.Random;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.phys.HitResult;

/** Opt-in singleplayer photo world for the guide. Run with -PgameTests=site. */
@SuppressWarnings("UnstableApiUsage")
public final class SiteScenes implements FabricClientGameTest {
    private ServerLevel level;

    private void put(int x, int y, int z, Block block) {
        var state = block.defaultBlockState();
        if (block instanceof LeavesBlock) state = state.setValue(LeavesBlock.PERSISTENT, true);
        level.setBlock(new BlockPos(x, y, z), state, 2);
    }

    private void box(int a, int b, int c, int d, int e, int f, Block block) {
        for (int x = a; x <= d; x++)
            for (int z = c; z <= f; z++) for (int y = b; y <= e; y++) put(x, y, z, block);
    }

    private int height(int x, int z) {
        double shore = Math.hypot(x * 0.82, z + 6) + 2 * Math.sin(x * .31) + 2 * Math.cos(z * .39);
        double hills = Math.max(0, Math.abs(x) - 17) * .39 + Math.max(0, z - 23) * .54;
        return shore < 16
                ? 7
                : 10 + (int) (hills * (1 + .35 * Math.cos(x * .26) + .25 * Math.sin(z * .26)));
    }

    private void tree(int x, int z, int h) {
        int y = height(x, z);
        for (int k = 2; k <= h; k++) {
            int r = k == h ? 0 : k >= h - 2 ? 1 : k % 2 == 0 ? 2 : 1;
            for (int i = -r; i <= r; i++)
                for (int j = -r; j <= r; j++)
                    if (Math.abs(i) + Math.abs(j) <= r + 1)
                        put(x + i, y + k, z + j, Blocks.SPRUCE_LEAVES);
        }
        box(x, y + 1, z, x, y + h - 1, z, Blocks.SPRUCE_LOG);
    }

    private void build(ServerLevel world) {
        level = world;
        var random = new Random(30);
        for (int x = -46; x <= 46; x++)
            for (int z = -37; z <= 54; z++) {
                int y = height(x, z);
                box(x, Math.min(7, y - 4), z, x, y - 1, z, Blocks.STONE);
                put(
                        x,
                        y,
                        z,
                        y < 10 ? Blocks.SAND : y > 27 ? Blocks.SNOW_BLOCK : Blocks.GRASS_BLOCK);
                if (y < 10) box(x, y + 1, z, x, 9, z, Blocks.WATER);
                else if (y < 25 && random.nextInt(7) == 0)
                    put(
                            x,
                            y + 1,
                            z,
                            switch (random.nextInt(4)) {
                                case 0 -> Blocks.POPPY;
                                case 1 -> Blocks.OXEYE_DAISY;
                                default -> Blocks.SHORT_GRASS;
                            });
            }
        for (int i = 0; i < 330; i++) {
            int x = random.nextInt(84) - 42, z = random.nextInt(84) - 34;
            if (height(x, z) >= 10 && (Math.abs(x) > 14 || z > 24 || z < -26))
                tree(x, z, 6 + random.nextInt(7));
        }
        for (int x : new int[] {-12, -9, 10, 13}) tree(x, 17, 9 + random.nextInt(5));
        box(-6, 10, 10, 6, 10, 21, Blocks.COBBLESTONE);
        box(-5, 11, 12, 5, 15, 20, Blocks.OAK_PLANKS);
        for (int x : new int[] {-5, -1, 1, 5}) box(x, 11, 12, x, 15, 12, Blocks.SPRUCE_LOG);
        for (int x : new int[] {-4, 2}) {
            box(x, 12, 12, x + 2, 13, 12, Blocks.SEA_LANTERN);
            box(
                    x,
                    12,
                    11,
                    x + 2,
                    13,
                    11,
                    Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.ORANGE));
        }
        for (int i = 0; i <= 6; i++) {
            int w = 6 - i;
            box(-w, 15 + i, 12, w, 15 + i, 20, Blocks.OAK_PLANKS);
            for (int x : new int[] {-w, w}) {
                box(x, 15 + i, 10, x, 15 + i, 22, Blocks.RED_SANDSTONE);
                put(x, 15 + i, 10, Blocks.DARK_OAK_PLANKS);
            }
        }
        box(-1, 17, 12, 1, 18, 12, Blocks.SHROOMLIGHT);
        box(-4, 17, 17, -3, 22, 18, Blocks.BRICKS);
        box(0, 11, 12, 0, 13, 12, Blocks.DARK_OAK_PLANKS);
        box(-1, 10, -4, 1, 10, 11, Blocks.SPRUCE_PLANKS);
        for (int x : new int[] {-2, 2})
            for (int z : new int[] {-4, 2, 8}) {
                box(x, 7, z, x, 11, z, Blocks.OAK_LOG);
                put(x, 12, z, Blocks.LANTERN);
            }
        for (int x : new int[] {-10, 11}) {
            int z = x < 0 ? 10 : 9;
            box(x - 3, 15, z - 2, x + 3, 16, z + 2, Blocks.CHERRY_LEAVES);
            box(x - 2, 17, z - 1, x + 2, 17, z + 1, Blocks.CHERRY_LEAVES);
            box(x, 9, z, x, 15, z, Blocks.CHERRY_LOG);
            for (int i = -3; i <= 3; i++)
                for (int j = -2; j <= 2; j++) {
                    if (Math.abs(i) + Math.abs(j) >= 5)
                        box(x + i, 15, z + j, x + i, 16, z + j, Blocks.AIR);
                    else if (random.nextBoolean()) put(x + i, 14, z + j, Blocks.CHERRY_LEAVES);
                    if (i * i + j * j <= 6) put(x + i, 10, z + j, Blocks.GRASS_BLOCK);
                }
            box(x, 10, z, x, 15, z, Blocks.CHERRY_LOG);
            box(x - 1, 18, z - 1, x + 1, 18, z + 1, Blocks.CHERRY_LEAVES);
        }
        box(-6, 11, 10, 6, 11, 10, Blocks.SPRUCE_SLAB);
        box(-1, 11, 10, 1, 11, 10, Blocks.AIR);
        for (int x : new int[] {-5, 5}) {
            box(x, 11, 10, x, 15, 10, Blocks.SPRUCE_LOG);
            put(x, 14, 9, Blocks.LANTERN);
        }
        box(-1, 17, 11, 1, 18, 11, Blocks.GLASS_PANE);
        for (int x : new int[] {-1, 1}) box(x, 11, 11, x, 14, 11, Blocks.DARK_OAK_LOG);
        box(0, 11, 12, 0, 12, 12, Blocks.SPRUCE_PLANKS);
        for (int x : new int[] {-3, 3}) box(x, 11, 11, x, 11, 11, Blocks.FLOWER_POT);
        for (int x : new int[] {-1, 1}) box(x, 16, 11, x, 16, 11, Blocks.DARK_OAK_PLANKS);
        box(-2, 16, 11, 2, 16, 11, Blocks.SPRUCE_SLAB);
        box(0, 14, 10, 0, 14, 12, Blocks.SPRUCE_LOG);
        level = null;
    }

    @Override
    public void runTest(ClientGameTestContext c) {
        c.getInput().resizeWindow(1920, 1080);
        try (var game = GameTestSupport.createWorld(c)) {
            var server = game.getServer();
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("time set 3000");
            server.runCommand("tp @a 0.5 11 -3 0 -7");
            server.runOnServer(s -> build(s.overworld()));
            game.getConnection().waitForClientboundPackets();
            game.getConnection().waitForChunksRender();
            c.setScreen(() -> null);
            c.runOnClient(
                    mc -> {
                        if (!mc.gui.hud.isHidden()) mc.gui.hud.toggle();
                    });
            c.waitTicks(45);
            c.takeScreenshot("lake");
            mapTour(c, game);
            dock(c, game);
            scan(c, game);
            menus(c);
            GameTestSupport.deleteScans(c);
            ranges(c, game);
            tracking(c, game);
            explosions(c, game);
            portals(c, game);
        }
    }

    private static void mapTour(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        c.runOnClient(
                mc ->
                        PocketClient.waypoints()
                                .add(
                                        Waypoint.create(
                                                "Cabin",
                                                "minecraft:overworld",
                                                0,
                                                13,
                                                11,
                                                0xFFFFB74D)));
        c.runOnClient(
                mc -> {
                    mc.gui.hud.toggle();
                    PocketClient.settings().waypointBeams.edit("true");
                });
        server.runCommand("tp @a 0.5 11 -3 0 -6");
        c.waitTicks(220);
        c.takeScreenshot("lake-pin");
        c.runOnClient(
                mc -> {
                    var chat = mc.gui.hud.getChat();
                    chat.clearMessages(false);
                    chat.addClientSystemMessage(
                            Component.literal("<Alex> Meet at [name:\"Cabin\", x:0, y:13, z:11]"));
                });
        c.setScreen(() -> new ChatScreen("", false));
        shot(c, "chat");
        c.setScreen(() -> null);
        c.runOnClient(mc -> MapScreen.open(mc, null));
        c.waitTicks(15);
        c.runOnClient(mc -> ((MapScreen) mc.gui.screen()).setViewImmediate(0, 6, 2.52));
        c.waitTicks(40);
        c.getInput().setCursorPos(0, 0);
        c.waitTicks(4);
        c.takeScreenshot("lake-flat");
        mapStyles(c);
        c.runOnClient(
                mc ->
                        PocketClient.map()
                                .selection()
                                .selectArea("minecraft:overworld", -1, 0, 1, 0));
        c.getInput().setCursorPos(820, 315);
        c.waitTicks(6);
        c.takeScreenshot("lake-selection");
        c.getInput().setCursorPos(0, 0);
        c.runOnClient(mc -> PocketClient.map().selection().clearAll());
        c.runOnClient(
                mc ->
                        MapScreenAccess.openContextMenu(
                                (MapScreen) mc.gui.screen(),
                                mc.gui.screen().width * .45,
                                mc.gui.screen().height * .45));
        c.waitTicks(3);
        c.takeScreenshot("lake-menu");
        c.getInput().pressKey(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE);
        c.waitTicks(4);
        c.runOnClient(mc -> ((MapScreen) mc.gui.screen()).setViewImmediate(0, 10, 2.7));
        c.waitTicks(5);
        c.runOnClient(mc -> MapScreenAccess.setMode3D((MapScreen) mc.gui.screen(), true));
        c.waitTicks(50);
        c.runOnClient(mc -> MapScreenAccess.orbit((MapScreen) mc.gui.screen(), 2.45F, -.15F));
        for (int i = 0; i < 4; i++) {
            for (boolean textured : new boolean[] {true, false}) {
                c.runOnClient(
                        mc -> PocketClient.settings().map3dTextures.edit(String.valueOf(textured)));
                c.waitTicks(3);
                c.waitFor(mc -> PocketClient.map().voxelStream().isSettled(), 600);
                shot(c, (textured ? "orbit-" : "flat-orbit-") + i);
            }
            c.runOnClient(mc -> MapScreenAccess.orbit((MapScreen) mc.gui.screen(), .45F, -.05F));
        }
        c.setScreen(() -> null);
        c.runOnClient(mc -> PocketClient.settings().map3dTextures.reset());
        minimapTour(c, game);
        c.runOnClient(mc -> PocketClient.settings().waypointsInGame.edit("false"));
    }

    private static void minimapTour(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("tp @a 0.5 11 -3 0 -6");
        c.runOnClient(
                mc -> {
                    var settings = PocketClient.settings();
                    if (mc.gui.hud.isHidden()) mc.gui.hud.toggle();
                    settings.minimap.edit("true");
                    settings.minimapSize.edit("112");
                    settings.minimapZoom.edit("1");
                    settings.minimapCorner.edit(PocketSettings.MINIMAP_TOP_LEFT);
                    settings.minimapRotation.edit(PocketSettings.MINIMAP_NORTH_UP);
                    settings.minimapShape.edit(PocketSettings.MINIMAP_SQUARE);
                    settings.minimapWaypoints.edit("true");
                });
        c.waitTicks(20);
        shot(c, "minimap-square");
        server.runCommand("tp @a 0.5 11 -3 32 -6");
        c.runOnClient(
                mc -> {
                    var settings = PocketClient.settings();
                    settings.minimapRotation.edit(PocketSettings.MINIMAP_PLAYER_UP);
                    settings.minimapShape.edit(PocketSettings.MINIMAP_CIRCLE);
                });
        c.waitTicks(20);
        shot(c, "minimap-circle");
        c.runOnClient(
                mc -> {
                    var settings = PocketClient.settings();
                    settings.minimap.reset();
                    settings.minimapSize.reset();
                    settings.minimapZoom.reset();
                    settings.minimapCorner.reset();
                    settings.minimapRotation.reset();
                    settings.minimapShape.reset();
                    settings.minimapWaypoints.reset();
                    if (!mc.gui.hud.isHidden()) mc.gui.hud.toggle();
                });
        server.runCommand("tp @a 0.5 11 -3 0 -6");
    }

    private static void dock(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("tp @a 0.5 11 0.5 -44 21");
        c.runOnClient(
                mc -> {
                    if (!mc.gui.hud.isHidden()) mc.gui.hud.toggle();
                    var settings = PocketClient.settings();
                    settings.blockHitboxes.edit("true");
                    settings.blockHitboxMode.edit("Targeted block");
                    settings.blockHitboxColor.edit("#55FFFFFE");
                    settings.blockHitboxLineThickness.edit("4");
                });
        c.waitTicks(12);
        c.takeScreenshot("lake-box");
        server.runCommand("tp @a 1.45 11 1.2 -39 7");
        c.waitTicks(10);
        c.takeScreenshot("lake-lantern");
        targeting(c, game);
        server.runCommand(
                "summon piglin 0.5 11 4.5 {NoAI:1b,IsImmuneToZombification:1b,Rotation:[180f,0f]}");
        server.runCommand("tp @a 0.5 11 0.5 0 12");
        c.runOnClient(
                mc -> {
                    PocketClient.settings().blockHitboxes.edit("false");
                    PocketClient.settings().rangeLineThickness.edit("4");
                });
        GameTestSupport.setToggle(c, "ranges.entities.piglin.pickup", true);
        c.waitTicks(80);
        c.takeScreenshot("lake-range");
        server.runCommand("tp @a 1.3 11 0.5 11 12");
        c.waitTicks(10);
        c.takeScreenshot("lake-range-side");
        server.runCommand("kill @e[type=piglin]");
        GameTestSupport.setToggle(c, "ranges.entities.piglin.pickup", false);
    }

    private static void scan(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        c.runOnClient(
                mc -> {
                    PocketClient.settings().scanLineThickness.edit("5");
                    PocketClient.settings().scanColor.faceFill().edit("true");
                });
        server.runCommand("tp @a 0.5 11 -3 0 -7");
        c.runOnClient(
                mc ->
                        PocketClient.scans()
                                .start(
                                        mc,
                                        Set.of(Blocks.LANTERN),
                                        new BlockScanner.Bounds(-7, 10, -5, 7, 18, 15)));
        c.waitTicks(80);
        c.takeScreenshot("lake-scan");
        c.runOnClient(mc -> PocketClient.settings().scanColor.faceFill().edit("false"));
        shot(c, "outlines");
        c.runOnClient(mc -> MapScreen.open(mc, null));
        c.waitTicks(5);
        c.runOnClient(
                mc -> {
                    var screen = (MapScreen) mc.gui.screen();
                    MapScreenAccess.setMode3D(screen, false);
                    // Wider than the other map shots: a block's glow is some 40 blocks across.
                    screen.setViewImmediate(0, 6, 1.6);
                });
        c.waitTicks(30);
        c.runOnClient(mc -> MapScreenAccess.setHeatmap((MapScreen) mc.gui.screen(), true));
        c.waitTicks(10);
        c.getInput().setCursorPos(0, 0);
        c.waitTicks(4);
        c.takeScreenshot("lake-heat");
        c.setScreen(() -> null);
        // Pull back until both corners of the search area fit in the frame.
        server.runCommand("gamemode spectator @a");
        server.runCommand("tp @a -15.5 26 -18.5 -34 26");
        c.runOnClient(
                mc -> {
                    var scans = PocketClient.scans();
                    scans.setAreaVisible(mc, scans.savedScans(mc).getFirst().id(), true);
                    PocketClient.settings().scanAreaLineThickness.edit("5");
                });
        shot(c, "area");
        c.runOnClient(
                mc -> {
                    var scans = PocketClient.scans();
                    scans.setAreaVisible(mc, scans.savedScans(mc).getFirst().id(), false);
                });
        server.runCommand("tp @a 0.5 11 -3 0 -7");
        server.runCommand("gamemode creative @a");
    }

    private static void shot(ClientGameTestContext c, String name) {
        c.waitTicks(10);
        c.takeScreenshot("lake-" + name);
    }

    private static void mapStyles(ClientGameTestContext c) {
        c.runOnClient(
                mc ->
                        MapScreenAccess.setTime(
                                (MapScreen) mc.gui.screen(), PocketSettings.MAP_TIME_NIGHT));
        shot(c, "night");
        c.runOnClient(
                mc -> {
                    var screen = (MapScreen) mc.gui.screen();
                    MapScreenAccess.setTime(screen, PocketSettings.MAP_TIME_DAY);
                    PocketClient.settings().mapMaxZoom.edit("64");
                    screen.setViewImmediate(.5, 9.5, 4.15);
                });
        shot(c, "detail");
        c.runOnClient(
                mc -> PocketClient.settings().map2dStyle.edit(PocketSettings.MAP_TEXTURE_COLORS));
        shot(c, "texture");
        c.runOnClient(
                mc -> PocketClient.settings().map2dStyle.edit(PocketSettings.MAP_CLASSIC_COLORS));
        shot(c, "classic");
        c.runOnClient(
                mc -> {
                    PocketClient.settings().map2dStyle.reset();
                    PocketClient.settings().mapMaxZoom.reset();
                    ((MapScreen) mc.gui.screen()).setViewImmediate(0, 6, 2.52);
                });
        c.waitTicks(10);
    }

    private static void menus(ClientGameTestContext c) {
        c.getInput().setCursorPos(0, 0);
        c.setScreen(
                () -> new SavedScansScreen(null, PocketClient.scans(), PocketClient.settings()));
        c.waitTicks(4);
        GameTestSupport.clickButton(c, "Lantern");
        shot(c, "saved");
        c.setScreen(() -> new EntityEncyclopediaScreen(PocketClient.settingsHub()));
        c.runOnClient(
                mc -> {
                    var screen = (EntityEncyclopediaScreen) mc.gui.screen();
                    GameTestSupport.search(screen).setValue("zombie");
                    screen.openRow(screen.shownRows().getFirst());
                });
        shot(c, "zombie");
        c.setScreen(() -> new BlockEncyclopediaScreen(PocketClient.settingsHub()));
        c.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete(), 600);
        c.runOnClient(mc -> GameTestSupport.search(mc.gui.screen()).setValue("grindstone"));
        c.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete(), 600);
        c.runOnClient(
                mc -> {
                    var screen = (BlockEncyclopediaScreen) mc.gui.screen();
                    screen.openRow(screen.shownRows().getFirst());
                });
        shot(c, "grindstone");
        // Show the synced shared waypoint beside a local one in the waypoints list.
        c.waitFor(mc -> PocketClient.waypoints().serverSharedAllowed(), 200);
        c.runOnClient(
                mc -> {
                    var store = PocketClient.waypoints();
                    var cabin = store.personal().getFirst();
                    PocketClient.waypointSync().publishLocal(cabin);
                    store.add(
                            Waypoint.create("Dock", "minecraft:overworld", 0, 10, -2, 0xFF55B6FF));
                });
        c.waitFor(mc -> PocketClient.waypoints().sharedAll().size() == 1, 200);
        c.runOnClient(mc -> MapScreen.open(mc, null));
        c.waitTicks(15);
        c.runOnClient(mc -> ((MapScreen) mc.gui.screen()).setViewImmediate(0, 6, 2.52));
        c.waitTicks(20);
        c.runOnClient(mc -> mc.gui.setScreen(new WaypointsScreen((MapScreen) mc.gui.screen())));
        shot(c, "waypoints");
        c.runOnClient(
                mc -> {
                    var store = PocketClient.waypoints();
                    for (var wp : store.personal())
                        if (wp.name().equals("Dock")) store.remove(wp.id());
                });
        c.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        GameTestSupport.clickButton(c, "Ranges");
        shot(c, "settings");
        c.runOnClient(mc -> GameTestSupport.search(mc.gui.screen()).setValue("Actual item pickup"));
        GameTestSupport.clickButton(c, "Off");
        shot(c, "pickup");
        GameTestSupport.clickButton(c, "Map");
        c.runOnClient(mc -> GameTestSupport.search(mc.gui.screen()).setValue("2D map zoom"));
        shot(c, "zoom");
        c.setScreen(() -> null);
    }

    private static void targeting(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        // Internal block hitboxes make the crosshair's target visible even with the HUD hidden.
        server.runCommand("tp @a 0.5 11 -1.5 -26.565 3.5");
        server.runCommand(
                "summon wind_charge 1.45 12.53 0.9 {Motion:[0.0d,0.0d,0.0d],acceleration_power:0.0d}");
        shot(c, "projectile");
        c.runOnClient(
                mc -> {
                    GameTestSupport.check(
                            mc.hitResult.getType() == HitResult.Type.ENTITY,
                            "Aim at the wind charge");
                    PocketClient.settings().projectileLimitEnabled.edit("true");
                    PocketClient.settings().projectileRange.edit("0");
                });
        shot(c, "pass");
        c.runOnClient(
                mc ->
                        GameTestSupport.check(
                                mc.hitResult.getType() == HitResult.Type.BLOCK,
                                "Aim through the charge at the lantern"));
        server.runCommand("kill @e[type=wind_charge]");
        c.runOnClient(mc -> PocketClient.settings().projectileLimitEnabled.reset());
    }

    private static void ranges(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("tp @a 0.5 11 0.5 0 29");
        server.runCommand("setblock 0 11 3 polished_blackstone_pressure_plate");
        GameTestSupport.setToggle(c, "blocks.pressurePlates", true);
        c.waitTicks(40);
        shot(c, "plate");
        GameTestSupport.setToggle(c, "blocks.pressurePlates", false);
        server.runCommand("setblock 0 11 3 air");
        server.runCommand("kill @e[type=item]");
        server.runCommand(
                "summon item 0.5 11 3.5 {Item:{id:\"minecraft:diamond_block\",count:1},Motion:[0.0d,0.0d,0.0d]}");
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.itemMerging.edit("true");
                    s.itemMergeColor.faceFill().edit("true");
                });
        shot(c, "merge");
        c.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        GameTestSupport.clickButton(c, "Ranges");
        GameTestSupport.clickButton(c, "Item merging color");
        shot(c, "picker");
        c.setScreen(() -> null);
        c.runOnClient(mc -> PocketClient.settings().itemMerging.edit("false"));
        server.runCommand("kill @e[type=item]");
    }

    private static void tracking(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("time set midnight");
        server.runCommand("summon pig 0.5 11 1.5 {NoAI:1b,Invulnerable:1b,Rotation:[0f,0f]}");
        server.runCommand("tp @a 0.5 11 5.5 180 9");
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.entityTypes.edit("pig");
                    s.entityData.edit("true");
                    s.textScale.edit("0.5");
                });
        GameTestSupport.setToggle(c, "entities.fields.health", true);
        GameTestSupport.setToggle(c, "entities.fields.motion", false);
        c.waitTicks(35);
        shot(c, "data");
        server.runCommand("time set 3000");
        // Look along the planks from the side to separate consecutive hitboxes.
        server.runCommand("fill -2 10 2 -2 12 2 air");
        server.runCommand("setblock -5 11 4 spruce_planks");
        server.runCommand("tp @a -4.5 12 4.5 -90 23");
        server.runCommand("tp @e[type=pig] 0.5 11 2.5 0 0");
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.entityData.edit("false");
                    s.entityTracker.edit("true");
                    s.trackerTypes.edit("pig");
                    s.trackerCurrentTick.edit("true");
                    s.trackerHistoryTicks.edit("80");
                    s.trackerLineThickness.edit("4");
                });
        c.waitTicks(12);
        for (int i = 1; i <= 5; i++) {
            server.runCommand("tp @e[type=pig] 0.5 11 " + (2.5 + .8 * i));
            game.getConnection().waitForClientboundPackets();
            c.waitTicks(4);
        }
        shot(c, "trail");
        server.runCommand("tp @a -0.5 11 3.5 -12 23");
        server.runCommand("tp @e[type=pig] 0.0 11 6.0 160 0");
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.trackerHistoryTicks.edit("0");
                    s.trackerBlockIntersections.edit("true");
                    s.trackerIntersectionLineThickness.edit("4");
                });
        shot(c, "cells");
        c.runOnClient(mc -> PocketClient.settings().entityTracker.edit("false"));
    }

    private static void explosions(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("setblock -4 10 2 spruce_planks");
        server.runCommand("tp @a -3.5 11 2.5 -64 14");
        server.runCommand("tp @e[type=pig] 0.5 11 2.5 60 0");
        server.runCommand("setblock 0 11 4 stone_slab");
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.explosionExposure.edit("true");
                    s.exposureTypes.edit("pig");
                    s.exposureLabels.edit("true");
                    s.exposureLineThickness.edit("2");
                    s.exposurePointSize.edit("6");
                    s.explosionHold.edit("60");
                });
        game.getConnection().waitForClientboundPackets();
        shot(c, "points");
        server.runOnServer(
                s ->
                        s.overworld()
                                .explode(null, .5, 11.6, 6.5, 4, Level.ExplosionInteraction.NONE));
        c.waitTicks(65);
        shot(c, "rays");
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.explosionExposure.edit("false");
                    s.explosionHold.edit("0");
                    s.explosionFade.edit("0");
                });
        c.waitTicks(5);
        c.runOnClient(
                mc -> {
                    var s = PocketClient.settings();
                    s.explosionHold.edit("60");
                    s.explosions.edit("true");
                    s.explosionLineThickness.edit("4");
                });
        server.runCommand("kill @e[type=pig]");
        server.runCommand("setblock 0 11 4 air");
        server.runCommand("setblock -5 11 4 air");
        server.runCommand("setblock -4 10 2 air");
        server.runCommand("fill -2 10 2 -2 11 2 oak_log");
        server.runCommand("setblock -2 12 2 lantern");
        server.runCommand("setblock -11 12 4 spruce_planks");
        server.runCommand("tp @a -10.5 13 4.5 -90 6");
        server.runOnServer(
                s ->
                        s.overworld()
                                .explode(null, .5, 13.6, 4.5, 2, Level.ExplosionInteraction.NONE));
        c.waitTicks(65);
        shot(c, "sphere");
        c.runOnClient(
                mc ->
                        PocketClient.settings()
                                .explosionRadius
                                .edit(PocketSettings.RADIUS_EXPLOSION_POWER));
        shot(c, "power");
        c.runOnClient(mc -> PocketClient.settings().explosions.edit("false"));
    }

    private static void portals(ClientGameTestContext c, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("fill -1 63 0 2 67 0 obsidian");
        server.runCommand("fill 0 64 0 1 66 0 nether_portal[axis=x]");
        String nether = "execute in minecraft:the_nether run ";
        server.runCommand(nether + "forceload add -32 -32 32 32");
        server.runCommand(nether + "fill -18 63 -18 18 80 18 air");
        server.runCommand(nether + "fill -17 62 -17 17 62 17 lava");
        server.runCommand(nether + "fill -13 63 -9 13 63 7 polished_blackstone_bricks");
        for (int x : new int[] {-8, 4}) {
            server.runCommand(nether + "fill " + (x - 1) + " 63 0 " + (x + 2) + " 67 0 obsidian");
            server.runCommand(
                    nether + "fill " + x + " 64 0 " + (x + 1) + " 66 0 nether_portal[axis=x]");
            for (int dx : new int[] {-2, 3})
                server.runCommand(nether + "setblock " + (x + dx) + " 63 0 shroomlight");
        }
        c.runOnClient(
                mc -> {
                    PocketClient.settings().portalLinking.edit("true");
                    PocketClient.settings().portalLineThickness.edit("5");
                });
        server.runCommand("tp @a 0.5 64 0.5 0 0");
        c.waitFor(mc -> mc.level != null && mc.level.dimension() == Level.NETHER, 600);
        server.runCommand(nether + "tp @a -1.0 64 -8.5 0 0");
        game.getConnection().waitForChunksRender();
        c.waitTicks(40);
        shot(c, "link");
        server.runCommand(nether + "fill -4 63 -9 11 63 -1 air");
        server.runCommand(nether + "fill -4 62 -9 11 62 -1 polished_blackstone_bricks");
        // Hover over the center of the scaled chunk without a block beneath the camera.
        server.runCommand("gamemode spectator @a");
        server.runCommand(nether + "tp @a 3.0 67 -5.0 -15 85");
        c.runOnClient(
                mc -> {
                    PocketClient.settings().portalLinking.edit("false");
                    PocketClient.settings().netherChunks.edit("true");
                    PocketClient.settings().netherChunkLineThickness.edit("6");
                });
        shot(c, "grid");
        server.runCommand("gamemode creative @a");
        server.runCommand(nether + "tp @a 3.0 63 -5.0 -18 0");
        c.runOnClient(
                mc -> {
                    PocketClient.settings().netherChunks.edit("false");
                    MapScreen.open(mc, null);
                });
        c.waitTicks(10);
        c.runOnClient(
                mc -> {
                    var screen = (MapScreen) mc.gui.screen();
                    MapScreenAccess.setHeatmap(screen, false);
                    screen.setViewImmediate(0, 0, 2);
                });
        c.getInput().setCursorPos(0, 0);
        c.waitTicks(120);
        shot(c, "roof");
        c.runOnClient(mc -> MapScreenAccess.setCaverns((MapScreen) mc.gui.screen(), true));
        shot(c, "caverns");
        c.setScreen(() -> null);
    }
}
