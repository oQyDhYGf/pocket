package io.github.oqydhygf.pocket.client.map;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.gametest.TestProbe;
import io.github.oqydhygf.pocket.client.gametest.mixin.MapClientServiceAccessor;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.screen.CreateScanScreen;
import io.github.oqydhygf.pocket.client.screen.MapScreen;
import io.github.oqydhygf.pocket.client.screen.MapScreenAccess;
import io.github.oqydhygf.pocket.client.screen.MinimapHud;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.client.screen.SavedScansScreen;
import io.github.oqydhygf.pocket.client.screen.WaypointEditScreen;
import io.github.oqydhygf.pocket.client.screen.WaypointsScreen;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapServerConfig;
import io.github.oqydhygf.pocket.map.MapServerService;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.impl.registry.sync.RemapException;
import net.fabricmc.fabric.impl.registry.sync.RemappableRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * End-to-end client + integrated-server game tests for the world map: recording, byte-identical
 * client/server surfaces, server fill without loading chunks, ungenerated chunks, stamp-fast and
 * changed-chunk refresh, permission settings, 3D zoom/server gating, and vanilla 2D fallback.
 */
@SuppressWarnings("UnstableApiUsage")
public final class WorldMapGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        testRenumberedBlockStates(context);
        try (TestSingleplayerContext game = createWorld(context)) {
            game.getServer().runCommand("gamerule minecraft:advance_time false");
            game.getServer().runCommand("gamerule minecraft:spawn_mobs false");
            game.getServer().runCommand("time set noon");
            game.getServer().runCommand("tp @a 8 10 8 0 0");
            game.getConnection().waitForClientboundPackets();
            game.getConnection().waitForChunksRender();

            context.waitFor(
                    client ->
                            PocketClient.map().ready()
                                    && PocketClient.map().serverModActive()
                                    && PocketClient.map().serverCapabilities() != null,
                    300);

            try {
                testRecordingAndByteIdentity(context, game);
                testServerFillAndUngeneratedWithoutLoading(context, game);
                testRefreshUnchangedStampFastAndChangedReplace(context, game);
                testRefreshNotGeneratedBecomesPresent(context, game);
                testWholeMapSync(context, game);
                testPermissionSettings(context, game);
                test3DZoomLimitStreamingAndGpuPersistence(context, game);
                testTexturesWaypointsAndHeatmap(context, game);
                testSeeThroughGallery(context, game);
                testLightByDayAndNight(context, game);
                test3DFaithfulScene(context, game);
                test3DSeeThroughFromEverySide(context, game);
                testMaxZoom(context);
                testGoToCoordinates(context);
                testChunkSelection(context);
                testSelectionScan(context, game);
                testScanAreas(context, game);
                testVanillaServer2DFallback(context, game);
                testNetherRoofAndCaverns(context, game);
                testSharedWaypointInChat(context);
                testMinimapHud(context);
                testRecordingOffAndClearingTheMap(context, game);
            } finally {
                context.setScreen(() -> null);
                TestProbe.hostIsOperator = true;
                context.runOnClient(
                        client -> {
                            if (PocketClient.map() != null) {
                                TestProbe.vanillaServer = false;
                                TestProbe.noLocalBuilds = false;
                            }
                        });
            }
        }
    }

    /**
     * Fabric numbers the block states anew when the client joins a server whose blocks are numbered
     * differently, and back when it leaves. What the map works out per state number follows both
     * ways, so glass stays glass to it. Done with no world open, as on joining.
     */
    private static void testRenumberedBlockStates(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    RemappableRegistry blocks = (RemappableRegistry) BuiltInRegistries.BLOCK;
                    int glassBefore = Block.getId(Blocks.GLASS.defaultBlockState());
                    int stoneBefore = Block.getId(Blocks.STONE.defaultBlockState());
                    SurfaceData.prepare();
                    PocketClient.map().refreshAppearance(client);
                    // As a server with glass and stone the other way round would number them.
                    Object2IntMap<Identifier> ids = new Object2IntOpenHashMap<>();
                    for (Block block : BuiltInRegistries.BLOCK) {
                        ids.put(
                                BuiltInRegistries.BLOCK.getKey(block),
                                BuiltInRegistries.BLOCK.getId(block));
                    }
                    Identifier glassKey = BuiltInRegistries.BLOCK.getKey(Blocks.GLASS);
                    Identifier stoneKey = BuiltInRegistries.BLOCK.getKey(Blocks.STONE);
                    int glassBlock = ids.getInt(glassKey);
                    ids.put(glassKey, ids.getInt(stoneKey));
                    ids.put(stoneKey, glassBlock);
                    try {
                        blocks.remap(ids, RemappableRegistry.RemapMode.REMOTE);
                        try {
                            int glass = Block.getId(Blocks.GLASS.defaultBlockState());
                            int stone = Block.getId(Blocks.STONE.defaultBlockState());
                            check(
                                    glass == stoneBefore && stone == glassBefore,
                                    "Precondition: glass and stone must be numbered anew");
                            checkGlassAndStone(client, glass, stone, "renumbered");
                        } finally {
                            blocks.unmap();
                        }
                    } catch (RemapException exception) {
                        throw new AssertionError(exception);
                    }
                    checkGlassAndStone(client, glassBefore, stoneBefore, "numbered back");
                });
    }

    private static void checkGlassAndStone(Minecraft client, int glass, int stone, String when) {
        check(
                SurfaceData.isGlassy(glass)
                        && !SurfaceData.isGlassy(stone)
                        && SurfaceData.endsColumn(stone)
                        && !SurfaceData.endsColumn(glass),
                "Sampling must know glass from stone once the states are " + when);
        PocketClient.map().refreshAppearance(client);
        BlockAppearance look = PocketClient.map().appearance();
        check(
                look.isGlass(glass) && !look.isGlass(stone),
                "The map's look must know glass from stone once the states are " + when);
    }

    /** The layer words under one column of a recorded chunk, top first. */
    private static int[] layers(MapTile tile, int localIdx, int column) {
        int off = tile.chunkDataOffset(localIdx);
        int[] columns = tile.columnWordsCopy();
        int start = SurfaceData.layerStart(columns, off, column);
        int count = SurfaceData.layerCount(columns[off + column]);
        return Arrays.copyOfRange(tile.layersOf(localIdx), start, start + count);
    }

    /**
     * A frozen river saved by Pocket 1.1.0 or older recorded the water under its ice and nothing
     * deeper: it is drawn as ice over water, not over the dark of the void.
     */
    private static void checkOlderFrozenRiver() {
        int ice = Block.getId(Blocks.ICE.defaultBlockState());
        int water = Block.getId(Blocks.WATER.defaultBlockState());
        byte[] packed = new byte[SurfaceData.COLUMNS];
        Arrays.fill(packed, SurfaceData.packColor(MapColor.ICE.id, (short) 64, (short) 64));
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(ice, -1));
        int[] layers = new int[SurfaceData.COLUMNS];
        Arrays.fill(layers, SurfaceData.packLayer(1, water));
        int[] shade = new int[SurfaceData.COLUMNS];
        Arrays.fill(shade, SurfaceData.FLAT_SHADE);
        int[] columns = new int[SurfaceData.COLUMNS];
        int[] out = new int[SurfaceData.COLUMNS];
        Arrays.fill(columns, SurfaceData.withUnknownBelow(SurfaceData.packColumn(1, 0)));
        PocketClient.map()
                .texturedColorizer()
                .colorChunk(packed, blocks, columns, layers, 0, shade, shade, 0, 0, out);
        int older = out[0];
        // The same column sampled now, with the void under its water, does draw dark.
        Arrays.fill(columns, SurfaceData.packColumn(1, 0));
        PocketClient.map()
                .texturedColorizer()
                .colorChunk(packed, blocks, columns, layers, 0, shade, shade, 0, 0, out);
        int overVoid = out[0];
        check(
                (older & 0xFF) > (overVoid & 0xFF) + 16 && (older & 0xFF) > 0x60,
                "A frozen river saved by an older version must look like ice over water, not "
                        + Integer.toHexString(older)
                        + " (over the void: "
                        + Integer.toHexString(overVoid)
                        + ")");
    }

    /**
     * A tower of more glass floors than a column keeps, over stone: what lies under the floors kept
     * is not recorded, but it is there, so the column lies on its classic color (the stone), not on
     * the dark of the void.
     */
    private static void checkTallGlassTower() {
        int glass = Block.getId(Blocks.GLASS.defaultBlockState());
        byte[] packed = new byte[SurfaceData.COLUMNS];
        Arrays.fill(packed, SurfaceData.packColor(MapColor.STONE.id, (short) 64, (short) 64));
        int[] blocks = new int[SurfaceData.COLUMNS];
        Arrays.fill(blocks, SurfaceData.packBlock(glass, -1));
        int[] layers = new int[SurfaceData.COLUMNS * SurfaceData.MAX_LAYERS];
        for (int i = 0; i < layers.length; i++) {
            layers[i] = SurfaceData.packLayer(2 * (i % SurfaceData.MAX_LAYERS + 1), glass);
        }
        int[] shade = new int[SurfaceData.COLUMNS];
        Arrays.fill(shade, SurfaceData.FLAT_SHADE);
        int[] columns = new int[SurfaceData.COLUMNS];
        Arrays.fill(
                columns,
                SurfaceData.withUnknownBelow(SurfaceData.packColumn(SurfaceData.MAX_LAYERS, 0)));
        TexturedColorizer colorizer = PocketClient.map().texturedColorizer();
        TexturedColorizer.Columns tower = new TexturedColorizer.Columns();
        colorizer.resolve(packed, blocks, columns, layers, 0, shade, shade, 0, 0, tower);
        int stone =
                TexturedColorizer.multiply(SurfaceData.baseArgb(packed[0]), tower.floorShade[0]);
        check(
                tower.open[0] && tower.under[0] == stone,
                "Glass floors over stone must lie on the stone's color, not "
                        + Integer.toHexString(tower.under[0]));
        // The same floors over nothing at all do lie on the void.
        Arrays.fill(columns, SurfaceData.packColumn(SurfaceData.MAX_LAYERS, 0));
        TexturedColorizer.Columns floating = new TexturedColorizer.Columns();
        colorizer.resolve(packed, blocks, columns, layers, 0, shade, shade, 0, 0, floating);
        check(
                floating.open[0] && floating.under[0] == TexturedColorizer.VOID,
                "Glass floors over nothing must lie on the void");
    }

    /** The colour the 2D map draws at a block column of a loaded tile, with relief shading. */
    private static int drawnColor(MapTile tile, int x, int z) {
        int localIdx = MapTile.localIndex(x >> 4, z >> 4);
        int off = tile.chunkDataOffset(localIdx);
        short[] surface = new short[SurfaceData.WINDOW_CELLS];
        short[] floor = new short[SurfaceData.WINDOW_CELLS];
        tile.reliefWindows(localIdx, null, surface, floor);
        int[] argb = new int[SurfaceData.COLUMNS];
        SurfaceData.rasterizeChunkArgb(
                tile.colorsArray(),
                off,
                tile.blockWordsCopy(),
                tile.columnWordsCopy(),
                off,
                tile.layersOf(localIdx),
                surface,
                floor,
                argb,
                0,
                0,
                SurfaceData.CHUNK_SIDE,
                (x >> 4) << 4,
                (z >> 4) << 4,
                PocketClient.map().texturedColorizer());
        return argb[((z & 15) << 4) | (x & 15)];
    }

    /** Opens the map flat (not in 3D) over a spot, at a zoom (log2 of pixels per block). */
    private static void openFlatMap(
            ClientGameTestContext context, double x, double z, double logZoom) {
        context.runOnClient(
                client -> {
                    if (!(client.gui.screen() instanceof MapScreen)) MapScreen.open(client, null);
                    MapScreen screen = (MapScreen) client.gui.screen();
                    if (screen.is3DMode()) MapScreenAccess.setMode3D(screen, false);
                });
        context.waitFor(
                client -> MapScreenAccess.view((MapScreen) client.gui.screen())[4] == 0.0, 200);
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(x, z, logZoom));
        context.waitTicks(4);
    }

    /** The max zoom setting lets the 2D map zoom in closer, and takes it back out when lowered. */
    private static void testMaxZoom(ClientGameTestContext context) {
        openFlatMap(context, 79, -5.5, 4.0);
        context.runOnClient(
                client -> {
                    PocketClient.settings().mapMaxZoom.edit("64");
                    ((MapScreen) client.gui.screen()).setViewImmediate(79, -5.5, 6.0);
                });
        context.waitTicks(6);
        context.runOnClient(
                client ->
                        check(
                                MapScreenAccess.view((MapScreen) client.gui.screen())[3] == 6.0,
                                "The map must zoom to 64 px per block when allowed"));
        context.takeScreenshot("map-2d-zoom-64");
        context.runOnClient(client -> PocketClient.settings().mapMaxZoom.edit("16"));
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                MapScreenAccess.view((MapScreen) client.gui.screen())[2] <= 4.0,
                                "A lowered limit must take the map back out"));
        context.runOnClient(
                client -> {
                    PocketClient.settings().mapMinZoom.edit("1/2");
                    ((MapScreen) client.gui.screen()).setViewImmediate(79, -5.5, -3.0);
                });
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                MapScreenAccess.view((MapScreen) client.gui.screen())[3] == -1.0,
                                "The map must not zoom out past the min zoom"));
        context.runOnClient(client -> PocketClient.settings().mapMinZoom.edit("1/128"));
    }

    /** The go-to tool centers the map on typed coordinates, then closes its field. */
    private static void testGoToCoordinates(ClientGameTestContext context) {
        openFlatMap(context, 88, -8, 1.0);
        GameTestSupport.clickBelowTabs(context, "Go to coordinates");
        context.waitTicks(2);
        context.getInput().typeChars("200 -300");
        context.waitTick();
        context.takeScreenshot("map-go-to");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    double[] view = MapScreenAccess.view(screen);
                    check(
                            Math.abs(view[0] - 200.5) < 1e-6 && Math.abs(view[1] + 299.5) < 1e-6,
                            "The map must head for the typed coordinates, not "
                                    + view[0]
                                    + ", "
                                    + view[1]);
                    check(
                            screen.children().stream()
                                    .noneMatch(
                                            child ->
                                                    child instanceof EditBox box
                                                            && box.getMessage()
                                                                    .getString()
                                                                    .equals("Go to coordinates")),
                            "The go-to field must close once it went there");
                });
    }

    /**
     * Holding right-click and dragging selects the area between the chunk it started on and the one
     * it let go on, which stays selected when the map is closed and opened again; a new drag
     * replaces it, and a right click, quick or slow, still opens the menu without selecting
     * anything, clearing the selection when away from it. The menu copies the selection's bounds,
     * refreshes it from the server and forgets it.
     */
    private static void testChunkSelection(ClientGameTestContext context) {
        String overworld = "minecraft:overworld";
        context.runOnClient(client -> PocketClient.map().selection().clearAll());
        openFlatMap(context, 88, -8, 1.0);

        // 1. Held and dragged east, over three chunks.
        rightDrag(context, 72, -8, 104, -8);
        context.runOnClient(
                client -> {
                    MapChunkSelection selection = PocketClient.map().selection();
                    check(
                            selection.count(overworld) == 3
                                    && selection.contains(overworld, 4, -1)
                                    && selection.contains(overworld, 5, -1)
                                    && selection.contains(overworld, 6, -1),
                            "A right drag must select the chunks from corner to corner, not "
                                    + selection.count(overworld));
                    check(
                            !((MapScreen) client.gui.screen()).contextMenuOpen(),
                            "A right drag must not open the menu");
                });
        context.runOnClient(
                client -> {
                    String readout =
                            MapScreenAccess.selectionReadout((MapScreen) client.gui.screen());
                    check(
                            readout.equals("3 chunks 48 × 16 blocks"),
                            "The readout must show what is selected, not " + readout);
                });
        context.takeScreenshot("map-chunk-selection");

        // 2. A right click on the map offers what can be done with the selection; its bounds copy
        // as commands take them, over the world's height.
        double[] onSelection = windowPos(context, 88, -8);
        context.getInput().setCursorPos(onSelection[0], onSelection[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    List<String> labels =
                            MapScreenAccess.contextMenuLabels((MapScreen) client.gui.screen());
                    check(
                            labels.containsAll(
                                    List.of(
                                            "Deselect chunk",
                                            "Selection",
                                            "Copy bounds",
                                            "Refresh from server",
                                            "Scan for blocks",
                                            "Forget chunks",
                                            "Clear selection (3 chunks)")),
                            "The menu must offer the selection's actions, not " + labels);
                });
        context.takeScreenshot("map-selection-menu");
        clickMenuRow(context, "Copy bounds");
        context.runOnClient(
                client ->
                        check(
                                client.keyboardHandler
                                        .getClipboard()
                                        .equals("64 -64 -16 111 319 -1"),
                                "Copy bounds must copy the box, not "
                                        + client.keyboardHandler.getClipboard()));

        // 3. Refresh asks the server again for every selected chunk, even one the map thinks is
        // current: a chunk whose saved surface was replaced by snow gets its real one back.
        byte snow = SurfaceData.packColor(MapColor.SNOW.id, (short) 64, (short) 64);
        context.runOnClient(
                client -> {
                    byte[] colors = new byte[SurfaceData.COLUMNS];
                    Arrays.fill(colors, snow);
                    short[] heights = new short[SurfaceData.COLUMNS];
                    Arrays.fill(heights, (short) 64);
                    PocketClient.map()
                            .store()
                            .putChunk(overworld, 5, -1, colors, 0, heights, 0, 1L);
                });
        context.getInput().setCursorPos(onSelection[0], onSelection[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        int refreshed = context.computeOnClient(client -> PocketClient.map().refreshesFinished());
        clickMenuRow(context, "Refresh from server");
        context.waitFor(client -> PocketClient.map().refreshesFinished() > refreshed, 200);
        context.runOnClient(
                client -> {
                    MapTile tile = PocketClient.map().store().getLoadedTile(overworld, 0, -1);
                    check(
                            tile.colorAt(MapTile.localIndex(5, -1), 8, 8) != snow,
                            "Refresh must bring back the server's surface");
                });

        // 4. Closed and opened again, the map keeps them.
        context.setScreen(() -> null);
        context.runOnClient(client -> MapScreen.open(client, null));
        context.waitForScreen(MapScreen.class);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.map().selection().count(overworld) == 3,
                                "The selection must stay when the map is opened again"));
        openFlatMap(context, 88, -8, 1.0);

        // 5. A new drag, from its far corner back to the near one, replaces the selection with the
        // area between them.
        rightDrag(context, 152, -24, 136, -8);
        context.runOnClient(
                client -> {
                    MapChunkSelection selection = PocketClient.map().selection();
                    check(
                            selection.count(overworld) == 4
                                    && selection.contains(overworld, 8, -2)
                                    && selection.contains(overworld, 9, -1)
                                    && !selection.contains(overworld, 4, -1),
                            "A new drag must replace the selection with its area, not "
                                    + selection.count(overworld));
                });

        // 6. The chunk under the cursor is outlined.
        double[] spot = windowPos(context, 120, -8);
        context.getInput().setCursorPos(spot[0], spot[1]);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    int[] outlined = MapScreenAccess.outlinedChunk((MapScreen) client.gui.screen());
                    check(
                            outlined != null && outlined[0] == 7 && outlined[1] == -1,
                            "The chunk under the cursor must be outlined, not "
                                    + Arrays.toString(outlined));
                });
        context.takeScreenshot("map-chunk-hover");

        // 7. A quick right click away from the selection opens the menu and clears it.
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    check(
                            ((MapScreen) client.gui.screen()).contextMenuOpen(),
                            "A right click must open the menu");
                    check(
                            PocketClient.map().selection().count(overworld) == 0,
                            "A right click away from the selection must clear it");
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.getInput().setCursorPos(0, 0);
        context.waitTick();

        // 8. A slow right click held still on a selected chunk opens the menu too, and leaves the
        // selection as it was.
        rightDrag(context, 72, -40, 72, -8);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.map().selection().count(overworld) == 3,
                                "A drag down a column must select it"));
        double[] selected = windowPos(context, 72, -8);
        context.getInput().setCursorPos(selected[0], selected[1]);
        context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(16);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.map().selection().count(overworld) == 3,
                                "Holding right-click still must not select or deselect"));
        context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    check(
                            ((MapScreen) client.gui.screen()).contextMenuOpen(),
                            "A slow right click must open the menu");
                    MapChunkSelection selection = PocketClient.map().selection();
                    check(
                            selection.count(overworld) == 3 && selection.contains(overworld, 4, -1),
                            "A slow right click must leave the selection as it was");
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.getInput().setCursorPos(0, 0);
        context.waitTick();

        // 9. Forget deletes the selected chunks from the saved map, once confirmed, and the
        // selection with them.
        // A quick right click on the selection keeps it.
        context.getInput().setCursorPos(selected[0], selected[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.map().selection().count(overworld) == 3,
                                "A right click on the selection must keep it"));
        clickMenuRow(context, "Forget chunks");
        context.waitTicks(2);
        context.takeScreenshot("map-forget-confirm");
        GameTestSupport.clickBelowTabs(context, "Forget");
        context.waitForScreen(MapScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.map().selection().count(overworld) == 0,
                            "Forgetting must clear the selection");
                    MapTile tile = PocketClient.map().store().getLoadedTile(overworld, 0, -1);
                    check(
                            tile.status(MapTile.localIndex(4, -1)) == SurfaceData.STATUS_ABSENT
                                    && tile.status(MapTile.localIndex(5, -1))
                                            == SurfaceData.STATUS_PRESENT,
                            "Only the selected chunks must be forgotten");
                    PocketClient.map().flush();
                    try {
                        MapTile saved =
                                MapTile.readFile(
                                        PocketClient.map().store().tilePath(overworld, 0, -1),
                                        0,
                                        -1);
                        check(
                                saved.status(MapTile.localIndex(4, -1))
                                        == SurfaceData.STATUS_ABSENT,
                                "The forgotten chunk must be gone from the saved file");
                    } catch (java.io.IOException exception) {
                        throw new AssertionError(exception);
                    }
                });

        // 10. From the farthest zoom, where a chunk spans half a pixel, a selected area is solid.
        context.runOnClient(
                client -> {
                    MapChunkSelection selection = PocketClient.map().selection();
                    for (int cx = -64; cx < 64; cx++) {
                        for (int cz = -64; cz < 0; cz++) selection.set(overworld, cx, cz, true);
                    }
                    ((MapScreen) client.gui.screen()).setViewImmediate(0, -512, -5.0);
                });
        context.waitTicks(4);
        context.takeScreenshot("map-chunk-selection-far");

        // 11. A drag further than an area can span selects as far as it can, and says so.
        openFlatMap(context, 0, -8, -4.0);
        rightDrag(context, -4392, -8, 4392, -8);
        context.runOnClient(
                client -> {
                    MapChunkSelection selection = PocketClient.map().selection();
                    int side = MapChunkSelection.MAX_AREA_SIDE;
                    check(
                            selection.count(overworld) == side
                                    && selection.contains(overworld, -275, -1)
                                    && selection.contains(overworld, -275 + side - 1, -1)
                                    && !selection.contains(overworld, -275 + side, -1),
                            "A drag past the most an area spans must stop there, not "
                                    + selection.count(overworld));
                    String notice = MapScreenAccess.notice((MapScreen) client.gui.screen());
                    check(
                            notice != null && notice.contains(String.valueOf(side)),
                            "A capped area must say so, not " + notice);
                });
        context.runOnClient(client -> PocketClient.map().selection().clearAll());
    }

    /**
     * The selection's menu opens the scan setup on the box around the selected chunks, over the
     * world's height, and the scan it starts searches only the selected chunks in that box.
     */
    private static void testSelectionScan(
            ClientGameTestContext context, TestSingleplayerContext game) {
        String overworld = "minecraft:overworld";
        // One gold block in each of chunks (1, -2), (2, -2) and (3, -2); the middle one is not
        // selected.
        BlockPos[] gold = {
            new BlockPos(24, 100, -24), new BlockPos(40, 100, -24), new BlockPos(56, 100, -24)
        };
        for (BlockPos pos : gold)
            game.getServer()
                    .runCommand(
                            "setblock "
                                    + pos.getX()
                                    + " "
                                    + pos.getY()
                                    + " "
                                    + pos.getZ()
                                    + " minecraft:gold_block");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> client.level.getBlockState(gold[2]).is(Blocks.GOLD_BLOCK));
        GameTestSupport.deleteScans(context);

        // 1. A box over more chunks than a scan may cover greys the item out.
        context.runOnClient(
                client -> {
                    MapChunkSelection selection = PocketClient.map().selection();
                    selection.clearAll();
                    selection.set(overworld, 0, 0, true);
                    selection.set(overworld, 256, 256, true);
                });
        openFlatMap(context, 40, -24, 1.0);
        // On the selection's box: a right click away from it would clear it.
        double[] inBox = windowPos(context, 8, 8);
        context.getInput().setCursorPos(inBox[0], inBox[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        clickMenuRow(context, "Scan for blocks");
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() instanceof MapScreen screen
                                        && screen.contextMenuOpen(),
                                "A selection too wide to scan must not open the scan setup"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitTick();

        // 2. Two chunks with one between them: the setup starts on the box around them, and Cancel
        // goes back to the map. The chunk between them is in the box, so a right click there keeps
        // the selection.
        double[] spot = windowPos(context, 40, -24);
        context.runOnClient(
                client -> {
                    MapChunkSelection selection = PocketClient.map().selection();
                    selection.clearAll();
                    selection.set(overworld, 1, -2, true);
                    selection.set(overworld, 3, -2, true);
                });
        context.getInput().setCursorPos(spot[0], spot[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        clickMenuRow(context, "Scan for blocks");
        context.waitForScreen(CreateScanScreen.class);
        context.runOnClient(
                client -> {
                    Screen screen = client.gui.screen();
                    String corners =
                            String.join(
                                    " ",
                                    GameTestSupport.field(screen, "Start X").getValue(),
                                    GameTestSupport.field(screen, "Start Y").getValue(),
                                    GameTestSupport.field(screen, "Start Z").getValue(),
                                    GameTestSupport.field(screen, "End X").getValue(),
                                    GameTestSupport.field(screen, "End Y").getValue(),
                                    GameTestSupport.field(screen, "End Z").getValue());
                    check(
                            corners.equals("16 -64 -32 63 319 -17"),
                            "The scan area must be the selection's box, not " + corners);
                });
        GameTestSupport.clickBelowTabs(context, "Cancel");
        context.waitForScreen(MapScreen.class);

        // 3. Scanned for gold, it finds the blocks in the selected chunks only.
        context.getInput().setCursorPos(spot[0], spot[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTicks(2);
        clickMenuRow(context, "Scan for blocks");
        context.waitForScreen(CreateScanScreen.class);
        context.runOnClient(
                client ->
                        GameTestSupport.search(client.gui.screen())
                                .setValue("minecraft:gold_block"));
        GameTestSupport.clickButton(context, "minecraft:gold_block");
        context.takeScreenshot("map-selection-scan");
        GameTestSupport.clickBelowTabs(context, "Create scan");
        context.waitForScreen(SavedScansScreen.class);
        context.waitFor(client -> !PocketClient.scans().busy(), 300);
        context.runOnClient(
                client -> {
                    var scans = PocketClient.scans().savedScans(client);
                    check(scans.size() == 1, "The selection must start one scan, not " + scans);
                    var scan = scans.getFirst();
                    check(
                            scan.marks() == 2
                                    && PocketClient.scans().contains(gold[0])
                                    && !PocketClient.scans().contains(gold[1])
                                    && PocketClient.scans().contains(gold[2]),
                            "The scan must find gold in the selected chunks only, not "
                                    + scan.marks()
                                    + " blocks");
                    check(
                            scan.pendingChunks() == 0,
                            "The chunks left out must not wait to be scanned: "
                                    + scan.pendingChunks());
                });
        GameTestSupport.deleteScans(context);
        for (BlockPos pos : gold)
            game.getServer()
                    .runCommand(
                            "setblock "
                                    + pos.getX()
                                    + " "
                                    + pos.getY()
                                    + " "
                                    + pos.getZ()
                                    + " air");
        context.runOnClient(client -> PocketClient.map().selection().clearAll());
        context.setScreen(() -> null);
        openFlatMap(context, 8, 8, 1.0);
    }

    /**
     * Saved scan areas on the 2D map: each in its own area color, with the chunks its scan has yet
     * to check shaded, and only for scans shown on the map, whether or not their area is outlined
     * in the world.
     */
    private static void testScanAreas(ClientGameTestContext context, TestSingleplayerContext game) {
        GameTestSupport.deleteScans(context);
        String overworld = "minecraft:overworld";
        // Something for the scan around the player to find: one with nothing found and nothing
        // left to check is forgotten.
        BlockPos emerald = new BlockPos(4, 12, 4);
        game.getServer().runCommand("setblock 4 12 4 minecraft:emerald_block");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> client.level.getBlockState(emerald).is(Blocks.EMERALD_BLOCK));
        BlockScanner.ScanId[] ids = new BlockScanner.ScanId[3];
        context.runOnClient(
                client -> {
                    PocketClient.map().selection().clearAll();
                    BlockScanner scans = PocketClient.scans();
                    // Reaches well past the loaded chunks, which leaves most of it to check.
                    var wide =
                            scans.start(
                                    client,
                                    Set.of(Blocks.GOLD_BLOCK),
                                    new BlockScanner.Bounds(-120, -64, -88, 391, 319, 167));
                    // Around the player: checked at once.
                    var near =
                            scans.start(
                                    client,
                                    Set.of(Blocks.EMERALD_BLOCK),
                                    new BlockScanner.Bounds(-40, 0, -40, 39, 20, 39));
                    var hidden =
                            scans.start(
                                    client,
                                    Set.of(Blocks.DIRT),
                                    new BlockScanner.Bounds(-200, 0, 200, -100, 20, 300));
                    check(
                            wide.accepted() && near.accepted() && hidden.accepted(),
                            "The scans for the map must start");
                    ids[0] = wide.id();
                    ids[1] = near.id();
                    ids[2] = hidden.id();
                    // The map follows Show on map, not Show area: the wide area is outlined only
                    // on the map, and the hidden one only in the world.
                    scans.setAreaVisible(client, ids[1], true);
                    scans.setAreaVisible(client, ids[2], true);
                    scans.setMapVisible(client, ids[2], false);
                    scans.setAreaColor(client, ids[0], 0xFFFF55AA);
                });
        context.waitFor(client -> !PocketClient.scans().busy(), 600);
        context.runOnClient(
                client -> {
                    var areas = PocketClient.scans().mapAreas(overworld);
                    check(areas.size() == 2, "Only areas shown on the map must be on it: " + areas);
                    // Started in the same tick, the scans may share a creation time, so the order
                    // they are drawn in says nothing of which is which.
                    var wide = mapArea(areas, ids[0]);
                    var near = mapArea(areas, ids[1]);
                    check(
                            wide != null && near != null,
                            "The wide and near areas must be on the map: " + areas);
                    check(wide.color() == 0xFFFF55AA, "The wide area must keep its own color");
                    check(
                            near.color() == PocketClient.settings().scanAreaColor.get(),
                            "An area without its own color must follow the setting");
                    check(
                            near.pending() == null,
                            "An area checked in full must have nothing pending");
                    check(
                            wide.pending() != null
                                    && wide.pending().contains(24, 10)
                                    && !wide.pending().contains(0, 0),
                            "Far chunks must be pending and the player's must not");
                    check(
                            mapArea(PocketClient.scans().mapAreas(overworld), ids[0]).pending()
                                    == wide.pending(),
                            "Pending chunks must be reused until more of them are checked");
                });
        openFlatMap(context, 136, 40, -1.0);
        context.takeScreenshot("map-scan-areas");
        openFlatMap(context, 120, 40, 1.0);
        context.takeScreenshot("map-scan-areas-close");
        openFlatMap(context, 136, 40, -4.0);
        context.takeScreenshot("map-scan-areas-far");
        context.runOnClient(client -> PocketClient.settings().mapScanAreas.edit("false"));
        openFlatMap(context, 136, 40, -1.0);
        context.takeScreenshot("map-scan-areas-off");
        context.runOnClient(client -> PocketClient.settings().mapScanAreas.reset());
        GameTestSupport.deleteScans(context);
    }

    /** The area on the map of the scan {@code id}, or null when it is not there. */
    private static BlockScanner.@Nullable MapArea mapArea(
            List<BlockScanner.MapArea> areas, BlockScanner.ScanId id) {
        return areas.stream().filter(area -> area.id().equals(id.scan())).findFirst().orElse(null);
    }

    /** Clicks the open right-click menu's row labeled {@code label}. */
    private static void clickMenuRow(ClientGameTestContext context, String label) {
        double[] point =
                context.computeOnClient(
                        client -> {
                            int[] gui =
                                    MapScreenAccess.contextMenuRow(
                                            (MapScreen) client.gui.screen(), label);
                            check(gui != null, "The menu must have a row labeled " + label);
                            var window = client.getWindow();
                            return new double[] {
                                gui[0]
                                        * (double) window.getScreenWidth()
                                        / window.getGuiScaledWidth(),
                                gui[1]
                                        * (double) window.getScreenHeight()
                                        / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(point[0], point[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTicks(2);
        context.getInput().setCursorPos(0, 0);
    }

    /** Holds right-click on the 2D map at one block and lets go at another, moving in steps. */
    private static void rightDrag(
            ClientGameTestContext context, double fromX, double fromZ, double toX, double toZ) {
        double[] from = windowPos(context, fromX, fromZ);
        double[] to = windowPos(context, toX, toZ);
        var input = context.getInput();
        input.setCursorPos(from[0], from[1]);
        input.holdMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTick();
        for (int i = 1; i <= 4; i++) {
            input.setCursorPos(
                    from[0] + (to[0] - from[0]) * i / 4, from[1] + (to[1] - from[1]) * i / 4);
            context.waitTick();
        }
        input.releaseMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        context.waitTick();
        input.setCursorPos(0, 0);
    }

    /** Where a block column is on the open 2D map, in window pixels. */
    private static double[] windowPos(ClientGameTestContext context, double x, double z) {
        return context.computeOnClient(
                client -> {
                    double[] gui = MapScreenAccess.screenPos((MapScreen) client.gui.screen(), x, z);
                    var window = client.getWindow();
                    return new double[] {
                        gui[0] * window.getScreenWidth() / window.getGuiScaledWidth(),
                        gui[1] * window.getScreenHeight() / window.getGuiScaledHeight()
                    };
                });
    }

    /** How waypoints shared in chat look there. */
    private static void testSharedWaypointInChat(ClientGameTestContext context) {
        context.setScreen(() -> null);
        context.runOnClient(
                client ->
                        client.gui
                                .hud
                                .getChat()
                                .addClientSystemMessage(
                                        Component.literal(
                                                "<Alex> meet at [name:\"Cave\", x:31, y:21, z:16,"
                                                        + " dim:minecraft:the_nether] or here"
                                                        + " [x:-5, y:70, z:12]")));
        context.setScreen(() -> new ChatScreen("", false));
        context.waitTicks(3);
        context.takeScreenshot("chat-shared-waypoint");
        context.setScreen(() -> null);
    }

    /**
     * The block state recorded at a column of chunk (0, 0), or -1 while its tile is not in RAM (on
     * the client thread).
     */
    private static int recordedState(int x, int z) {
        MapTileStore store = PocketClient.map().store();
        MapTile tile = store == null ? null : store.getLoadedTile("minecraft:overworld", 0, 0);
        if (tile == null) return -1;
        return SurfaceData.blockState(tile.blockAt(MapTile.localIndex(0, 0), x, z));
    }

    private static long savedTiles(Path dir) {
        if (!Files.exists(dir)) return 0;
        try (var walk = Files.walk(dir)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(".umap")).count();
        } catch (java.io.IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void testRecordingOffAndClearingTheMap(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int iron = Block.getId(Blocks.IRON_BLOCK.defaultBlockState());
        int diamond = Block.getId(Blocks.DIAMOND_BLOCK.defaultBlockState());
        game.getServer().runCommand("setblock 13 11 13 minecraft:iron_block");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> recordedState(13, 13) == iron, 100);

        // Off: block changes are not saved, and nothing is asked of the server.
        context.runOnClient(client -> PocketClient.settings().mapRecord.edit("false"));
        context.waitTicks(2);
        game.getServer().runCommand("setblock 13 11 13 minecraft:diamond_block");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(6);
        check(
                context.computeOnClient(client -> recordedState(13, 13)) == iron,
                "A block change must not be recorded while recording is off");
        check(
                context.computeOnClient(
                        client ->
                                !PocketClient.map().syncAvailable()
                                        && PocketClient.map().refreshProblem() != null),
                "Nothing may be asked of the server while recording is off");

        // On again: the chunks loaded meanwhile are recorded at once.
        context.runOnClient(client -> PocketClient.settings().mapRecord.edit("true"));
        context.waitFor(client -> recordedState(13, 13) == diamond, 100);

        // The world's saved map is measured, then cleared; with recording off it stays empty.
        context.runOnClient(client -> PocketClient.map().flush());
        context.waitFor(
                client -> {
                    var usage = PocketClient.map().diskUsage();
                    return usage != null && usage.files() > 0 && usage.bytes() > 0;
                },
                200);
        Path dir = context.computeOnClient(client -> PocketClient.map().store().worldDirectory());
        long before = context.computeOnClient(client -> PocketClient.map().diskUsage().bytes());
        check(savedTiles(dir) > 0, "The map must have saved tiles before it is cleared");
        context.runOnClient(client -> PocketClient.settings().mapRecord.edit("false"));
        // Through the settings: Map → Recording shows the size and clears it after asking.
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        clickButton(context, "Map");
        context.waitFor(
                client ->
                        controls(client.gui.screen()).stream()
                                .anyMatch(
                                        widget ->
                                                widget.active
                                                        && widget.getMessage()
                                                                .getString()
                                                                .equals("Clear…")),
                100);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("map-storage-settings");
        clickButton(context, "Clear…");
        context.takeScreenshot("map-storage-clear-confirm");
        clickBelowTabs(context, "Clear map");
        context.setScreen(() -> null);
        context.waitFor(
                client -> !PocketClient.map().clearing() && PocketClient.map().ready(), 300);
        check(savedTiles(dir) == 0, "Clearing must delete every saved tile");
        check(
                context.computeOnClient(client -> recordedState(13, 13)) == -1,
                "The reopened map must not hold the cleared tiles");
        context.waitFor(
                client -> {
                    var usage = PocketClient.map().diskUsage();
                    return usage != null && usage.bytes() < before;
                },
                200);

        // Recording on again records the area around the player into the empty map.
        context.runOnClient(client -> PocketClient.settings().mapRecord.reset());
        context.waitFor(client -> recordedState(13, 13) == diamond, 100);
    }

    private static void testRecordingAndByteIdentity(
            ClientGameTestContext context, TestSingleplayerContext game) {
        // Build a diverse test chunk at (0, 0): stone, grass, water, torch (MapColor.NONE
        // fallback),
        // and varying heights to exercise every heightmap priority and shading rule.
        game.getServer()
                .runOnServer(
                        server -> {
                            ServerLevel level = server.overworld();
                            for (int x = 0; x < 16; x++) {
                                for (int z = 0; z < 16; z++) {
                                    boolean inWaterBasin = x >= 1 && x <= 3 && z >= 1 && z <= 14;
                                    boolean basinRim = !inWaterBasin && x <= 4 && z <= 15;
                                    int h = inWaterBasin ? 6 : basinRim ? 6 : 6 + (z % 4);
                                    for (int y = 4; y <= 14; y++) {
                                        level.setBlock(
                                                new BlockPos(x, y, z),
                                                Blocks.AIR.defaultBlockState(),
                                                2);
                                    }
                                    for (int y = 4; y <= h; y++) {
                                        var state =
                                                y == h
                                                        ? (inWaterBasin
                                                                ? Blocks.WATER.defaultBlockState()
                                                                : x < 8
                                                                        ? Blocks.GRASS_BLOCK
                                                                                .defaultBlockState()
                                                                        : Blocks.STONE
                                                                                .defaultBlockState())
                                                        : Blocks.DIRT.defaultBlockState();
                                        level.setBlock(new BlockPos(x, y, z), state, 2);
                                    }
                                }
                            }
                            // Place a torch (MapColor.NONE) on top of stone to test heightmap
                            // fallback.
                            level.setBlock(
                                    new BlockPos(10, 8, 1), Blocks.TORCH.defaultBlockState(), 2);
                        });
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(6);

        // 1. Verify block change recording updates the exact column on the client.
        game.getServer().runCommand("setblock 12 11 12 minecraft:gold_block");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(6);

        byte[] clientBytes =
                context.computeOnClient(
                        client -> {
                            MapTileStore store = PocketClient.map().store();
                            MapTile tile = store.getLoadedTile("minecraft:overworld", 0, 0);
                            check(tile != null, "Client must have recorded tile (0,0)");
                            int localIdx = MapTile.localIndex(0, 0);
                            check(
                                    tile.status(localIdx) == SurfaceData.STATUS_PRESENT,
                                    "Chunk (0,0) must be recorded on client");
                            byte goldPacked = tile.colorAt(localIdx, 12, 12);
                            check(
                                    ((goldPacked & 0xFF) >> 2) == MapColor.GOLD.id
                                            && tile.heightAt(localIdx, 12, 12) == 11,
                                    "Block change must update client surface color & height: "
                                            + ((goldPacked & 0xFF) >> 2)
                                            + " y="
                                            + tile.heightAt(localIdx, 12, 12));
                            int off = tile.chunkDataOffset(localIdx);
                            int goldWord = tile.blockAt(localIdx, 12, 12);
                            check(
                                    SurfaceData.blockState(goldWord)
                                                    == Block.getId(
                                                            Blocks.GOLD_BLOCK.defaultBlockState())
                                            && SurfaceData.blockBiome(goldWord) >= 0,
                                    "Block change must record the surface block and its biome");
                            // The torch on the stone at (10, 8, 1) lights its column and, a
                            // level less, the stone beside it; the far corner stays dark.
                            int[] columns = tile.columnWordsCopy();
                            int torch = SurfaceData.columnLight(columns[off + (1 << 4 | 10)]);
                            int beside = SurfaceData.columnLight(columns[off + (1 << 4 | 11)]);
                            int far = SurfaceData.columnLight(columns[off + (15 << 4)]);
                            check(
                                    torch == 14 && beside == 13 && far == 0,
                                    "Columns must record their block light: torch "
                                            + torch
                                            + ", beside "
                                            + beside
                                            + ", far "
                                            + far);
                            byte[] canonical = new byte[SurfaceData.MAX_CANONICAL_BYTES];
                            int length =
                                    SurfaceData.writeCanonical(
                                            tile.colorsArray(),
                                            off,
                                            tile.heightsArray(),
                                            off,
                                            tile.blockWordsCopy(),
                                            tile.columnWordsCopy(),
                                            off,
                                            tile.layersOf(localIdx),
                                            canonical);
                            return Arrays.copyOf(canonical, length);
                        });

        // 2. Compare against server in-memory chunk AND server storage (after saving to disk).
        byte[][] serverBytes =
                game.getServer()
                        .computeOnServer(
                                server -> {
                                    ServerLevel level = server.overworld();
                                    LevelChunk chunk = level.getChunkSource().getChunkNow(0, 0);
                                    check(chunk != null, "Server chunk (0,0) should be loaded");
                                    byte[] colors = new byte[SurfaceData.COLUMNS];
                                    short[] heights = new short[SurfaceData.COLUMNS];
                                    int[] blocks = new int[SurfaceData.COLUMNS];
                                    int[] columns = new int[SurfaceData.COLUMNS];
                                    int[] layers =
                                            SurfaceData.sampleLoadedChunk(
                                                    chunk, colors, 0, heights, 0, blocks, columns,
                                                    0, false);
                                    byte[] memCanonical = new byte[SurfaceData.MAX_CANONICAL_BYTES];
                                    int length =
                                            SurfaceData.writeCanonical(
                                                    colors,
                                                    0,
                                                    heights,
                                                    0,
                                                    blocks,
                                                    columns,
                                                    0,
                                                    layers,
                                                    memCanonical);
                                    memCanonical = Arrays.copyOf(memCanonical, length);

                                    // Flush to region storage and compute directly from storage.
                                    server.saveEverything(false, true, true);
                                    level.getChunkSource().chunkMap.synchronize(true).join();
                                    byte[] storageCanonical =
                                            MapServerService.computeSurfaceCanonicalFromStorage(
                                                    level, new ChunkPos(0, 0));
                                    return new byte[][] {memCanonical, storageCanonical};
                                });

        check(
                Arrays.equals(clientBytes, serverBytes[0]),
                "Client recorded surface bytes must be byte-identical to server memory bytes");
        check(
                serverBytes[1] != null && Arrays.equals(clientBytes, serverBytes[1]),
                "Client recorded surface bytes must be byte-identical to server storage bytes");
    }

    private static void testServerFillAndUngeneratedWithoutLoading(
            ClientGameTestContext context, TestSingleplayerContext game) {
        // Generate and save two distant chunks at (40, 0) and (41, 0) with emerald & diamond roofs,
        // then move player back to (0, 0) and wait until they fully unload from server memory.
        int targetCx1 = 40;
        int targetCx2 = 41;
        int ungenCx = 120; // In region r.3.0.mca, never visited.

        game.getServer().runCommand("tp @a " + (targetCx1 * 16 + 8) + " 12 8");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);
        game.getServer()
                .runOnServer(
                        server -> {
                            ServerLevel level = server.overworld();
                            for (int x = targetCx1 * 16; x < targetCx1 * 16 + 16; x++) {
                                for (int z = 0; z < 16; z++) {
                                    level.setBlock(
                                            new BlockPos(x, 10, z),
                                            Blocks.DIAMOND_BLOCK.defaultBlockState(),
                                            2);
                                }
                            }
                            for (int x = targetCx2 * 16; x < targetCx2 * 16 + 16; x++) {
                                for (int z = 0; z < 16; z++) {
                                    level.setBlock(
                                            new BlockPos(x, 10, z),
                                            Blocks.LAPIS_BLOCK.defaultBlockState(),
                                            2);
                                }
                            }
                            server.saveEverything(false, true, true);
                        });
        game.getServer().runCommand("tp @a 8 10 8");
        game.getConnection().waitForClientboundPackets();

        // Wait until (40,0) and (41,0) are completely unloaded on both client and server.
        context.waitFor(
                client ->
                        client.level
                                        .getChunkSource()
                                        .getChunk(targetCx1, 0, ChunkStatus.FULL, false)
                                == null,
                600);
        boolean unloaded = false;
        for (int i = 0; i < 200 && !unloaded; i++) {
            unloaded =
                    game.getServer()
                            .computeOnServer(
                                    server ->
                                            server.overworld()
                                                                    .getChunkSource()
                                                                    .getChunkNow(targetCx1, 0)
                                                            == null
                                                    && server.overworld()
                                                                    .getChunkSource()
                                                                    .getChunkNow(targetCx2, 0)
                                                            == null);
            if (!unloaded) context.waitTicks(2);
        }
        check(unloaded, "Test precondition: chunks (40,0) and (41,0) did not unload on server");

        // Save all chunks to disk and delete client's local map tile (1, 0) so (40,0)&(41,0) are
        // unseen!
        game.getServer()
                .runOnServer(
                        server -> {
                            server.saveEverything(false, true, true);
                            server.overworld().getChunkSource().chunkMap.synchronize(true).join();
                        });
        context.runOnClient(
                client -> {
                    MapClientService map = PocketClient.map();
                    map.flush();
                    Path tile10 = map.store().tilePath("minecraft:overworld", 1, 0);
                    try {
                        Files.deleteIfExists(tile10);
                    } catch (Exception exception) {
                        throw new AssertionError(exception);
                    }
                    // Reset store so tile (1,0) is cleanly absent from client RAM too.
                    map.worldClosed();
                });
        context.waitFor(client -> PocketClient.map().ready(), 200);
        game.getServer()
                .runOnServer(
                        server -> {
                            for (var p : server.getPlayerList().getPlayers()) {
                                MapServerService.sendCapabilities(p);
                            }
                        });
        context.waitFor(client -> PocketClient.map().serverModActive(), 100);

        Path ungenRegion =
                game.getServer()
                        .computeOnServer(
                                server ->
                                        server.getWorldPath(LevelResource.ROOT)
                                                .resolve("region")
                                                .resolve("r.3.0.mca"));
        check(
                !Files.exists(ungenRegion),
                "Precondition: ungenerated region file must not exist yet: " + ungenRegion);

        // Open MapScreen via /pocket map and pan over unloaded (40,0) and (41,0).
        context.runOnClient(client -> client.player.connection.sendCommand("pocket map"));
        context.waitForScreen(MapScreen.class);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(targetCx1 * 16 + 16, 8, 1.0);
                });

        // Wait for server fill to deliver (40,0) and (41,0) to client!
        context.waitFor(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 1, 0);
                    return tile != null
                            && tile.status(MapTile.localIndex(targetCx1, 0))
                                    == SurfaceData.STATUS_PRESENT
                            && tile.status(MapTile.localIndex(targetCx2, 0))
                                    == SurfaceData.STATUS_PRESENT;
                },
                300);

        // Verify filled colors and server stamps on client, AND assert server NEVER loaded them!
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 1, 0);
                    int idx1 = MapTile.localIndex(targetCx1, 0);
                    int idx2 = MapTile.localIndex(targetCx2, 0);
                    check(
                            ((tile.colorAt(idx1, 8, 8) & 0xFF) >> 2) == MapColor.DIAMOND.id,
                            "Server fill must return diamond block surface at (40,0)");
                    check(
                            ((tile.colorAt(idx2, 8, 8) & 0xFF) >> 2) == MapColor.LAPIS.id,
                            "Server fill must return lapis block surface at (41,0)");
                    check(
                            tile.stamp(idx1) != 0L && tile.stamp(idx2) != 0L,
                            "Server-filled chunks must store server modification stamps");
                });
        boolean loadedAfterFill =
                game.getServer()
                        .computeOnServer(
                                server ->
                                        server.overworld()
                                                                .getChunkSource()
                                                                .getChunkNow(targetCx1, 0)
                                                        != null
                                                || server.overworld()
                                                                .getChunkSource()
                                                                .getChunkNow(targetCx2, 0)
                                                        != null);
        check(!loadedAfterFill, "Server MUST NOT load unloaded chunks to answer fill requests");

        // Now pan to ungenerated chunk (120, 0): the server reports it as not generated without
        // creating any region file or loading/generating the chunk, and the client keeps that in
        // memory only, saving nothing for it.
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(ungenCx * 16 + 8, 8, 2.0);
                });
        context.waitFor(
                client ->
                        PocketClient.map().reportedNotGenerated("minecraft:overworld", ungenCx, 0),
                300);
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 3, 0);
                    check(
                            tile == null
                                    || tile.status(MapTile.localIndex(ungenCx, 0))
                                            == SurfaceData.STATUS_ABSENT,
                            "A chunk that is not generated must not be saved");
                });
        boolean ungenLoaded =
                game.getServer()
                        .computeOnServer(
                                server ->
                                        server.overworld().getChunkSource().getChunkNow(ungenCx, 0)
                                                != null);
        check(!ungenLoaded, "Ungenerated chunk must still not be loaded after map request");
        check(
                !Files.exists(ungenRegion),
                "Ungenerated region file must still not exist after map request");
    }

    /**
     * A chunk the server reported as not generated must be asked about again when the map is
     * reopened, and filled in once someone has generated it on the server.
     */
    private static void testRefreshNotGeneratedBecomesPresent(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int ngCx = 120;
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 3, 0);
                    check(
                            PocketClient.map().reportedNotGenerated("minecraft:overworld", ngCx, 0)
                                    && (tile == null
                                            || tile.status(MapTile.localIndex(ngCx, 0))
                                                    == SurfaceData.STATUS_ABSENT),
                            "Precondition: chunk (120,0) is known as not generated, unsaved");
                });
        // Generate the chunk on the server (as another player exploring would), then save it.
        game.getServer()
                .runOnServer(
                        server -> {
                            server.overworld().getChunk(ngCx, 0);
                            server.saveEverything(false, true, true);
                        });
        long checks =
                context.computeOnClient(
                        client -> {
                            MapScreen screen = (MapScreen) client.gui.screen();
                            screen.setViewImmediate(ngCx * 16 + 8, 8, 3.0);
                            return PocketClient.map().unseenChecks();
                        });
        waitForViewFilled(context, checks, 300);
        context.runOnClient(
                client -> {
                    // Reopening the map asks about it again.
                    PocketClient.map().forgetBackoffs();
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(ngCx * 16 + 8, 8, 3.0);
                });
        context.waitFor(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 3, 0);
                    return tile != null
                            && tile.status(MapTile.localIndex(ngCx, 0))
                                    == SurfaceData.STATUS_PRESENT;
                },
                300);
    }

    private static void testRefreshUnchangedStampFastAndChangedReplace(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int targetCx1 = 40;
        int targetCx2 = 41;

        // First zoom tightly onto (40,0) & (41,0) and wait until EVERY chunk in this small viewport
        // is already filled so no unseen chunks are requested during the measurement.
        long checks =
                context.computeOnClient(
                        client -> {
                            MapScreen screen = (MapScreen) client.gui.screen();
                            screen.setViewImmediate(targetCx1 * 16 + 16, 8, 3.0);
                            return PocketClient.map().unseenChecks();
                        });
        waitForViewFilled(context, checks, 200);
        // One check of this view first, so the client holds the stamps the server's region
        // headers carry and no request is still being answered when the log resets.
        int responses =
                context.computeOnClient(
                        client -> {
                            forgetCheckedChunks();
                            return TestProbe.responses.size();
                        });
        context.waitFor(
                client ->
                        TestProbe.responses.size() > responses
                                && PocketClient.map().inFlightCount() == 0,
                300);
        context.waitTicks(10);

        // Clear server caches (leaving chunks unloaded on disk), reset the logs, forget the
        // client's check times, and let the view settle over (40,0) & (41,0).
        game.getServer().runOnServer(server -> MapServerService.clearCaches());
        context.runOnClient(
                client -> {
                    forgetCheckedChunks();
                    TestProbe.responses.clear();
                    TestProbe.storageReads.set(0);
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(targetCx1 * 16 + 16, 8, 3.0);
                });
        // Wait for idle settle (> 0.5 s) + an answer.
        context.waitFor(client -> !TestProbe.responses.isEmpty(), 300);

        var answer = TestProbe.responses.getFirst();
        check(
                answer.unchangedBits().cardinality() >= 2,
                "Unchanged saved chunks must be answered unchanged: "
                        + answer.unchangedBits().cardinality());
        check(
                answer.changedCompressedBatch().length == 0,
                "No unchanged chunk should be sent again");
        long reads = TestProbe.storageReads.get();
        check(
                reads == 0,
                "Checks with matching disk stamps must NOT read chunk NBT from storage: reads="
                        + reads);
        check(
                game.getServer()
                                .computeOnServer(
                                        server ->
                                                server.overworld()
                                                        .getChunkSource()
                                                        .getChunkNow(targetCx1, 0))
                        == null,
                "Checks must not load unloaded chunks");

        // Now modify chunk (40, 0) on the server while the client is away (keeping (41, 0)
        // unchanged)!
        game.getServer()
                .runOnServer(
                        server -> {
                            ServerLevel level = server.overworld();
                            // Temporarily load (40,0) via setBlock to simulate another player
                            // editing it.
                            for (int x = targetCx1 * 16; x < targetCx1 * 16 + 16; x++) {
                                for (int z = 0; z < 16; z++) {
                                    level.setBlock(
                                            new BlockPos(x, 12, z),
                                            Blocks.EMERALD_BLOCK.defaultBlockState(),
                                            2);
                                }
                            }
                            server.saveEverything(false, true, true);
                        });
        // Forget the check times and let the view settle again so the chunks are checked.
        context.runOnClient(
                client -> {
                    forgetCheckedChunks();
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(targetCx1 * 16 + 16, 8, 2.0);
                });
        context.waitFor(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 1, 0);
                    return tile != null
                            && ((tile.colorAt(MapTile.localIndex(targetCx1, 0), 8, 8) & 0xFF) >> 2)
                                    == MapColor.EMERALD.id;
                },
                300);

        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 1, 0);
                    check(
                            ((tile.colorAt(MapTile.localIndex(targetCx2, 0), 8, 8) & 0xFF) >> 2)
                                    == MapColor.LAPIS.id,
                            "Unchanged sibling chunk (41,0) must stay untouched");
                });
    }

    private static void forgetCheckedChunks() {
        ((MapClientServiceAccessor) (Object) PocketClient.map()).pocketTest$checkedAt().clear();
    }

    private static void testWholeMapSync(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.setScreen(() -> null);
        String overworld = "minecraft:overworld";
        // In region r.2.2.mca: saved on the server, then forgotten by the client's map.
        int cx = 70;
        int cz = 70;
        game.getServer().runCommand("tp @a " + (cx * 16 + 8) + " 12 " + (cz * 16 + 8));
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);
        game.getServer()
                .runOnServer(
                        server -> {
                            ServerLevel level = server.overworld();
                            for (int x = cx * 16; x < cx * 16 + 16; x++) {
                                for (int z = cz * 16; z < cz * 16 + 16; z++) {
                                    level.setBlock(
                                            new BlockPos(x, 10, z),
                                            Blocks.EMERALD_BLOCK.defaultBlockState(),
                                            2);
                                }
                            }
                            server.saveEverything(false, true, true);
                        });
        game.getServer().runCommand("tp @a 8 10 8");
        game.getConnection().waitForClientboundPackets();
        boolean unloaded = false;
        for (int i = 0; i < 600 && !unloaded; i++) {
            unloaded =
                    game.getServer()
                            .computeOnServer(
                                    server ->
                                            server.overworld().getChunkSource().getChunkNow(cx, cz)
                                                    == null);
            if (!unloaded) context.waitTicks(2);
        }
        check(unloaded, "Test precondition: chunk (70,70) did not unload on the server");
        game.getServer()
                .runOnServer(
                        server -> {
                            server.saveEverything(false, true, true);
                            server.overworld().getChunkSource().chunkMap.synchronize(true).join();
                        });
        context.runOnClient(
                client -> {
                    MapClientService map = PocketClient.map();
                    map.flush();
                    try {
                        Files.deleteIfExists(map.store().tilePath(overworld, 2, 2));
                    } catch (Exception exception) {
                        throw new AssertionError(exception);
                    }
                    map.worldClosed();
                });
        context.waitFor(client -> PocketClient.map().ready(), 200);
        game.getServer()
                .runOnServer(
                        server -> {
                            for (var p : server.getPlayerList().getPlayers()) {
                                MapServerService.sendCapabilities(p);
                            }
                        });
        context.waitFor(client -> PocketClient.map().syncAvailable(), 100);

        // 1. With the map closed, a sync brings the forgotten chunk back from storage.
        PocketSettings hudSettings = PocketClient.settings();
        context.runOnClient(
                client -> {
                    hudSettings.minimapCorner.edit(PocketSettings.MINIMAP_TOP_RIGHT);
                    hudSettings.minimap.edit("true");
                });
        context.waitTicks(5);
        int[] beforeSync = new int[1];
        context.runOnClient(
                client -> {
                    beforeSync[0] = MinimapHud.progressTop(client);
                    check(
                            beforeSync[0]
                                    > BlockScanner.effectRowsBottom(client)
                                            + hudSettings.minimapSize.get().intValue(),
                            "Progress must start below the top-right minimap");
                    check(PocketClient.map().startSync(overworld), "A map sync must start");
                });
        context.waitFor(client -> PocketClient.map().sync().progress() > 0.0, 600);
        context.takeScreenshot("map-sync-hud");
        context.runOnClient(
                client ->
                        check(
                                MinimapHud.progressTop(client) == beforeSync[0],
                                "Starting sync must leave the minimap in place"));
        context.waitFor(client -> !PocketClient.map().sync().running(), 2400);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    check(
                            MinimapHud.progressTop(client) == beforeSync[0],
                            "Finishing sync must leave the minimap in place");
                    hudSettings.minimap.reset();
                    hudSettings.minimapCorner.reset();
                    MapSync sync = PocketClient.map().sync();
                    check(sync.phase() == MapSync.Phase.DONE, "The sync must finish");
                    check(sync.newChunks() >= 1, "The sync must bring back forgotten chunks");
                    check(
                            sync.failedChunks() == 0 && sync.failedRegions() == 0,
                            "Every saved chunk must be readable");
                });
        context.waitFor(
                client -> {
                    MapTileStore store = PocketClient.map().store();
                    store.requestTileAsync(overworld, 0, 2, 2);
                    MapTile tile = store.getLoadedTile(overworld, 2, 2);
                    return tile != null
                            && tile.status(MapTile.localIndex(cx, cz))
                                    == SurfaceData.STATUS_PRESENT;
                },
                200);
        context.runOnClient(
                client -> {
                    MapTile tile = PocketClient.map().store().getLoadedTile(overworld, 2, 2);
                    int idx = MapTile.localIndex(cx, cz);
                    check(
                            ((tile.colorAt(idx, 8, 8) & 0xFF) >> 2) == MapColor.EMERALD.id,
                            "The synced chunk must show its emerald roof");
                    check(tile.stamp(idx) != 0L, "Synced chunks must keep the server's stamp");
                });
        boolean loaded =
                game.getServer()
                        .computeOnServer(
                                server ->
                                        server.overworld().getChunkSource().getChunkNow(cx, cz)
                                                != null);
        check(!loaded, "The server must not load chunks to answer a sync");

        // 2. A second sync finds everything up to date and sends no surface again.
        context.runOnClient(client -> check(PocketClient.map().startSync(overworld), "Sync again"));
        context.waitFor(client -> !PocketClient.map().sync().running(), 2400);
        context.runOnClient(
                client -> {
                    MapSync sync = PocketClient.map().sync();
                    check(sync.phase() == MapSync.Phase.DONE, "The second sync must finish");
                    check(
                            sync.newChunks() == 0 && sync.updatedChunks() == 0,
                            "Nothing changed, so nothing must be sent again: "
                                    + sync.newChunks()
                                    + " new, "
                                    + sync.updatedChunks()
                                    + " updated");
                    check(sync.unchangedChunks() > 0, "Up-to-date chunks must be counted");
                });

        // 3. A fast sync is not held back by the player's rate limit: at one chunk a second, the
        // forgotten region syncs again within seconds, even while the open map waits on that limit
        // to fill a view far out in the unexplored world.
        MapServerConfig before = MapServerService.config().copy();
        try {
            MapServerConfig slow = before.copy();
            slow.mapFillChunksPerSecond = 1;
            game.getServer().runOnServer(server -> MapServerService.applyConfig(server, slow));
            context.runOnClient(
                    client -> {
                        MapClientService map = PocketClient.map();
                        PocketClient.settings().mapFastSync.edit("true");
                        map.flush();
                        try {
                            Files.deleteIfExists(map.store().tilePath(overworld, 2, 2));
                        } catch (Exception exception) {
                            throw new AssertionError(exception);
                        }
                        map.worldClosed();
                    });
            context.waitFor(client -> PocketClient.map().ready(), 200);
            game.getServer()
                    .runOnServer(
                            server -> {
                                for (var p : server.getPlayerList().getPlayers()) {
                                    MapServerService.sendCapabilities(p);
                                }
                            });
            context.waitFor(
                    client ->
                            PocketClient.map().syncAvailable()
                                    && PocketClient.map().fastSyncAllowed(),
                    100);
            context.runOnClient(client -> client.player.connection.sendCommand("pocket map"));
            context.waitForScreen(MapScreen.class);
            context.runOnClient(
                    client ->
                            ((MapScreen) client.gui.screen())
                                    .setViewImmediate(200_000, 200_000, 1.0));
            context.waitFor(client -> PocketClient.map().filling(), 100);
            context.runOnClient(
                    client -> {
                        check(PocketClient.map().startSync(overworld), "A fast sync must start");
                        check(PocketClient.map().syncingFast(), "The sync must go fast");
                    });
            // Ten seconds, where one chunk a second would take minutes.
            context.waitFor(client -> !PocketClient.map().sync().running(), 200);
            context.runOnClient(
                    client -> {
                        MapSync sync = PocketClient.map().sync();
                        check(sync.phase() == MapSync.Phase.DONE, "The fast sync must finish");
                        check(
                                sync.newChunks() >= 1,
                                "The fast sync must bring back forgotten chunks");
                        check(
                                PocketClient.map().filling(),
                                "The map must still be waiting to fill its view");
                    });
        } finally {
            context.setScreen(() -> null);
            context.runOnClient(client -> PocketClient.settings().mapFastSync.edit("false"));
            game.getServer().runOnServer(server -> MapServerService.applyConfig(server, before));
        }

        // 4. A server that turns sync off stops a sync instead of leaving it waiting.
        MapServerConfig original = MapServerService.config().copy();
        try {
            MapServerConfig noSync = original.copy();
            noSync.allowMapSync = false;
            game.getServer().runOnServer(server -> MapServerService.applyConfig(server, noSync));
            context.runOnClient(
                    client -> check(PocketClient.map().startSync(overworld), "Starts, then asks"));
            context.waitFor(client -> !PocketClient.map().sync().running(), 600);
            context.runOnClient(
                    client -> {
                        MapSync sync = PocketClient.map().sync();
                        check(sync.phase() == MapSync.Phase.FAILED, "A denied sync must fail");
                        check(
                                sync.failure() == MapSync.Failure.DISABLED,
                                "A denied sync must say sync is off: " + sync.failure());
                    });
        } finally {
            game.getServer().runOnServer(server -> MapServerService.applyConfig(server, original));
        }
        // 5. The map shows its sync tool next to the others, and stays open for the next tests.
        context.runOnClient(client -> client.player.connection.sendCommand("pocket map"));
        context.waitForScreen(MapScreen.class);
        context.waitTicks(5);
        context.takeScreenshot("map-sync-tool");
    }

    private static void testPermissionSettings(
            ClientGameTestContext context, TestSingleplayerContext game) {
        MapServerConfig original = MapServerService.config().copy();
        try {
            // 1. Disable both features.
            MapServerConfig disabled = original.copy();
            disabled.allowMapFill = false;
            disabled.allow3DView = false;
            game.getServer().runOnServer(server -> MapServerService.applyConfig(server, disabled));
            context.waitFor(
                    client -> {
                        var caps = PocketClient.map().serverCapabilities();
                        return caps != null && !caps.canFill() && !caps.can3D();
                    },
                    100);
            context.runOnClient(
                    client -> {
                        var caps = PocketClient.map().serverCapabilities();
                        check(
                                caps.deny3DReason() == MapPayloads.DENY_DISABLED,
                                "Disabled 3D must report DENY_DISABLED");
                    });

            // 2. Enable both with operators-only, and simulate a non-op player.
            MapServerConfig opsOnly = original.copy();
            opsOnly.allowMapFill = true;
            opsOnly.mapFillOperatorsOnly = true;
            opsOnly.allow3DView = true;
            opsOnly.view3DOperatorsOnly = true;
            game.getServer()
                    .runOnServer(
                            server -> {
                                TestProbe.hostIsOperator = false;
                                MapServerService.applyConfig(server, opsOnly);
                            });
            context.waitFor(
                    client -> {
                        var caps = PocketClient.map().serverCapabilities();
                        return caps != null
                                && !caps.can3D()
                                && caps.deny3DReason() == MapPayloads.DENY_OPS_ONLY;
                    },
                    100);
            context.runOnClient(
                    client ->
                            check(
                                    !PocketClient.map().serverCapabilities().canFill(),
                                    "Non-op must be denied operators-only features"));

            // 3. Re-grant operator status -> both become allowed again.
            game.getServer().runOnServer(server -> TestProbe.hostIsOperator = true);
            context.waitFor(
                    client -> {
                        var caps = PocketClient.map().serverCapabilities();
                        return caps != null && caps.canFill() && caps.can3D();
                    },
                    100);

            // 4. /pocketserver changes a setting in game: it applies at once and is saved.
            game.getServer().runCommand("pocketserver max3DAreaChunks 64");
            context.waitFor(
                    client -> {
                        var caps = PocketClient.map().serverCapabilities();
                        return caps != null && caps.max3DAreaChunks() == 64;
                    },
                    100);
            check(
                    MapServerConfig.load(Pocket.configDir().resolve("server.json"), message -> {})
                                    .max3DAreaChunks
                            == 64,
                    "/pocketserver must save what it changes");
            game.getServer().runCommand("pocketserver max3DAreaChunks " + original.max3DAreaChunks);
        } finally {
            game.getServer()
                    .runOnServer(
                            server -> {
                                TestProbe.hostIsOperator = true;
                                MapServerService.applyConfig(server, original);
                            });
            context.waitFor(
                    client -> {
                        var caps = PocketClient.map().serverCapabilities();
                        return caps != null && caps.canFill() && caps.can3D();
                    },
                    100);
        }
    }

    private static void test3DZoomLimitStreamingAndGpuPersistence(
            ClientGameTestContext context, TestSingleplayerContext game) {
        // Zoom way out so visible area > 256 chunks -> 3D toggle must be disabled!
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(8, 8, -3.0);
                });
        context.waitTicks(3);
        context.takeScreenshot("map-2d-zoomed-out");
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    check(
                            !screen.mode3DButtonActive(),
                            "3D button must be disabled when zoomed out beyond max3DAreaChunks");
                });

        // Zoom in near player so visible area <= 256 chunks -> 3D toggle becomes enabled!
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(8, 8, 2.5);
                });
        context.waitTicks(3);
        context.takeScreenshot("map-2d-zoomed-in");
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    check(
                            screen.mode3DButtonActive(),
                            "3D button must be enabled when zoomed in under max3DAreaChunks");
                    MapScreenAccess.setMode3D(screen, true);
                    check(screen.is3DMode(), "Must enter 3D mode when allowed");
                });
        // Mid-switch: the flat map pushes in as it fades and the 3D camera glides in.
        context.waitTicks(5);
        context.takeScreenshot("map-3d-transition");

        // Chunks the client has loaded are built locally (no server round trip).
        context.waitFor(
                client ->
                        PocketClient.map().voxelStream().meshesBuilt() > 0
                                && PocketClient.map().voxelStream().isSettled(),
                400);
        context.runOnClient(
                client -> {
                    var stream = PocketClient.map().voxelStream();
                    check(stream.localCaptures() > 0, "Loaded chunks must be captured locally");
                    check(
                            stream.hasMesh("minecraft:overworld", 0, 0),
                            "Chunk (0,0) must be drawn in 3D");
                });

        // A live block edit keeps the chunk drawn and rebuilds it in place (no hole/flicker).
        long meshesBeforeEdit =
                context.computeOnClient(client -> PocketClient.map().voxelStream().meshesBuilt());
        game.getServer().runCommand("setblock 6 20 6 minecraft:gold_block");
        game.getConnection().waitForClientboundPackets();
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                PocketClient.map()
                                        .voxelStream()
                                        .hasMesh("minecraft:overworld", 0, 0),
                                "A block edit must not remove the chunk from the 3D view"));
        context.waitFor(
                client ->
                        PocketClient.map().voxelStream().meshesBuilt() > meshesBeforeEdit
                                && PocketClient.map().voxelStream().isSettled(),
                200);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.map()
                                        .voxelStream()
                                        .hasMesh("minecraft:overworld", 0, 0),
                                "Edited chunk must stay drawn after its in-place rebuild"));

        // Server streaming: with local builds off, every visible chunk comes from the server.
        context.runOnClient(
                client -> {
                    TestProbe.noLocalBuilds = true;
                    PocketClient.map().voxelStream().clearAll();
                });
        // Wait for all visible 3D voxel chunks to finish streaming, meshing, and uploading to GPU!
        context.waitFor(
                client ->
                        PocketClient.map().voxelStream().chunksReceived() > 0
                                && PocketClient.map().voxelStream().meshesBuilt() > 0
                                && PocketClient.map().voxelStream().isSettled(),
                400);
        // Confirm one more quiet tick so no late follow-up batch is in flight.
        context.waitTicks(4);
        context.waitFor(client -> PocketClient.map().voxelStream().isSettled(), 200);
        context.takeScreenshot("map-3d-view");

        long meshesBeforeOrbit =
                context.computeOnClient(client -> PocketClient.map().voxelStream().meshesBuilt());
        // Orbit camera several times without changing chunk data -> meshes must NEVER rebuild!
        for (int i = 0; i < 6; i++) {
            context.runOnClient(
                    client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 0.35F, 0.05F));
            context.waitTick();
        }
        long meshesAfterOrbit =
                context.computeOnClient(client -> PocketClient.map().voxelStream().meshesBuilt());
        check(
                meshesAfterOrbit == meshesBeforeOrbit,
                "Orbiting the 3D camera must not rebuild GPU meshes: before="
                        + meshesBeforeOrbit
                        + " after="
                        + meshesAfterOrbit);

        // Verify 3D data is memory-only (no 3D files written to disk).
        boolean any3DFile =
                context.computeOnClient(
                        client -> {
                            Path dir = PocketClient.map().store().worldDirectory();
                            check(Files.isDirectory(dir), "The map must have a folder: " + dir);
                            // Files only: folders are named by hex hashes, which can hold "3d".
                            try (var walk = Files.walk(dir)) {
                                return walk.filter(Files::isRegularFile)
                                        .anyMatch(
                                                p ->
                                                        p.getFileName().toString().contains("3d")
                                                                || p.getFileName()
                                                                        .toString()
                                                                        .contains("voxel"));
                            } catch (IOException exception) {
                                throw new AssertionError(exception);
                            }
                        });
        check(!any3DFile, "3D voxel data must never be written to disk");
        TestProbe.noLocalBuilds = false;

        // Zoom out past the allowed 3D limit via scroll -> must automatically switch back to 2D!
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    for (int i = 0; i < 30 && screen.is3DMode(); i++) {
                        screen.mouseScrolled(screen.width * 0.5, screen.height * 0.5, 0.0, -2.0);
                    }
                    check(
                            !screen.is3DMode(),
                            "Zooming out past the allowed 3D chunk limit must switch back to 2D");
                });
    }

    private static void testTexturesWaypointsAndHeatmap(
            ClientGameTestContext context, TestSingleplayerContext game) {
        // A small varied scene: grass, a pond with a sand rim, leaves, bricks and flowers.
        var server = game.getServer();
        server.runCommand("fill 16 20 0 40 20 24 minecraft:grass_block");
        server.runCommand("fill 19 20 3 27 20 11 minecraft:sand");
        server.runCommand("fill 20 20 4 26 20 10 minecraft:water");
        server.runCommand("fill 30 21 2 35 22 7 minecraft:oak_leaves[persistent=true]");
        server.runCommand("fill 30 21 14 36 23 20 minecraft:stone_bricks");
        // A meadow: short grass with scattered flowers, a wheat field, a fence with torches.
        server.runCommand("fill 17 21 14 24 21 20 minecraft:short_grass");
        String[] flowers = {"poppy", "dandelion", "cornflower", "oxeye_daisy", "allium"};
        for (int i = 0; i < 14; i++) {
            server.runCommand(
                    "setblock "
                            + (17 + (i * 5) % 8)
                            + " 21 "
                            + (14 + (i * 3) % 7)
                            + " minecraft:"
                            + flowers[i % flowers.length]);
        }
        server.runCommand("fill 16 20 21 26 20 24 minecraft:farmland[moisture=7]");
        server.runCommand("fill 16 21 21 26 21 24 minecraft:wheat[age=7]");
        server.runCommand("fill 17 21 12 28 21 12 minecraft:oak_fence");
        server.runCommand("setblock 17 22 12 minecraft:torch");
        server.runCommand("setblock 28 22 12 minecraft:torch");
        server.runCommand("fill 37 20 0 40 20 24 minecraft:dirt_path");
        // See-through blocks over grass: glass, panes, iron bars, stained glass and petals.
        server.runCommand("fill 25 21 13 29 21 13 minecraft:glass");
        server.runCommand("fill 25 21 15 29 21 15 minecraft:glass_pane");
        server.runCommand("fill 25 21 16 29 21 16 minecraft:red_stained_glass_pane");
        server.runCommand("fill 25 21 17 29 21 17 minecraft:iron_bars");
        server.runCommand("fill 25 21 18 29 21 19 minecraft:pink_petals[flower_amount=4]");
        server.runCommand("fill 25 21 20 29 21 20 minecraft:blue_stained_glass");
        // A kelp pool south of the scene: kelp reaching the surface, shorter kelp and seagrass.
        server.runCommand("fill 16 15 25 23 20 31 minecraft:stone");
        server.runCommand("fill 17 16 26 22 16 30 minecraft:sand");
        server.runCommand("fill 17 17 26 22 20 30 minecraft:water");
        server.runCommand("fill 18 17 27 18 19 29 minecraft:kelp_plant");
        server.runCommand("fill 18 20 27 18 20 29 minecraft:kelp");
        server.runCommand("setblock 20 17 27 minecraft:kelp_plant");
        server.runCommand("setblock 20 18 27 minecraft:kelp");
        server.runCommand("fill 20 17 29 21 17 30 minecraft:seagrass");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.map().texturedColorizer() != null
                                    && PocketClient.map().detailColorizer() != null,
                            "Detailed block textures must be active by default");
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 0, 0);
                    check(tile != null, "Scene tile must be loaded");
                    int word = tile.blockAt(MapTile.localIndex(1, 0), 22 - 16, 6);
                    check(
                            SurfaceData.blockState(word)
                                    == Block.getId(Blocks.WATER.defaultBlockState()),
                            "The pond's surface block must be recorded as water");
                    // The pane at (25, 15) is in chunk (1, 0), column (9, 15).
                    int paneOff = tile.chunkDataOffset(MapTile.localIndex(1, 0));
                    int paneColumn = (15 << 4) | (25 & 15);
                    int paneState =
                            SurfaceData.blockState(tile.blockWordsCopy()[paneOff + paneColumn]);
                    check(
                            paneState != 0 && Block.stateById(paneState).is(Blocks.GLASS_PANE),
                            "A glass pane must be recorded as its column's surface");
                    int[] paneLayers = layers(tile, MapTile.localIndex(1, 0), paneColumn);
                    check(
                            paneLayers.length == 1
                                    && SurfaceData.layerDepth(paneLayers[0]) == 1
                                    && SurfaceData.layerState(paneLayers[0])
                                            == Block.getId(Blocks.GRASS_BLOCK.defaultBlockState()),
                            "The grass under a glass pane must be recorded under it");
                    MapScreen screen = (MapScreen) client.gui.screen();
                    if (screen.is3DMode()) MapScreenAccess.setMode3D(screen, false);
                    screen.setViewImmediate(28, 12, 0.5);
                });
        context.waitTicks(4);
        context.takeScreenshot("map-2d-textures");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(23, 15, 2.0));
        context.waitTicks(4);
        context.takeScreenshot("map-2d-textures-mid");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(22, 17, 4.0));
        context.waitTicks(4);
        context.takeScreenshot("map-2d-textures-closeup");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(27, 17, 4.5));
        context.waitTicks(4);
        context.takeScreenshot("map-2d-see-through-closeup");
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 0, 0);
                    // The kelp at (18, 28) reaches the surface over more kelp: chunk (1, 1).
                    int[] kelpLayers =
                            layers(tile, MapTile.localIndex(1, 1), ((28 & 15) << 4) + (18 & 15));
                    check(
                            kelpLayers.length >= 2
                                    && SurfaceData.isWaterPlant(
                                            SurfaceData.layerState(kelpLayers[0]))
                                    && SurfaceData.endsColumn(
                                            SurfaceData.layerState(
                                                    kelpLayers[kelpLayers.length - 1])),
                            "Kelp under the surface must be recorded over its seabed");
                    ((MapScreen) client.gui.screen()).setViewImmediate(19.5, 28, 4.5);
                });
        context.waitTicks(4);
        context.takeScreenshot("map-2d-kelp-closeup");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(19.5, 28, 2.5));
        context.waitTicks(4);
        context.takeScreenshot("map-2d-kelp");

        // Waypoints from the command: where you stand, and at a named position.
        context.runOnClient(
                client -> {
                    client.player.connection.sendCommand(
                            "pocket waypoint add 31 22 -7 Command base");
                    client.player.connection.sendCommand("pocket waypoint add");
                });
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    var store = PocketClient.waypoints();
                    Waypoint named =
                            store.all().stream()
                                    .filter(w -> w.name().equals("Command base"))
                                    .findFirst()
                                    .orElse(null);
                    check(
                            named != null
                                    && named.x() == 31
                                    && named.y() == 22
                                    && named.z() == -7
                                    && named.dimension().equals("minecraft:overworld"),
                            "/pocket waypoint add <x y z> <name> must add that waypoint");
                    BlockPos here = client.player.blockPosition();
                    Waypoint mine =
                            store.all().stream()
                                    .filter(
                                            w ->
                                                    w.x() == here.getX()
                                                            && w.y() == here.getY()
                                                            && w.z() == here.getZ()
                                                            && w.name().startsWith("Waypoint "))
                                    .findFirst()
                                    .orElse(null);
                    check(
                            mine != null,
                            "/pocket waypoint add must add one where the player stands");
                    store.remove(named.id());
                    store.remove(mine.id());
                });

        // Waypoints: add one, see it on the map, open its menu and the map context menu.
        context.runOnClient(
                client -> {
                    var store = PocketClient.waypoints();
                    check(store.ready(), "Waypoints must load with the world");
                    store.add(
                            Waypoint.create("Pond", "minecraft:overworld", 23, 21, 7, 0xFF5AB0F0));
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(26, 10, 2.0);
                });
        context.waitTicks(3);
        // The same waypoint in the 3D view: a pin standing on its spot.
        context.runOnClient(
                client -> MapScreenAccess.setMode3D((MapScreen) client.gui.screen(), true));
        context.waitFor(client -> PocketClient.map().voxelStream().isSettled(), 200);
        context.waitTicks(20);
        context.takeScreenshot("map-3d-waypoint");
        context.runOnClient(
                client -> MapScreenAccess.setMode3D((MapScreen) client.gui.screen(), false));
        context.waitTicks(20);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.openContextMenu(
                            screen, screen.width * 0.5 + 20, screen.height * 0.5 + 30);
                    check(screen.contextMenuOpen(), "Right-clicking the map must open its menu");
                });
        context.waitTicks(2);
        context.takeScreenshot("map-context-menu");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    check(
                            screen != null && !screen.contextMenuOpen(),
                            "Escape must close only the context menu");
                    // A waypoint shared in chat becomes a link that adds it.
                    var shared =
                            WaypointShare.decorate(
                                    Component.literal(
                                            "<Alex> meet at [name:\"Cave\", x:31, y:21, z:16, dim:minecraft:overworld] ok"));
                    var click = new AtomicReference<ClickEvent>();
                    shared.visit(
                            (style, text) -> {
                                if (style.getClickEvent() != null) click.set(style.getClickEvent());
                                return Optional.empty();
                            },
                            Style.EMPTY);
                    check(
                            click.get() instanceof ClickEvent.Custom,
                            "Shared waypoint must be clickable");
                    check(
                            shared.getString()
                                    .equals(
                                            "<Alex> meet at [\u2691 Cave \u00B7 31, 21, 16 \u00B7 Overworld] ok"),
                            "A shared waypoint must show as its chip: " + shared.getString());
                    check(
                            WaypointShare.handleClick(click.get()),
                            "Clicking must be handled locally");
                    check(
                            PocketClient.waypoints().all().stream()
                                    .anyMatch(w -> w.name().equals("Cave") && w.x() == 31),
                            "Clicking a shared waypoint must add it");
                });
        testWaypointMarkers(context);
        testWaypointKeyboard(context);

        // Heatmap of a scan for grass blocks around the scene.
        context.runOnClient(
                client -> {
                    var result =
                            PocketClient.scans()
                                    .start(
                                            client,
                                            Set.of(Blocks.GRASS_BLOCK, Blocks.POPPY),
                                            new BlockScanner.Bounds(0, 15, -8, 47, 25, 31));
                    check(result.accepted(), "Scan for the heatmap must start: " + result.status());
                });
        context.waitFor(client -> !PocketClient.scans().busy(), 600);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setHeatmap(screen, true);
                    screen.setViewImmediate(24, 12, 1.0);
                });
        context.waitTicks(4);
        context.takeScreenshot("map-heatmap");
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setHeatmap(screen, false);
                });

        // In game: the waypoint's label, and its beam once beams (off by default) are turned on.
        setToggle(context, "waypoints.beams", true);
        context.setScreen(() -> null);
        server.runCommand("tp @a 23 40 40 180 30");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);
        context.runOnClient(
                client -> {
                    var settings = PocketClient.settings();
                    check(
                            settings.waypointsInGame.get()
                                    && settings.waypointLabels.get()
                                    && settings.waypointBeams.get(),
                            "Waypoints must be drawn in game with labels and beams");
                    check(
                            PocketClient.waypoints()
                                    .inDimension(client.level.dimension().identifier().toString())
                                    .stream()
                                    .anyMatch(w -> w.name().equals("Pond") && w.visible()),
                            "The Pond waypoint must be shown in the player's dimension");
                });
        context.takeScreenshot("waypoint-in-game");
        // Aimed right at it: the tag shows in full beside the pin, the crosshair still on top.
        server.runCommand("tp @a 23.5 40 40.5 facing 23.5 22 7.5");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);
        context.takeScreenshot("waypoint-in-game-aimed");
        setToggle(context, "waypoints.beams", false);
        context.runOnClient(
                client -> {
                    GameTestSupport.deleteScans(client);
                    var store = PocketClient.waypoints();
                    store.all().forEach(w -> store.remove(w.id()));
                    MapScreen.open(client, null);
                    ((MapScreen) client.gui.screen()).setViewImmediate(8, 8, 2.5);
                });
        server.runCommand("tp @a 8 10 8 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(4);
    }

    /**
     * A gallery of blocks the 2D map sees through or around, photographed zoomed out and up close:
     * flowers and tall plants on bare grass (which must shade as flat ground), a greenhouse,
     * stained glass, built blocks, tree canopies, ice and slime, and a kelp sea.
     */
    private static void testSeeThroughGallery(
            ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("forceload add -64 6 -20 46");
        server.runCommand("tp @a -42 45 26 0 90");
        server.runCommand("fill -64 19 6 -20 19 46 minecraft:stone");
        server.runCommand("fill -64 20 6 -20 20 46 minecraft:grass_block");

        // Meadow (x -63..-54, z 8..17): flowers, tall flowers and petals on bare grass.
        String[] flowers = {"poppy", "dandelion", "cornflower", "allium", "azure_bluet"};
        for (int i = 0; i < 10; i++) {
            server.runCommand(
                    "setblock "
                            + (-63 + (i * 3) % 10)
                            + " 21 "
                            + (8 + (i * 7) % 4)
                            + " minecraft:"
                            + flowers[i % flowers.length]);
        }
        String[] tall = {"rose_bush", "sunflower", "lilac", "peony", "tall_grass"};
        for (int i = 0; i < tall.length; i++) {
            int x = -63 + i * 2;
            server.runCommand("setblock " + x + " 22 13 minecraft:" + tall[i] + "[half=upper]");
            server.runCommand("setblock " + x + " 21 13 minecraft:" + tall[i] + "[half=lower]");
            server.runCommand("setblock " + x + " 22 14 minecraft:" + tall[i] + "[half=upper]");
            server.runCommand("setblock " + x + " 21 14 minecraft:" + tall[i] + "[half=lower]");
        }
        for (int amount = 1; amount <= 4; amount++) {
            int x = -63 + (amount - 1) * 2;
            server.runCommand(
                    "fill "
                            + x
                            + " 21 16 "
                            + (x + 1)
                            + " 21 17 minecraft:pink_petals[flower_amount="
                            + amount
                            + "]");
        }
        server.runCommand("fill -55 21 16 -54 21 17 minecraft:wildflowers[flower_amount=4]");
        server.runCommand("fill -55 21 13 -54 21 14 minecraft:leaf_litter[segment_amount=4]");
        server.runCommand("setblock -56 21 10 minecraft:sugar_cane");
        server.runCommand("setblock -56 22 10 minecraft:sugar_cane");
        server.runCommand("setblock -56 23 10 minecraft:sugar_cane");

        // Greenhouse (x -51..-43, z 8..17): pane walls and a glass roof over flowers.
        server.runCommand("fill -51 21 8 -43 23 17 minecraft:glass_pane");
        server.runCommand("fill -50 21 9 -44 23 16 minecraft:air");
        server.runCommand("fill -51 24 8 -43 24 17 minecraft:glass");
        server.runCommand("fill -50 21 9 -44 21 16 minecraft:short_grass");
        server.runCommand("fill -49 21 11 -45 21 14 minecraft:poppy");
        server.runCommand("fill -48 21 12 -46 21 13 minecraft:dandelion");

        // Stained glass (x -40..-32, z 8..17): a checkered roof and colored pane windows.
        String[] dyes = {"red", "orange", "yellow", "lime", "light_blue", "blue", "purple"};
        for (int i = 0; i < dyes.length; i++) {
            server.runCommand(
                    "fill "
                            + (-40 + i)
                            + " 22 8 "
                            + (-40 + i)
                            + " 22 12 minecraft:"
                            + dyes[i]
                            + "_stained_glass");
            server.runCommand(
                    "fill "
                            + (-40 + i)
                            + " 21 15 "
                            + (-40 + i)
                            + " 21 16 minecraft:"
                            + dyes[i]
                            + "_stained_glass_pane");
        }
        server.runCommand("fill -40 20 8 -34 20 12 minecraft:sand");

        // Built blocks (x -29..-21, z 8..17): a fence pen, a wall, iron bars, chains, lights,
        // rails.
        server.runCommand("fill -29 21 8 -24 21 12 minecraft:oak_fence");
        server.runCommand("fill -28 21 9 -25 21 11 minecraft:air");
        server.runCommand("fill -22 21 8 -22 21 12 minecraft:cobblestone_wall");
        server.runCommand("fill -29 21 14 -24 21 14 minecraft:iron_bars");
        server.runCommand("fill -29 21 16 -27 21 16 minecraft:iron_chain");
        server.runCommand("setblock -25 21 16 minecraft:lantern");
        server.runCommand("setblock -24 21 16 minecraft:torch");
        server.runCommand("fill -29 21 17 -22 21 17 minecraft:rail");
        server.runCommand("fill -27 21 10 -26 21 10 minecraft:white_carpet");

        // Trees (x -63..-52, z 22..33): canopies over the ground, with a gap to see under them.
        server.runCommand("fill -63 21 22 -63 24 22 minecraft:oak_log");
        server.runCommand("fill -63 25 22 -59 25 26 minecraft:oak_leaves[persistent=true]");
        server.runCommand("fill -63 25 28 -59 25 32 minecraft:birch_leaves[persistent=true]");
        server.runCommand("fill -57 25 22 -53 25 26 minecraft:cherry_leaves[persistent=true]");
        server.runCommand("fill -57 21 22 -53 21 26 minecraft:pink_petals[flower_amount=4]");
        server.runCommand("fill -57 25 28 -53 26 32 minecraft:spruce_leaves[persistent=true]");

        // Ice and slime (x -48..-41, z 22..33): see-through blocks over sand.
        server.runCommand("fill -48 20 22 -41 20 33 minecraft:sand");
        server.runCommand("fill -48 21 22 -47 21 25 minecraft:ice");
        server.runCommand("fill -45 21 22 -44 21 25 minecraft:slime_block");
        server.runCommand("fill -42 21 22 -41 21 25 minecraft:honey_block");
        server.runCommand("fill -48 21 28 -47 21 31 minecraft:packed_ice");
        server.runCommand("fill -45 21 28 -44 21 31 minecraft:tinted_glass");
        server.runCommand("fill -42 21 28 -41 21 31 minecraft:glass");

        // A kelp sea (x -37..-22, z 22..37): kelp of every height, seagrass and sea pickles.
        server.runCommand("fill -37 12 22 -22 20 37 minecraft:stone");
        server.runCommand("fill -36 13 23 -23 13 36 minecraft:sand");
        server.runCommand("fill -36 14 23 -23 20 36 minecraft:water");
        for (int i = 0; i < 48; i++) {
            int x = -35 + i % 8;
            int z = 24 + i / 8;
            int top = 14 + Math.floorMod(x * 7 + z * 3, 7);
            if (top > 14) {
                server.runCommand(
                        "fill "
                                + x
                                + " 14 "
                                + z
                                + " "
                                + x
                                + " "
                                + (top - 1)
                                + " "
                                + z
                                + " minecraft:kelp_plant");
            }
            server.runCommand("setblock " + x + " " + top + " " + z + " minecraft:kelp");
        }
        server.runCommand("fill -29 14 30 -24 14 35 minecraft:seagrass replace minecraft:water");
        server.runCommand("setblock -27 14 25 minecraft:tall_seagrass[half=lower]");
        server.runCommand("setblock -27 15 25 minecraft:tall_seagrass[half=upper]");
        server.runCommand("setblock -25 14 25 minecraft:sea_pickle[pickles=4]");
        server.runCommand("setblock -24 14 26 minecraft:brain_coral_fan");
        server.runCommand("setblock -26 14 27 minecraft:tube_coral");
        server.runCommand("setblock -24 14 28 minecraft:oak_fence[waterlogged=true]");
        server.runCommand("setblock -26 14 29 minecraft:oak_slab[waterlogged=true]");

        // Up in the sky (x -63..-41, z 39..45): glass a hundred blocks over the ground, glass over
        // glass, stained glass over stained glass, and rails and redstone with glass over them.
        server.runCommand("fill -63 120 39 -60 120 45 minecraft:yellow_stained_glass");
        server.runCommand("fill -58 120 39 -55 120 45 minecraft:yellow_stained_glass");
        server.runCommand("fill -58 100 39 -55 100 45 minecraft:glass");
        server.runCommand("fill -53 120 39 -50 120 45 minecraft:lime_stained_glass");
        server.runCommand("fill -53 110 39 -50 110 45 minecraft:orange_stained_glass");
        server.runCommand("fill -48 21 40 -48 21 44 minecraft:rail");
        server.runCommand("fill -48 23 39 -46 23 45 minecraft:glass");
        server.runCommand("fill -44 22 39 -41 22 45 minecraft:orange_stained_glass");
        server.runCommand("fill -44 23 39 -41 23 45 minecraft:glass");
        server.runCommand("fill -43 24 40 -42 24 44 minecraft:redstone_wire");
        game.getConnection().waitForClientboundPackets();
        game.getConnection().waitForChunksRender();
        context.waitTicks(20);

        context.runOnClient(
                client -> {
                    if (!(client.gui.screen() instanceof MapScreen)) MapScreen.open(client, null);
                    MapScreen screen = (MapScreen) client.gui.screen();
                    if (screen.is3DMode()) MapScreenAccess.setMode3D(screen, false);
                    // Flowers on bare grass shade as the grass around them, not as raised ground.
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", -1, 0);
                    check(tile != null, "The gallery's tile must be loaded");
                    int off = tile.chunkDataOffset(MapTile.localIndex(-63 >> 4, 13 >> 4));
                    int bush = ((13 & 15) << 4) | (-63 & 15);
                    int[] bushLayers = layers(tile, MapTile.localIndex(-63 >> 4, 13 >> 4), bush);
                    check(
                            bushLayers.length == 1
                                    && SurfaceData.layerDepth(bushLayers[0]) == 2
                                    && SurfaceData.layerState(bushLayers[0])
                                            == Block.getId(Blocks.GRASS_BLOCK.defaultBlockState()),
                            "Under a rose bush must lie the grass two blocks under its top");
                    // Up in the sky, every layer is recorded, however far down.
                    int grass = Block.getId(Blocks.GRASS_BLOCK.defaultBlockState());
                    int skyChunk = MapTile.localIndex(-62 >> 4, 42 >> 4);
                    int[] high = layers(tile, skyChunk, ((42 & 15) << 4) | (-62 & 15));
                    check(
                            Arrays.equals(high, new int[] {SurfaceData.packLayer(100, grass)}),
                            "Glass must record the ground a hundred blocks under it: "
                                    + Arrays.toString(high));
                    int[] twice = layers(tile, skyChunk, ((42 & 15) << 4) | (-56 & 15));
                    check(
                            Arrays.equals(
                                    twice,
                                    new int[] {
                                        SurfaceData.packLayer(
                                                20, Block.getId(Blocks.GLASS.defaultBlockState())),
                                        SurfaceData.packLayer(100, grass)
                                    }),
                            "Glass over glass must record both: " + Arrays.toString(twice));
                    int[] rail =
                            layers(
                                    tile,
                                    MapTile.localIndex(-48 >> 4, 42 >> 4),
                                    ((42 & 15) << 4) | (-48 & 15));
                    check(
                            rail.length == 2
                                    && Block.stateById(SurfaceData.layerState(rail[0]))
                                            .is(Blocks.RAIL),
                            "The rail under glass must be recorded: " + Arrays.toString(rail));
                    screen.setViewImmediate(-42, 23, 1.6);
                });
        context.waitTicks(6);
        context.takeScreenshot("gallery-overview");
        double[][] views = {
            {-58.5, 13, 4.3},
            {-47, 13, 4.3},
            {-36, 13, 4.3},
            {-25.5, 13, 4.3},
            {-57.5, 27, 4.0},
            {-44.5, 27, 4.3},
            {-29.5, 30, 4.0},
            {-55, 42, 4.0},
            {-45, 42, 4.3}
        };
        String[] names = {
            "meadow",
            "greenhouse",
            "stained-glass",
            "built",
            "trees",
            "ice",
            "kelp",
            "sky",
            "sky-redstone"
        };
        for (int i = 0; i < views.length; i++) {
            double[] v = views[i];
            context.runOnClient(
                    client -> ((MapScreen) client.gui.screen()).setViewImmediate(v[0], v[1], v[2]));
            context.waitTicks(6);
            context.takeScreenshot("gallery-" + names[i] + "-closeup");
            context.runOnClient(
                    client -> ((MapScreen) client.gui.screen()).setViewImmediate(v[0], v[1], 2.6));
            context.waitTicks(6);
            context.takeScreenshot("gallery-" + names[i]);
        }
        server.runCommand("forceload remove -64 6 -20 46");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(8, 8, 2.5));
        server.runCommand("tp @a 8 10 8 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(4);
    }

    /**
     * A dark stone yard lit by torches, lanterns, glowstone, a campfire and a lava pool,
     * photographed by day and at night, zoomed out and up close. Light placed after the map
     * recorded the yard must reach it too.
     */
    private static void testLightByDayAndNight(
            ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("forceload add -64 50 -41 73");
        server.runCommand("tp @a -52 45 61 0 90");
        server.runCommand("fill -64 19 50 -41 19 73 minecraft:stone");
        server.runCommand("fill -64 20 50 -41 20 73 minecraft:stone_bricks");
        server.runCommand("fill -64 21 50 -41 30 73 minecraft:air");
        // Lights all but the north-west corner, which stays dark: a lava pool, a glowstone path,
        // torches, lanterns, a campfire and a sea lantern.
        server.runCommand("fill -61 20 64 -58 20 67 minecraft:lava");
        server.runCommand("fill -52 20 62 -52 20 71 minecraft:glowstone");
        server.runCommand("setblock -47 21 62 minecraft:torch");
        server.runCommand("setblock -47 21 68 minecraft:torch");
        server.runCommand("setblock -44 21 65 minecraft:lantern");
        server.runCommand("setblock -44 21 71 minecraft:lantern");
        server.runCommand("setblock -57 21 71 minecraft:campfire");
        server.runCommand("setblock -49 21 56 minecraft:sea_lantern");
        game.getConnection().waitForClientboundPackets();
        game.getConnection().waitForChunksRender();
        context.waitTicks(20);

        // Light that arrives after the yard was recorded reaches the map as well.
        server.runCommand("setblock -62 21 70 minecraft:jack_o_lantern");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map()
                                    .store()
                                    .getLoadedTile(
                                            "minecraft:overworld",
                                            MapTile.tileCoord(-63 >> 4),
                                            MapTile.tileCoord(50 >> 4));
                    check(tile != null, "The yard's tile must be loaded");
                    int off = tile.chunkDataOffset(MapTile.localIndex(-63 >> 4, 70 >> 4));
                    check(off >= 0, "The yard's chunk must be recorded");
                    // Beside the jack o'lantern, and far from any light.
                    int lit = tile.columnWordsCopy()[off + (((70 & 15) << 4) | (-63 & 15))];
                    int farOff = tile.chunkDataOffset(MapTile.localIndex(-64 >> 4, 50 >> 4));
                    int dark = tile.columnWordsCopy()[farOff + (((50 & 15) << 4) | (-64 & 15))];
                    check(
                            SurfaceData.columnLight(lit) == 14
                                    && SurfaceData.columnLight(dark) == 0,
                            "New light must reach the map: lit "
                                    + SurfaceData.columnLight(lit)
                                    + ", dark "
                                    + SurfaceData.columnLight(dark));
                    if (!(client.gui.screen() instanceof MapScreen)) MapScreen.open(client, null);
                    MapScreen screen = (MapScreen) client.gui.screen();
                    if (screen.is3DMode()) MapScreenAccess.setMode3D(screen, false);
                    MapScreenAccess.setTime(screen, PocketSettings.MAP_TIME_DAY);
                    screen.setViewImmediate(-52.5, 61.5, 2.6);
                });
        context.waitTicks(6);
        context.takeScreenshot("light-day");
        context.runOnClient(
                client ->
                        MapScreenAccess.setTime(
                                (MapScreen) client.gui.screen(), PocketSettings.MAP_TIME_NIGHT));
        context.waitTicks(6);
        context.takeScreenshot("light-night");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(-56, 62, 4.3));
        context.waitTicks(6);
        context.takeScreenshot("light-night-closeup");
        context.runOnClient(
                client ->
                        MapScreenAccess.setTime(
                                (MapScreen) client.gui.screen(), PocketSettings.MAP_TIME_DAY));
        context.waitTicks(6);
        context.takeScreenshot("light-day-closeup");

        // Following the world's time: day at noon, night at midnight, part of the way at dusk.
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setTime(screen, PocketSettings.MAP_TIME_WORLD);
                    screen.setViewImmediate(-52.5, 61.5, 2.6);
                    float noon = MapScreenAccess.darkness(screen);
                    check(noon == 0.0f, "Noon must be day on the map: " + noon);
                });
        float[] darkness = new float[2];
        String[][] times = {{"midnight", "light-world-midnight"}, {"12700", "light-world-dusk"}};
        for (int i = 0; i < times.length; i++) {
            int at = i;
            server.runCommand("time set " + times[i][0]);
            game.getConnection().waitForClientboundPackets();
            context.waitTicks(20);
            context.runOnClient(
                    client ->
                            darkness[at] =
                                    MapScreenAccess.darkness((MapScreen) client.gui.screen()));
            context.takeScreenshot(times[i][1]);
        }
        check(darkness[0] == 1.0f, "Midnight must be night on the map: " + darkness[0]);
        check(
                darkness[1] > 0.2f && darkness[1] < 0.8f,
                "Dusk must lie between day and night on the map: " + darkness[1]);
        server.runCommand("time set noon");
        game.getConnection().waitForClientboundPackets();

        server.runCommand("forceload remove -64 50 -41 73");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(8, 8, 2.5));
        server.runCommand("tp @a 8 10 8 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(4);
    }

    /**
     * On the 2D map every waypoint shows as its marker with its symbol; a name shows only near the
     * cursor.
     */
    private static void testWaypointMarkers(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var store = PocketClient.waypoints();
                    store.add(
                            Waypoint.create(
                                    "Base 2",
                                    "minecraft:overworld",
                                    34,
                                    21,
                                    2,
                                    Waypoint.PALETTE[0]));
                    store.add(
                            Waypoint.create(
                                    "Nether portal",
                                    "minecraft:overworld",
                                    17,
                                    21,
                                    17,
                                    Waypoint.PALETTE[4]));
                    ((MapScreen) client.gui.screen()).setViewImmediate(26, 10, 2.5);
                });
        // Over the tab bar, the cursor names no waypoint.
        context.getInput().setCursorPos(0, 0);
        context.waitTicks(3);
        context.takeScreenshot("map-2d-waypoints");
        double[] near =
                context.computeOnClient(
                        client -> {
                            MapScreen screen = (MapScreen) client.gui.screen();
                            Waypoint pond =
                                    PocketClient.waypoints().all().stream()
                                            .filter(w -> w.name().equals("Pond"))
                                            .findFirst()
                                            .orElseThrow();
                            check(pond.symbol().equals("P"), "Pond's marker must read P");
                            double[] pos = MapScreenAccess.waypointPos(screen, pond);
                            var window = client.getWindow();
                            // Beside the marker, not on it.
                            return new double[] {
                                (pos[0] + 11)
                                        * window.getScreenWidth()
                                        / window.getGuiScaledWidth(),
                                (pos[1] - 5)
                                        * window.getScreenHeight()
                                        / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(near[0], near[1]);
        context.waitTicks(3);
        context.takeScreenshot("map-2d-waypoint-name");
        // On the tile: its tag adds the distance and the position.
        double[] on =
                context.computeOnClient(
                        client -> {
                            MapScreen screen = (MapScreen) client.gui.screen();
                            Waypoint pond =
                                    PocketClient.waypoints().all().stream()
                                            .filter(w -> w.name().equals("Pond"))
                                            .findFirst()
                                            .orElseThrow();
                            double[] pos = MapScreenAccess.waypointPos(screen, pond);
                            var window = client.getWindow();
                            return new double[] {
                                pos[0] * window.getScreenWidth() / window.getGuiScaledWidth(),
                                pos[1] * window.getScreenHeight() / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(on[0], on[1]);
        context.waitTicks(3);
        context.takeScreenshot("map-2d-waypoint-details");
        context.getInput().setCursorPos(0, 0);
        context.runOnClient(
                client -> {
                    var store = PocketClient.waypoints();
                    store.all().stream()
                            .filter(
                                    w ->
                                            w.name().equals("Base 2")
                                                    || w.name().equals("Nether portal"))
                            .toList()
                            .forEach(w -> store.remove(w.id()));
                });
        context.waitTicks(2);
    }

    /**
     * The waypoint list and editor work from the keyboard: Tab reaches every row's switch and
     * actions, Enter presses the focused control (Cancel does not save), a bad hex color blocks
     * saving, and the palette swatches are buttons.
     */
    private static void testWaypointKeyboard(ClientGameTestContext context) {
        String first =
                context.computeOnClient(
                        client -> {
                            MapScreen map = (MapScreen) client.gui.screen();
                            client.gui.setScreen(new WaypointsScreen(map));
                            return nearestWaypoint(client).id();
                        });
        context.waitForScreen(WaypointsScreen.class);
        boolean wasVisible = waypoint(context, first).visible();
        tabTo(
                context,
                widget ->
                        widget instanceof AbstractWidget button
                                && button.getMessage().getString().endsWith("in game"),
                "the first row's switch");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTicks(1);
        check(
                waypoint(context, first).visible() != wasVisible,
                "Enter on a row's switch must toggle the waypoint in game");
        // Focus stays on the rebuilt row's switch, so Enter toggles it back.
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTicks(1);
        check(
                waypoint(context, first).visible() == wasVisible,
                "The switch must keep focus after its row is rebuilt");
        tabTo(context, widget -> message(widget).equals("Edit"), "the first row's Edit");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(WaypointEditScreen.class);

        // Typing changes the name; Enter on Cancel must discard it.
        String name = waypoint(context, first).name();
        context.getInput().typeChars("Changed");
        tabTo(context, widget -> message(widget).equals("Cancel"), "Cancel");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(WaypointsScreen.class);
        check(waypoint(context, first).name().equals(name), "Enter on Cancel must not save");

        tabTo(context, widget -> message(widget).equals("Edit"), "the first row's Edit");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(WaypointEditScreen.class);
        int color = waypoint(context, first).color();
        context.runOnClient(client -> topField(client.gui.screen(), "Color").setValue("ZZZ"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTicks(1);
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() instanceof WaypointEditScreen,
                                "An invalid hex color must block saving"));
        context.takeScreenshot("waypoint-edit-invalid-hex");

        // The palette swatches are buttons: pick one with the keyboard, then save from a field.
        int target =
                Arrays.stream(Waypoint.PALETTE)
                        .filter(value -> (value | 0xFF000000) != (color | 0xFF000000))
                        .findFirst()
                        .orElseThrow();
        String targetName = "Color: " + paletteName(target);
        tabTo(context, widget -> message(widget).equals(targetName), targetName);
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.runOnClient(
                client ->
                        check(
                                topField(client.gui.screen(), "Color")
                                        .getValue()
                                        .equals(String.format("%06X", target & 0xFFFFFF)),
                                "A swatch must fill in its hex color"));
        tabTo(context, widget -> widget instanceof EditBox, "a text field");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(WaypointsScreen.class);
        check(
                (waypoint(context, first).color() | 0xFF000000) == (target | 0xFF000000),
                "Enter in a field must save the chosen swatch");
        context.takeScreenshot("waypoint-list-keyboard");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(MapScreen.class);
    }

    private static Waypoint nearestWaypoint(Minecraft client) {
        return PocketClient.waypoints()
                .sorted(
                        client.level.dimension().identifier().toString(),
                        client.player.getX(),
                        client.player.getY(),
                        client.player.getZ())
                .getFirst();
    }

    private static Waypoint waypoint(ClientGameTestContext context, String id) {
        return context.computeOnClient(client -> PocketClient.waypoints().byId(id).orElseThrow());
    }

    private static String paletteName(int color) {
        String[] names = {"Red", "Blue", "Green", "Yellow", "Purple", "Teal", "Orange", "White"};
        int[] palette = Waypoint.PALETTE;
        for (int i = 0; i < palette.length; i++) if (palette[i] == color) return names[i];
        throw new AssertionError("Not a palette color");
    }

    private static String message(GuiEventListener widget) {
        return widget instanceof AbstractWidget button ? button.getMessage().getString() : "";
    }

    /** The innermost focused element, inside lists and their rows. */
    private static GuiEventListener focused(Screen screen) {
        GuiEventListener focused = screen.getFocused();
        while (focused instanceof ContainerEventHandler container && container.getFocused() != null)
            focused = container.getFocused();
        return focused;
    }

    /** Presses Tab until the focused element matches, as a keyboard user would. */
    private static void tabTo(
            ClientGameTestContext context, Predicate<GuiEventListener> target, String what) {
        for (int i = 0; i < 40; i++) {
            context.getInput().pressKey(GLFW.GLFW_KEY_TAB);
            if (context.computeOnClient(client -> target.test(focused(client.gui.screen()))))
                return;
        }
        throw new AssertionError("Tab never reached " + what);
    }

    /**
     * A scene of everything the 3D view draws like the game: flowing and falling water and lava,
     * see-through blocks (stained glass, panes, ice, slime, honey), leaves, block entities (chests,
     * shulker boxes, beds, signs, banners, skulls...) and the player's own model.
     */
    private static void test3DFaithfulScene(
            ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    if (screen.is3DMode()) MapScreenAccess.setMode3D(screen, false);
                });
        // A platform with a sunken pool, fed by a water tower; a lava tower beside it.
        server.runCommand("fill 46 40 -42 73 40 -14 minecraft:smooth_stone");
        // Down to solid ground of its own: a cave the world happens to have below would swallow
        // the pool's sand floor.
        server.runCommand("fill 46 37 -42 73 39 -14 minecraft:stone");
        server.runCommand("fill 55 40 -40 60 40 -35 minecraft:water");
        server.runCommand("fill 56 39 -39 59 39 -36 minecraft:sand");
        server.runCommand("fill 50 41 -40 52 44 -38 minecraft:stone_bricks");
        server.runCommand("setblock 51 45 -39 minecraft:water");
        server.runCommand("fill 64 41 -40 66 43 -38 minecraft:polished_blackstone");
        server.runCommand("setblock 65 44 -39 minecraft:lava");
        server.runCommand("setblock 57 40 -37 minecraft:oak_stairs[facing=east,waterlogged=true]");
        server.runCommand("setblock 59 40 -38 minecraft:oak_fence[waterlogged=true]");
        // See-through blocks: stained glass in two colors one behind the other, glass, panes.
        server.runCommand("fill 48 41 -31 54 44 -31 minecraft:red_stained_glass");
        server.runCommand("fill 50 41 -29 56 43 -29 minecraft:blue_stained_glass");
        server.runCommand("fill 58 41 -31 59 42 -30 minecraft:glass");
        server.runCommand("fill 48 41 -26 54 43 -26 minecraft:glass_pane[east=true,west=true]");
        server.runCommand(
                "fill 48 41 -24 54 43 -24"
                        + " minecraft:light_blue_stained_glass_pane[east=true,west=true]");
        server.runCommand("fill 61 41 -31 62 42 -30 minecraft:slime_block");
        server.runCommand("fill 64 41 -31 65 42 -30 minecraft:honey_block");
        server.runCommand("fill 67 41 -31 69 41 -29 minecraft:ice");
        // A small tree.
        server.runCommand("fill 67 41 -25 67 44 -25 minecraft:oak_log");
        server.runCommand("fill 65 44 -27 69 46 -23 minecraft:oak_leaves[persistent=true]");
        server.runCommand("fill 66 47 -26 68 47 -24 minecraft:oak_leaves[persistent=true]");
        // Beside the platform, a hill all of grass, whose steps only shading tells apart.
        server.runCommand("fill 76 40 -42 98 40 -18 minecraft:grass_block");
        int[] hillRadii = {10, 9, 8, 7, 7, 6, 5, 4, 3, 2, 1};
        for (int i = 0; i < hillRadii.length; i++) {
            int r = hillRadii[i];
            int y = 41 + i;
            int cut = r >= 4 ? 2 : 0;
            server.runCommand(
                    "fill %d %d %d %d %d %d minecraft:grass_block"
                            .formatted(87 - r, y, -30 - r + cut, 87 + r, y, -30 + r - cut));
            server.runCommand(
                    "fill %d %d %d %d %d %d minecraft:grass_block"
                            .formatted(87 - r + cut, y, -30 - r, 87 + r - cut, y, -30 + r));
        }
        // South of both, on one grass field: stone stairs rising east and north, a raised
        // platform of the same stone, and a pond whose sand and gravel floor lies 1 to 7 deep.
        server.runCommand("fill 46 30 -13 98 39 -2 minecraft:stone");
        server.runCommand("fill 46 40 -13 98 40 -2 minecraft:grass_block");
        for (int i = 0; i < 8; i++) {
            server.runCommand(
                    "fill %d 41 -12 %d %d -8 minecraft:stone".formatted(76 + i, 76 + i, 41 + i));
            server.runCommand(
                    "fill 88 41 %d 92 %d %d minecraft:stone".formatted(-3 - i, 41 + i, -3 - i));
        }
        server.runCommand("fill 46 41 -12 51 41 -8 minecraft:stone");
        server.runCommand("fill 47 42 -11 50 42 -9 minecraft:stone");
        server.runCommand("fill 54 33 -12 72 40 -3 minecraft:air");
        // The gravel and sand fall into any cave the world has below, so they rest on stone.
        server.runCommand("fill 54 29 -12 72 31 -3 minecraft:stone");
        server.runCommand("fill 54 32 -12 72 32 -3 minecraft:gravel");
        server.runCommand("fill 54 33 -12 59 35 -3 minecraft:sand");
        server.runCommand("fill 60 33 -12 63 33 -3 minecraft:sand");
        server.runCommand("fill 66 33 -9 69 38 -6 minecraft:sand");
        server.runCommand("fill 54 33 -12 72 39 -3 minecraft:water replace minecraft:air");
        // Kelp up to the surface, seagrass on the floor and a lily pad on the water.
        server.runCommand("fill 70 33 -11 71 38 -10 minecraft:kelp_plant");
        server.runCommand("fill 70 39 -11 71 39 -10 minecraft:kelp[age=25]");
        server.runCommand("fill 64 33 -5 66 33 -4 minecraft:seagrass");
        server.runCommand("setblock 61 40 -6 minecraft:lily_pad");
        // Extended pistons on slime, their bases on redstone, one pushing south and one north:
        // each arm reaches over the gap in its base, whichever side of it the base is.
        server.runCommand("fill 78 40 -6 79 40 -5 minecraft:slime_block");
        server.runCommand("setblock 78 40 -6 minecraft:redstone_block");
        server.runCommand("setblock 79 40 -5 minecraft:redstone_block");
        server.runCommand("setblock 78 41 -6 minecraft:piston[facing=south,extended=true]");
        server.runCommand("setblock 78 41 -5 minecraft:piston_head[facing=south]");
        server.runCommand("setblock 79 41 -5 minecraft:piston[facing=north,extended=true]");
        server.runCommand("setblock 79 41 -6 minecraft:piston_head[facing=north]");
        // The same pair with redstone on their bases instead: each arm lies under it.
        server.runCommand("fill 81 40 -6 82 40 -5 minecraft:slime_block");
        server.runCommand("setblock 81 41 -6 minecraft:piston[facing=south,extended=true]");
        server.runCommand("setblock 81 41 -5 minecraft:piston_head[facing=south]");
        server.runCommand("setblock 81 42 -6 minecraft:redstone_block");
        server.runCommand("setblock 82 41 -5 minecraft:piston[facing=north,extended=true]");
        server.runCommand("setblock 82 41 -6 minecraft:piston_head[facing=north]");
        server.runCommand("setblock 82 42 -5 minecraft:redstone_block");
        // The first pair again with torches on their bases: they cover neither arm.
        server.runCommand("fill 84 40 -6 85 40 -5 minecraft:slime_block");
        server.runCommand("setblock 84 40 -6 minecraft:redstone_block");
        server.runCommand("setblock 85 40 -5 minecraft:redstone_block");
        server.runCommand("setblock 84 41 -6 minecraft:piston[facing=south,extended=true]");
        server.runCommand("setblock 84 41 -5 minecraft:piston_head[facing=south]");
        server.runCommand("setblock 85 41 -5 minecraft:piston[facing=north,extended=true]");
        server.runCommand("setblock 85 41 -6 minecraft:piston_head[facing=north]");
        server.runCommand("setblock 84 42 -6 minecraft:torch");
        server.runCommand("setblock 85 42 -5 minecraft:torch");
        // Block entities (skulls face the camera: their rotation points where they look).
        server.runCommand("setblock 48 41 -19 minecraft:chest[facing=south]");
        server.runCommand("setblock 50 41 -19 minecraft:chest[facing=south,type=right]");
        server.runCommand("setblock 51 41 -19 minecraft:chest[facing=south,type=left]");
        server.runCommand("setblock 53 41 -19 minecraft:trapped_chest[facing=south]");
        server.runCommand("setblock 55 41 -19 minecraft:ender_chest[facing=south]");
        server.runCommand("setblock 57 41 -19 minecraft:copper_chest[facing=south]");
        server.runCommand("setblock 59 41 -19 minecraft:purple_shulker_box");
        server.runCommand("setblock 61 41 -19 minecraft:shulker_box[facing=south]");
        server.runCommand("setblock 63 41 -20 minecraft:red_bed[facing=south,part=foot]");
        server.runCommand("setblock 63 41 -19 minecraft:red_bed[facing=south,part=head]");
        server.runCommand("setblock 65 41 -19 minecraft:oak_sign[rotation=0]");
        server.runCommand("setblock 67 41 -19 minecraft:red_banner[rotation=0]");
        server.runCommand("setblock 69 41 -19 minecraft:skeleton_skull[rotation=8]");
        server.runCommand("setblock 71 41 -19 minecraft:decorated_pot");
        server.runCommand("setblock 48 41 -16 minecraft:bell[attachment=floor,facing=south]");
        server.runCommand("setblock 50 41 -16 minecraft:enchanting_table");
        server.runCommand("setblock 52 41 -16 minecraft:creeper_head[rotation=8]");
        server.runCommand("setblock 54 41 -16 minecraft:stone_bricks");
        server.runCommand("setblock 54 41 -15 minecraft:oak_wall_sign[facing=south]");
        server.runCommand("setblock 56 42 -16 minecraft:stone_bricks");
        server.runCommand("setblock 56 41 -16 minecraft:oak_hanging_sign[rotation=0]");
        server.runCommand("fill 58 41 -17 62 41 -15 minecraft:red_carpet");
        server.runCommand("fill 64 41 -17 66 41 -15 minecraft:snow[layers=3]");
        server.runCommand("fill 68 41 -17 72 41 -15 minecraft:short_grass");
        server.runCommand("setblock 69 41 -16 minecraft:poppy");
        server.runCommand("setblock 71 41 -16 minecraft:dandelion");
        // Stand on the platform, facing the scene, to be drawn with the real player model.
        server.runCommand("tp @a 60 41 -22 200 0");
        game.getConnection().waitForClientboundPackets();
        // Let water run off the tower and lava spread.
        waitForFluidsSettled(context, game);
        game.getConnection().waitForClientboundPackets();

        // In 2D, steps of the same block read by their shading, and the pond shows its floor.
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 0, -1);
                    check(tile != null, "The pond's tile must be loaded");
                    int off = tile.chunkDataOffset(MapTile.localIndex(56 >> 4, -6 >> 4));
                    check(off >= 0, "The pond's chunk must be recorded");
                    int[] pond =
                            layers(
                                    tile,
                                    MapTile.localIndex(56 >> 4, -6 >> 4),
                                    ((-6 & 15) << 4) | (56 & 15));
                    check(
                            pond.length == 1
                                    && SurfaceData.layerDepth(pond[0]) == 4
                                    && SurfaceData.layerState(pond[0])
                                            == Block.getId(Blocks.SAND.defaultBlockState()),
                            "The pond must record the sand 4 blocks under its surface, not "
                                    + Arrays.toString(pond));
                    // Kelp reaching the surface is drawn as a plant just under the water: green,
                    // tinted by the water (a plant on grass would have far less blue).
                    int color = drawnColor(tile, 70, -10);
                    int r = (color >>> 16) & 0xFF;
                    int g = (color >>> 8) & 0xFF;
                    int b = color & 0xFF;
                    check(
                            g > r && b > r && g + 10 > b,
                            "Kelp at the surface must look like kelp under water, not "
                                    + Integer.toHexString(color));
                    // A lily pad is shaded at the water it floats on, not at the pond's floor:
                    // shaded at the floor, it reads as a pit and draws almost black.
                    short[] padSurface = new short[SurfaceData.WINDOW_CELLS];
                    tile.reliefWindows(
                            MapTile.localIndex(61 >> 4, -6 >> 4),
                            null,
                            padSurface,
                            new short[SurfaceData.WINDOW_CELLS]);
                    int padCell = ((-6 & 15) + 1) * SurfaceData.WINDOW + (61 & 15) + 1;
                    check(
                            padSurface[padCell] == padSurface[padCell - 1]
                                    && padSurface[padCell] == padSurface[padCell + 1],
                            "A lily pad must be shaded at the water around it, not at "
                                    + padSurface[padCell]
                                    + " next to "
                                    + padSurface[padCell - 1]);
                    int pad = drawnColor(tile, 61, -6);
                    check(
                            ((pad >>> 8) & 0xFF) > 45,
                            "A lily pad must be drawn green, not " + Integer.toHexString(pad));
                    checkOlderFrozenRiver();
                    checkTallGlassTower();
                    ((MapScreen) client.gui.screen()).setViewImmediate(72, -22, 2.5);
                });
        context.waitTicks(6);
        context.takeScreenshot("map-2d-relief");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(80, -8, 3.9));
        context.waitTicks(6);
        context.takeScreenshot("map-2d-relief-closeup");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(81.5, -5.5, 4.0));
        context.waitTicks(6);
        context.takeScreenshot("map-2d-pistons");
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(72, -22, -2.0));
        context.waitTicks(6);
        context.takeScreenshot("map-2d-relief-far");
        testZoomedOutShowsChangesAtOnce(context, game);

        context.runOnClient(
                client -> {
                    var stream = PocketClient.map().voxelStream();
                    stream.clearAll();
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(60, -28, 2.6);
                    MapScreenAccess.setMode3D(screen, true);
                    check(screen.is3DMode(), "The scene must open in 3D");
                });
        waitFor3DSettled(context);
        context.runOnClient(
                client -> {
                    var stream = PocketClient.map().voxelStream();
                    String dim = "minecraft:overworld";
                    // Flowing water keeps its level in the voxels.
                    boolean flowing = false;
                    for (int x = 46; x < 56 && !flowing; x++) {
                        for (int z = -42; z < -34 && !flowing; z++) {
                            int id = stream.stateAt(dim, x, 41, z);
                            var state = Block.stateById(id);
                            flowing =
                                    id > 0
                                            && state.getBlock() == Blocks.WATER
                                            && state.getValue(
                                                            net.minecraft.world.level.block
                                                                    .LiquidBlock.LEVEL)
                                                    > 0;
                        }
                    }
                    check(flowing, "Flowing water must keep its level in the 3D voxels");
                    int[] batches = stream.meshBatches(dim, 3, -3);
                    boolean translucent = false;
                    for (int b = 0; b < batches.length; b += 2) {
                        translucent |=
                                VoxelMeshBuilder.batchLayer(batches[b])
                                        == VoxelMeshBuilder.LAYER_TRANSLUCENT;
                    }
                    check(translucent, "Water and stained glass must draw translucent");
                    BlockAppearance look = PocketClient.map().appearance();
                    for (var block :
                            new Block[] {
                                Blocks.CHEST,
                                Blocks.TRAPPED_CHEST,
                                Blocks.ENDER_CHEST,
                                Blocks.COPPER_CHEST.weathering().unaffected(),
                                Blocks.SHULKER_BOX,
                                Blocks.BANNER.pick(DyeColor.RED),
                                Blocks.SKELETON_SKULL,
                                Blocks.DECORATED_POT
                            }) {
                        int id = Block.getId(block.defaultBlockState());
                        look.prepare(id);
                        boolean model = false;
                        for (var quad : look.quads(id)) {
                            model |= quad.texture() != MapTextures.BLOCKS;
                        }
                        check(model, block + " must draw its block entity model in 3D");
                    }
                });
        context.takeScreenshot("map-3d-scene");
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 2.4F, -0.35F));
        context.waitTicks(3);
        context.takeScreenshot("map-3d-scene-low");
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), -1.4F, 0.5F));
        context.waitTicks(3);
        context.takeScreenshot("map-3d-scene-high");

        // Pan drags move across the screen: looking across the scene, up and down moves the view
        // up and down instead of along the ground; sideways keeps the height.
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.orbit(screen, 0.0F, -0.6F);
                    double[] start = MapScreenAccess.pan3D(screen, 0, 0);
                    double[] raised = MapScreenAccess.pan3D(screen, 0, 40);
                    check(
                            raised[1] > start[1] + 1.0,
                            "Dragging down must raise the 3D view, not only slide it");
                    double[] aside = MapScreenAccess.pan3D(screen, 40, 0);
                    check(
                            Math.abs(aside[1] - raised[1]) < 1e-6
                                    && Math.hypot(aside[0] - raised[0], aside[2] - raised[2]) > 1.0,
                            "Dragging sideways must move the 3D view sideways at its height");
                });

        // Close-ups of the fluids and of the block entities.
        reopen3D(context, 58, -37, 3.6);
        context.takeScreenshot("map-3d-fluids");
        reopen3D(context, 60, -18, 3.8);
        context.takeScreenshot("map-3d-block-entities");
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 3.14159F, 0.0F));
        context.waitTicks(3);
        context.takeScreenshot("map-3d-block-entities-back");

        // Opaque leaves follow the game's leaves option.
        reopen3D(context, 62, -27, 3.4);
        context.takeScreenshot("map-3d-leaves");
        context.runOnClient(client -> client.options.cutoutLeaves().set(false));
        context.waitTicks(3);
        waitFor3DSettled(context);
        context.takeScreenshot("map-3d-leaves-opaque");
        context.runOnClient(client -> client.options.cutoutLeaves().set(true));
        context.waitTicks(3);
        waitFor3DSettled(context);

        // Flat classic colors still draw the scene.
        setToggle(context, "map.textures3d", false);
        context.waitTicks(3);
        waitFor3DSettled(context);
        context.takeScreenshot("map-3d-scene-classic");
        setToggle(context, "map.textures3d", true);
        context.waitTicks(3);
        waitFor3DSettled(context);

        // The grass hill: ambient occlusion shades the foot of every step.
        reopen3D(context, 87, -30, 3.0);
        context.takeScreenshot("map-3d-hill");
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 0.0F, 0.6F));
        context.waitTicks(3);
        context.takeScreenshot("map-3d-hill-above");
        // The switch between 2D and 3D, held at points along the way: the 3D view fades in as an
        // exact overlay of the flat map, then rises out of it and tilts into its orbit.
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 0.6F, -0.6F));
        for (int percent : new int[] {15, 35, 55, 80}) {
            context.runOnClient(
                    client ->
                            MapScreenAccess.holdTransition(
                                    (MapScreen) client.gui.screen(), percent / 100.0));
            context.waitTicks(3);
            context.takeScreenshot("map-3d-switch-" + percent);
        }
        context.runOnClient(
                client ->
                        MapScreenAccess.holdTransition(
                                (MapScreen) client.gui.screen(), Double.NaN));
        // Mid-switch back to 2D.
        context.runOnClient(
                client -> MapScreenAccess.setMode3D((MapScreen) client.gui.screen(), false));
        context.waitTicks(8);
        context.takeScreenshot("map-3d-leave-transition");

        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setMode3D(screen, false);
                    screen.setViewImmediate(8, 8, 2.5);
                });
        server.runCommand("tp @a 8 10 8 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(4);
    }

    /**
     * Water and stained glass blend back to front from every side, also from below and across
     * chunks: up in the sky, a glass tube full of water beside sheets of water held in glass, and
     * two red sheets of stained glass under two blue ones. From below the red ones are in front, so
     * they must be drawn over the blue ones; from above, the blue ones.
     */
    private static void test3DSeeThroughFromEverySide(
            ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        server.runCommand("forceload add 96 16 111 47");
        for (int y : new int[] {149, 151}) {
            server.runCommand(
                    "fill 98 %d 18 104 %d 24 minecraft:red_stained_glass".formatted(y, y));
            server.runCommand(
                    "fill 98 %d 18 104 %d 24 minecraft:blue_stained_glass".formatted(y + 4, y + 4));
        }
        server.runCommand("fill 106 146 22 108 162 24 minecraft:glass hollow");
        server.runCommand("fill 107 147 23 107 161 23 minecraft:water");
        for (int y : new int[] {148, 153, 158}) {
            server.runCommand("fill 96 %d 26 110 %d 34 minecraft:glass hollow".formatted(y, y + 2));
            server.runCommand("fill 97 %d 27 109 %d 33 minecraft:water".formatted(y + 1, y + 1));
        }
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(10);

        reopen3D(context, 101.5, 21.5, 3.6);
        context.runOnClient(
                client -> MapScreenAccess.setFocusY((MapScreen) client.gui.screen(), 152.5));
        context.waitTicks(4);
        waitFor3DSettled(context);
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 0.4F, -3.0F));
        context.waitTicks(3);
        int[] below = colorAt3D(context, "map-3d-see-through-below", 101.5, 152.5, 21.5);
        check(
                below[0] > below[2] + 10,
                "From below, the red glass in front must be drawn over the blue glass behind it,"
                        + " not "
                        + Arrays.toString(below));
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 0.0F, 6.0F));
        context.waitTicks(3);
        int[] above = colorAt3D(context, "map-3d-see-through-above", 101.5, 152.5, 21.5);
        check(
                above[2] > above[0] + 10,
                "From above, the blue glass in front must be drawn over the red glass behind it,"
                        + " not "
                        + Arrays.toString(above));

        // The tube and the sheets of water, from the side, from below and around.
        reopen3D(context, 103, 28, 3.4);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setFocusY(screen, 154);
                    MapScreenAccess.orbit(screen, 0.7F, -0.75F);
                });
        context.waitTicks(4);
        waitFor3DSettled(context);
        context.takeScreenshot("map-3d-water-in-glass-side");
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 2.2F, -0.5F));
        context.waitTicks(3);
        context.takeScreenshot("map-3d-water-in-glass-below");
        context.runOnClient(
                client -> MapScreenAccess.orbit((MapScreen) client.gui.screen(), 2.0F, 1.6F));
        context.waitTicks(3);
        context.takeScreenshot("map-3d-water-in-glass-above");

        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setMode3D(screen, false);
                    screen.setViewImmediate(8, 8, 2.5);
                });
        server.runCommand("forceload remove 96 16 111 47");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(4);
    }

    /** Takes a screenshot and returns the RGB drawn where a world point shows in the 3D view. */
    private static int[] colorAt3D(
            ClientGameTestContext context, String name, double x, double y, double z) {
        double[] at =
                context.computeOnClient(
                        client -> {
                            double[] pos =
                                    MapScreenAccess.screenPos(
                                            (MapScreen) client.gui.screen(), x, y, z);
                            check(pos != null, "The point must be in front of the 3D camera");
                            double scale = client.getWindow().getGuiScale();
                            return new double[] {pos[0] * scale, pos[1] * scale};
                        });
        Path shot = context.takeScreenshot(name);
        try {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(shot.toFile());
            int rgb = image.getRGB((int) at[0], (int) at[1]);
            return new int[] {(rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF};
        } catch (java.io.IOException exception) {
            throw new AssertionError("Could not read the screenshot", exception);
        }
    }

    /**
     * Waits until the blocks on the scene's platform stop changing: water runs off the tower in a
     * few seconds, lava spreads one block every 30 ticks.
     */
    private static void waitForFluidsSettled(
            ClientGameTestContext context, TestSingleplayerContext game) {
        int last = 0;
        int stableTicks = 0;
        for (int waited = 0; waited < 1200 && stableTicks < 40; waited += 5) {
            int hash = game.getServer().computeOnServer(server -> platformHash(server.overworld()));
            stableTicks = hash == last ? stableTicks + 5 : 0;
            last = hash;
            context.waitTicks(5);
        }
        check(stableTicks >= 40, "Water and lava on the 3D scene's platform did not settle");
    }

    /**
     * Zoomed out, the map shows a downsampled level; a change (an area just explored, filled in or
     * built) shows there at once, not only once that level is rebuilt.
     */
    private static void testZoomedOutShowsChangesAtOnce(
            ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        String dim = "minecraft:overworld";
        // Viewed zoomed out (level 1) until the levels are up to date.
        context.runOnClient(
                client -> ((MapScreen) client.gui.screen()).setViewImmediate(126, -44, -3.0));
        context.waitFor(client -> !PocketClient.map().store().hasPendingLodWork(), 600);
        context.waitTicks(10);
        server.runCommand("fill 110 49 -60 141 49 -29 minecraft:red_wool");
        game.getConnection().waitForClientboundPackets();
        int redId = MapColor.COLOR_RED.id;
        context.waitFor(
                client -> {
                    MapTile tile = PocketClient.map().store().getLoadedTile(dim, 0, -1);
                    return tile != null
                            && ((tile.colorAt(
                                                            MapTile.localIndex(126 >> 4, -44 >> 4),
                                                            126 & 15,
                                                            -44 & 15)
                                                    & 0xFF)
                                            >> 2)
                                    == redId;
                },
                100);
        double[] at =
                context.computeOnClient(
                        client -> {
                            double[] pos =
                                    MapScreenAccess.screenPos(
                                            (MapScreen) client.gui.screen(), 126.5, -43.5);
                            double scale = client.getWindow().getGuiScale();
                            return new double[] {pos[0] * scale, pos[1] * scale};
                        });
        context.waitTicks(2);
        Path shot = context.takeScreenshot("map-2d-zoomed-out-change");
        try {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(shot.toFile());
            int rgb = image.getRGB((int) at[0], (int) at[1]);
            int r = (rgb >> 16) & 0xFF;
            int g = (rgb >> 8) & 0xFF;
            int b = rgb & 0xFF;
            check(
                    r > g + 40 && r > b + 40,
                    "A change must show zoomed out at once, but the map there is "
                            + Integer.toHexString(rgb & 0xFFFFFF));
        } catch (java.io.IOException exception) {
            throw new AssertionError("Could not read the screenshot", exception);
        }
        server.runCommand("fill 110 49 -60 141 49 -29 minecraft:air");
        game.getConnection().waitForClientboundPackets();
    }

    private static int platformHash(ServerLevel level) {
        int hash = 1;
        for (BlockPos pos : BlockPos.betweenClosed(46, 40, -42, 73, 47, -14)) {
            hash = 31 * hash + Block.getId(level.getBlockState(pos));
        }
        return hash;
    }

    private static void reopen3D(ClientGameTestContext context, double x, double z, double zoom) {
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setMode3D(screen, false);
                    screen.setViewImmediate(x, z, zoom);
                });
        context.waitTicks(30);
        context.runOnClient(
                client -> MapScreenAccess.setMode3D((MapScreen) client.gui.screen(), true));
        waitFor3DSettled(context);
    }

    /**
     * Waits until the map has checked the view set after {@code checksBefore} and found nothing on
     * screen left to fill, rather than for a quiet moment that could come before any fill starts.
     */
    private static void waitForViewFilled(
            ClientGameTestContext context, long checksBefore, int timeoutTicks) {
        context.waitFor(
                client ->
                        PocketClient.map().unseenChecks() > checksBefore
                                && PocketClient.map().unseenInView() == 0
                                && !PocketClient.map().filling(),
                timeoutTicks);
    }

    private static void waitFor3DSettled(ClientGameTestContext context) {
        context.waitTicks(4);
        context.waitFor(
                client ->
                        PocketClient.map().voxelStream().meshesBuilt() > 0
                                && PocketClient.map().voxelStream().isSettled(),
                600);
        // Let the camera finish tilting in.
        context.waitTicks(40);
        context.waitFor(client -> PocketClient.map().voxelStream().isSettled(), 600);
    }

    private static void testVanillaServer2DFallback(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> {
                    TestProbe.vanillaServer = true;
                    MapScreen screen = (MapScreen) client.gui.screen();
                    screen.setViewImmediate(8, 8, 2.5);
                });
        context.waitTicks(4);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    check(
                            !screen.mode3DButtonActive() && !screen.is3DMode(),
                            "Vanilla server (no mod) must disable 3D mode");
                    // Panning & rendering in 2D must continue cleanly.
                    screen.panByBlocks(16, 16);
                });
        // Live block edits must still record locally in 2D without server mod!
        game.getServer().runCommand("setblock 4 11 4 minecraft:emerald_block");
        game.getConnection().waitForClientboundPackets();
        context.waitTicks(6);
        context.runOnClient(
                client -> {
                    MapTile tile =
                            PocketClient.map().store().getLoadedTile("minecraft:overworld", 0, 0);
                    check(
                            tile != null
                                    && ((tile.colorAt(MapTile.localIndex(0, 0), 4, 4) & 0xFF) >> 2)
                                            == MapColor.EMERALD.id,
                            "2D client recording must keep working on vanilla servers");
                    TestProbe.vanillaServer = false;
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(client.gui.screen() == null, "Pressing Escape must close MapScreen"));

        // Opened as a tab of the menu, Escape still goes back to the game, not to the settings.
        context.runOnClient(client -> client.gui.setScreen(PocketClient.settingsHub()));
        context.waitTicks(2);
        context.runOnClient(client -> MapScreen.open(client, PocketClient.settingsHub()));
        context.waitTicks(2);
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() == null,
                                "Escape on the map tab must return to the game"));
    }

    /**
     * The Nether's map shows its top by default (the bedrock roof and what is built on it) and,
     * with the caverns setting on, the caverns under it, in 2D and 3D. A map the menu shows again
     * later opens in the dimension the player is in now.
     */
    private static void testNetherRoofAndCaverns(
            ClientGameTestContext context, TestSingleplayerContext game) {
        var server = game.getServer();
        String nether = "minecraft:the_nether";
        String caves = MapTileStore.cavesKey(nether);
        // The menu's map is left through the waypoint list, as its teleport button does.
        context.runOnClient(client -> PocketClient.settingsHub().reopen(null));
        context.waitForScreen(MapScreen.class);
        context.runOnClient(
                client ->
                        client.gui.setScreen(new WaypointsScreen((MapScreen) client.gui.screen())));
        context.waitForScreen(WaypointsScreen.class);
        context.waitTicks(2);
        context.setScreen(() -> null);
        server.runCommand("execute in minecraft:the_nether run tp @a 8 75 8 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client ->
                        client.level != null
                                && client.level.dimension().identifier().toString().equals(nether)
                                && client.level
                                                .getChunkSource()
                                                .getChunk(0, 0, ChunkStatus.FULL, false)
                                        != null
                                && PocketClient.map().ready(),
                600);
        // A known column: netherrack up to the roof, one cavern with a gold floor, and a block
        // built on top of the roof.
        server.runCommand("execute in minecraft:the_nether run fill 0 5 0 15 126 15 netherrack");
        server.runCommand("execute in minecraft:the_nether run fill 0 70 0 15 80 15 air");
        server.runCommand("execute in minecraft:the_nether run fill 0 69 0 15 69 15 gold_block");
        server.runCommand("execute in minecraft:the_nether run setblock 4 128 4 emerald_block");
        game.getConnection().waitForClientboundPackets();
        int local = MapTile.localIndex(0, 0);
        context.waitFor(
                client -> {
                    MapTileStore store = PocketClient.map().store();
                    MapTile top = store.getLoadedTile(nether, 0, 0);
                    MapTile under = store.getLoadedTile(caves, 0, 0);
                    return top != null
                            && under != null
                            && top.heightAt(local, 4, 4) == 128
                            && top.heightAt(local, 8, 8) == 127
                            && under.heightAt(local, 4, 4) == 69
                            && under.heightAt(local, 8, 8) == 69;
                },
                300);
        context.runOnClient(
                client -> {
                    MapTile under = PocketClient.map().store().getLoadedTile(caves, 0, 0);
                    check(
                            ((under.colorAt(local, 8, 8) & 0xFF) >> 2) == MapColor.GOLD.id,
                            "The caverns map must show the cavern's gold floor");
                    check(
                            !PocketClient.map().knownDimensions().contains(caves),
                            "The caverns map must not be listed as a dimension of its own");
                });

        // The menu shows the map it was left on, now in the player's dimension.
        context.runOnClient(client -> PocketClient.settingsHub().reopen(null));
        context.waitForScreen(MapScreen.class);
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    check(
                            nether.equals(screen.viewedDimension()),
                            "A reopened map must show the player's dimension, not "
                                    + screen.viewedDimension());
                    check(
                            !PocketClient.settings().mapCaverns.get()
                                    && nether.equals(MapScreenAccess.surfaceKey(screen)),
                            "The Nether's map must show its top by default");
                    screen.setViewImmediate(8, 8, 3.0);
                });
        context.waitTicks(10);
        context.takeScreenshot("map-nether-roof");

        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setCaverns(screen, true);
                    check(
                            caves.equals(MapScreenAccess.surfaceKey(screen)),
                            "The caverns setting must switch the map to the caverns");
                });
        context.waitTicks(10);
        context.takeScreenshot("map-nether-caverns");

        // 3D: each column is cut down to its cavern's floor.
        context.runOnClient(
                client -> MapScreenAccess.setMode3D((MapScreen) client.gui.screen(), true));
        waitFor3DSettled(context);
        int gold = Block.getId(Blocks.GOLD_BLOCK.defaultBlockState());
        context.runOnClient(
                client -> {
                    var stream = PocketClient.map().voxelStream();
                    check(stream.roofCut() == 127, "The 3D caverns view must cut at Y 127");
                    check(
                            stream.stateAt(nether, 8, 69, 8) == gold
                                    && stream.stateAt(nether, 8, 100, 8) == 0
                                    && stream.stateAt(nether, 4, 128, 4) == 0,
                            "The 3D caverns view must hide the roof down to the cavern floor");
                });
        context.takeScreenshot("map-3d-nether-caverns");
        context.runOnClient(
                client -> {
                    MapScreen screen = (MapScreen) client.gui.screen();
                    MapScreenAccess.setCaverns(screen, false);
                    var stream = PocketClient.map().voxelStream();
                    check(
                            stream.roofCut() == Integer.MAX_VALUE
                                    && stream.stateAt(nether, 8, 100, 8) > 0,
                            "Without the caverns view the 3D map must show the roof");
                    MapScreenAccess.setMode3D(screen, false);
                });
        context.setScreen(() -> null);
        server.runCommand("execute in minecraft:overworld run tp @a 8 10 8 0 0");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client ->
                        client.level != null
                                && client.level
                                        .dimension()
                                        .identifier()
                                        .toString()
                                        .equals("minecraft:overworld"),
                300);
    }

    /**
     * Verifies the local-only HUD minimap defaults off, renders waypoints (including edge-clamped
     * distant ones) and corners cleanly without background network requests, respects screen and
     * HUD hiding, and yields viewport ownership to MapScreen.
     */
    private static void testMinimapHud(ClientGameTestContext context) {
        PocketSettings settings = PocketClient.settings();
        context.setScreen(() -> null);
        String dim = "minecraft:overworld";
        Waypoint[] added = new Waypoint[2];
        long[] baselineChecks = new long[1];
        context.runOnClient(
                client -> {
                    check(!settings.minimap.get(), "Minimap must default to disabled");
                    check(
                            !PocketClient.map().isMinimapVisible(client),
                            "Disabled minimap must stay hidden");
                    var store = PocketClient.waypoints();
                    added[0] =
                            store.add(
                                    Waypoint.create(
                                            "Near",
                                            dim,
                                            client.player.getBlockX() + 18,
                                            client.player.getBlockY(),
                                            client.player.getBlockZ() - 12,
                                            0xFF7DD08F));
                    added[1] =
                            store.add(
                                    Waypoint.create(
                                            "Far",
                                            dim,
                                            client.player.getBlockX() + 400,
                                            client.player.getBlockY(),
                                            client.player.getBlockZ() + 180,
                                            0xFFEBB352));
                    baselineChecks[0] = PocketClient.map().unseenChecks();
                    settings.minimap.edit("true");
                    settings.minimapWaypoints.edit("true");
                    settings.minimapCorner.edit(PocketSettings.MINIMAP_TOP_LEFT);
                    settings.mapTime.edit(PocketSettings.MAP_TIME_DAY);
                });
        try {
            context.waitTicks(10);
            context.runOnClient(
                    client -> {
                        MapClientService map = PocketClient.map();
                        check(map.isMinimapVisible(client), "Enabled minimap must be visible");
                        check(
                                ((MapClientServiceAccessor) (Object) map)
                                        .pocketTest$minimapOwnsViewport(),
                                "Visible minimap must own the tile store viewport");
                        check(
                                map.inFlightCount() == 0 && map.unseenChecks() == baselineChecks[0],
                                "Minimap must never send background server fill requests");
                    });
            context.takeScreenshot("map-minimap-top-left");

            context.runOnClient(
                    client -> {
                        settings.minimapCorner.edit(PocketSettings.MINIMAP_TOP_RIGHT);
                        settings.mapTime.edit(PocketSettings.MAP_TIME_NIGHT);
                    });
            context.waitTicks(10);
            context.takeScreenshot("map-minimap-top-right-night");

            // Player-up rotation (square) facing roughly north-east so diagonal fill is exercised.
            context.runOnClient(
                    client -> {
                        client.player.setYRot(-45.0F);
                        settings.minimapCorner.edit(PocketSettings.MINIMAP_TOP_LEFT);
                        settings.mapTime.edit(PocketSettings.MAP_TIME_DAY);
                        settings.minimapRotation.edit(PocketSettings.MINIMAP_PLAYER_UP);
                        settings.minimapShape.edit(PocketSettings.MINIMAP_SQUARE);
                    });
            context.waitTicks(10);
            context.runOnClient(
                    client ->
                            check(
                                    MinimapHud.progressTop(client)
                                            == BlockScanner.effectRowsBottom(client),
                                    "Moving the minimap left must release its top-right space"));
            context.takeScreenshot("map-minimap-square-player-up");

            // Circular minimap (north-up) and circular minimap (player-up).
            context.runOnClient(
                    client -> {
                        settings.minimapShape.edit(PocketSettings.MINIMAP_CIRCLE);
                        settings.minimapRotation.edit(PocketSettings.MINIMAP_NORTH_UP);
                    });
            context.waitTicks(10);
            context.takeScreenshot("map-minimap-circle-north-up");

            context.runOnClient(
                    client -> {
                        client.player.setYRot(-90.0F);
                        settings.minimapRotation.edit(PocketSettings.MINIMAP_PLAYER_UP);
                    });
            context.waitTicks(10);
            context.takeScreenshot("map-minimap-circle-player-up");

            // Hiding the HUD hides the minimap and releases its viewport.
            context.runOnClient(client -> client.gui.hud.toggle());
            context.waitTicks(3);
            context.runOnClient(
                    client -> {
                        MapClientService map = PocketClient.map();
                        check(
                                !map.isMinimapVisible(client),
                                "Minimap must hide when the HUD is hidden");
                        check(
                                !((MapClientServiceAccessor) (Object) map)
                                        .pocketTest$minimapOwnsViewport(),
                                "Hidden minimap must release its viewport");
                        client.gui.hud.toggle();
                    });
            context.waitTicks(3);

            // Opening MapScreen hides the minimap and takes over viewport ownership.
            context.runOnClient(client -> MapScreen.open(client, null));
            context.waitForScreen(MapScreen.class);
            context.waitTicks(5);
            context.runOnClient(
                    client -> {
                        MapClientService map = PocketClient.map();
                        check(
                                !map.isMinimapVisible(client),
                                "Minimap must hide while MapScreen is open");
                        check(
                                !((MapClientServiceAccessor) (Object) map)
                                        .pocketTest$minimapOwnsViewport(),
                                "Minimap must yield viewport ownership to MapScreen");
                    });
            context.setScreen(() -> null);
        } finally {
            context.setScreen(() -> null);
            context.runOnClient(
                    client -> {
                        if (client.gui.hud.isHidden()) client.gui.hud.toggle();
                        for (Waypoint wp : added) {
                            if (wp != null) PocketClient.waypoints().remove(wp.id());
                        }
                        settings.minimap.reset();
                        settings.minimapSize.reset();
                        settings.minimapZoom.reset();
                        settings.minimapCorner.reset();
                        settings.minimapRotation.reset();
                        settings.minimapShape.reset();
                        settings.minimapWaypoints.reset();
                        settings.mapTime.reset();
                    });
        }
    }
}
