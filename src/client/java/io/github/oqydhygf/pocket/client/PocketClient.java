package io.github.oqydhygf.pocket.client;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.data.EntityDataRegistry;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopedia;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.render.BlockRangeRegistry;
import io.github.oqydhygf.pocket.client.render.Map3DRenderer;
import io.github.oqydhygf.pocket.client.render.MinimapCircleRenderer;
import io.github.oqydhygf.pocket.client.render.ModelPreviewRenderer;
import io.github.oqydhygf.pocket.client.render.OverlayRenderer;
import io.github.oqydhygf.pocket.client.scan.BlockScanCommands;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.ScanPresetNames;
import io.github.oqydhygf.pocket.client.scan.WorldSeeds;
import io.github.oqydhygf.pocket.client.screen.BlockEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.ChatCommandButton;
import io.github.oqydhygf.pocket.client.screen.CommandBlockCoordinates;
import io.github.oqydhygf.pocket.client.screen.CommandEditorScreen;
import io.github.oqydhygf.pocket.client.screen.EntityEncyclopediaScreen;
import io.github.oqydhygf.pocket.client.screen.GiveSummonScreen;
import io.github.oqydhygf.pocket.client.screen.MapScreen;
import io.github.oqydhygf.pocket.client.screen.MapSyncHud;
import io.github.oqydhygf.pocket.client.screen.MinimapHud;
import io.github.oqydhygf.pocket.client.screen.OverlayScreen;
import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen;
import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointClientService;
import io.github.oqydhygf.pocket.client.waypoint.WaypointCommands;
import io.github.oqydhygf.pocket.client.waypoint.WaypointRenderer;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.config.ConfigStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import io.github.oqydhygf.pocket.scan.ScanStore;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.registry.RegistryIdRemapCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

public class PocketClient implements ClientModInitializer {
    private static PocketSettings settings;
    private static OverlayRenderer overlays;
    private static EntityDataRegistry entityData;
    private static BlockScanner scans;
    private static ScanPresetStore scanPresets;
    private static ServerData serverData;
    private static MapClientService map;
    private static WaypointStore waypoints;
    private static WaypointClientService waypointSync;
    private static KeyMapping openMapKey;
    private static PocketSettingsScreen settingsScreen;
    private static final AtomicBoolean pendingWorldClose = new AtomicBoolean();

    public static PocketSettings settings() {
        return settings;
    }

    public static OverlayRenderer overlays() {
        return overlays;
    }

    public static EntityDataRegistry entityData() {
        return entityData;
    }

    public static BlockScanner scans() {
        return scans;
    }

    public static ScanPresetStore scanPresets() {
        return scanPresets;
    }

    public static ServerData serverData() {
        return serverData;
    }

    public static MapClientService map() {
        return map;
    }

    public static WaypointStore waypoints() {
        return waypoints;
    }

    public static WaypointClientService waypointSync() {
        return waypointSync;
    }

    /** The "open map" key binding; the map screen also closes on it. */
    public static KeyMapping openMapKey() {
        return openMapKey;
    }

    @Override
    public void onInitializeClient() {
        settings =
                new PocketSettings(
                        new ConfigStore(
                                Pocket.configDir().resolve("settings.json"), Pocket.LOGGER::warn));
        serverData = new ServerData();
        serverData.register();
        BlockRangeRegistry blockRanges = new BlockRangeRegistry(settings);
        entityData = new EntityDataRegistry(settings, serverData);
        overlays = new OverlayRenderer(settings, blockRanges, entityData, serverData);
        settings.store.load();
        scanPresets =
                new ScanPresetStore(
                        Pocket.configDir().resolve("scan-presets.json"),
                        Pocket.LOGGER::warn,
                        ScanPresetNames::reserved);
        scanPresets.load();
        BlockScanner.useWorldSeeds(
                new WorldSeeds(
                        Pocket.configDir().resolve("world-seeds.json"), Pocket.LOGGER::warn));
        scans =
                new BlockScanner(
                        new ScanStore(Pocket.configDir().resolve("scans"), Pocket.LOGGER::warn),
                        settings);
        map = new MapClientService(Pocket.configDir().resolve("maps"), settings);
        map.register();
        map.onSyncFinished(MapSyncHud::announce);
        waypoints = new WaypointStore(Pocket.configDir().resolve("waypoints"));
        waypointSync = new WaypointClientService(waypoints);
        waypointSync.register();
        WaypointRenderer waypointRenderer = new WaypointRenderer(settings, waypoints);
        KeyMapping.Category keyCategory = KeyMapping.Category.register(Pocket.id("main"));
        KeyMapping openSettings = registerKey("key.pocket.settings", GLFW.GLFW_KEY_U, keyCategory);
        KeyMapping openCommands =
                registerKey(
                        "key.pocket.command_editor",
                        InputConstants.UNKNOWN.getValue(),
                        keyCategory);
        KeyMapping openGiveSummon =
                registerKey(
                        "key.pocket.give_summon", InputConstants.UNKNOWN.getValue(), keyCategory);
        KeyMapping selectPortal =
                registerKey(
                        "key.pocket.select_portal", InputConstants.UNKNOWN.getValue(), keyCategory);
        KeyMapping openMap =
                openMapKey = registerKey("key.pocket.map", GLFW.GLFW_KEY_M, keyCategory);
        KeyMapping toggleWaypoints =
                registerKey(
                        "key.pocket.toggle_waypoints",
                        InputConstants.UNKNOWN.getValue(),
                        keyCategory);
        KeyMapping toggleMinimap =
                registerKey(
                        "key.pocket.toggle_minimap",
                        InputConstants.UNKNOWN.getValue(),
                        keyCategory);
        KeyMapping addWaypoint =
                registerKey(
                        "key.pocket.add_waypoint", InputConstants.UNKNOWN.getValue(), keyCategory);
        ClientTickEvents.END_CLIENT_TICK.register(
                client -> {
                    flushPendingWorldClose();
                    waypoints.synchronize(client);
                    serverData.sync(client.level);
                    entityData.tick(client);
                    overlays.tick(client);
                    serverData.request(
                            client,
                            settings.exposureActive() && settings.exposureRays.get(),
                            overlays.trackedHistoryEntities(),
                            entityData.inspectedEntities(),
                            overlays.inspectedEntities());
                    scans.tick(client);
                    map.tick(client);
                    // Like vanilla's keys, these act only in game, never over chat or a menu.
                    boolean inGame = client.gui.screen() == null && client.player != null;
                    onPress(openSettings, inGame, () -> openSettings(client));
                    onPress(
                            openGiveSummon,
                            inGame,
                            () -> GiveSummonScreen.open(client, null, null));
                    onPress(
                            selectPortal,
                            inGame,
                            () ->
                                    client.gui
                                            .hud
                                            .getChat()
                                            .addClientSystemMessage(
                                                    overlays.nether().selectTargeted(client)));
                    onPress(openCommands, inGame, () -> CommandEditorScreen.open(client, null, ""));
                    onPress(openMap, inGame, () -> MapScreen.open(client, null));
                    onPress(toggleWaypoints, inGame, () -> toggleWaypoints(client));
                    onPress(toggleMinimap, inGame, () -> toggleMinimap(client));
                    onPress(addWaypoint, inGame && waypoints.ready(), () -> addWaypoint(client));
                });
        PictureInPictureRendererRegistry.register(context -> new ModelPreviewRenderer());
        PictureInPictureRendererRegistry.register(context -> new Map3DRenderer());
        PictureInPictureRendererRegistry.register(context -> new MinimapCircleRenderer());
        LevelExtractionEvents.END_EXTRACTION.register(overlays::extract);
        LevelExtractionEvents.END_EXTRACTION.register(scans::extract);
        LevelExtractionEvents.END_EXTRACTION.register(waypointRenderer::extract);
        // Under the crosshair, so aiming at a waypoint never hides it.
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CROSSHAIR, Pocket.id("waypoints"), waypointRenderer::extractHud);
        HudElementRegistry.addLast(Pocket.id("scan_progress"), scans::extractHud);
        // After the scan progress, so it can go underneath it.
        HudElementRegistry.addLast(Pocket.id("map_sync"), MapSyncHud::extractHud);
        // After map sync, so a top-right minimap can sit below it.
        HudElementRegistry.addLast(Pocket.id("minimap"), MinimapHud::extractHud);
        ScreenEvents.AFTER_INIT.register(
                (client, screen, width, height) -> {
                    if (screen instanceof ChatScreen chat && client.player != null)
                        ChatCommandButton.attach(client, chat, width, height);
                    if (screen instanceof CommandBlockEditScreen commandBlock)
                        CommandBlockCoordinates.attach(client, commandBlock);
                    // A dim layer under the mod's screens keeps text readable over bright terrain.
                    // Dropdowns and popups show the screen under them, so they dim when it does.
                    Screen root = OverlayScreen.root(screen);
                    if (root.getClass().getPackageName().startsWith("io.github.oqydhygf.pocket")
                            && !(root instanceof MapScreen))
                        ScreenEvents.afterBackground(screen)
                                .register(
                                        (shown, graphics, mouseX, mouseY, delta) ->
                                                graphics.fill(0, 0, width, height, 0xA00F0F10));
                });
        ClientChunkEvents.CHUNK_LOAD.register(scans::chunkLoaded);
        ClientChunkEvents.CHUNK_LOAD.register(map::chunkLoaded);
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> pendingWorldClose.set(true));
        ClientPlayConnectionEvents.INIT.register(
                (handler, client) -> {
                    if (pendingWorldClose.get()) {
                        client.execute(PocketClient::flushPendingWorldClose);
                    }
                });
        // Ready before the first chunk is sampled, which would otherwise wait for it.
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> SurfaceData.prepare());
        RegistryIdRemapCallback.event(BuiltInRegistries.BLOCK)
                .register(state -> map.blockStatesRenumbered());
        ClientLifecycleEvents.CLIENT_STOPPING.register(
                client -> {
                    flushPendingWorldClose();
                    settings.store.save();
                    scans.close();
                    map.close();
                    waypoints.close();
                });
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, access) -> dispatcher.register(pocketCommand(access)));
        // Protect the final interaction path as well as selection, including stale crosshair hits.
        AttackEntityCallback.EVENT.register(
                (player, level, hand, entity, hit) ->
                        level.isClientSide() && !allowsInteraction(player, entity)
                                ? InteractionResult.FAIL
                                : InteractionResult.PASS);
        UseEntityCallback.EVENT.register(
                (player, level, hand, entity, hit) ->
                        level.isClientSide() && !allowsInteraction(player, entity)
                                ? InteractionResult.FAIL
                                : InteractionResult.PASS);
    }

    private static boolean allowsInteraction(Entity player, Entity entity) {
        Vec3 from = player.getEyePosition();
        return ProjectileTargeting.allows(
                entity, from, from.add(player.getViewVector(1).scale(128)));
    }

    private static KeyMapping registerKey(String key, int code, KeyMapping.Category category) {
        return KeyMappingHelper.registerKeyMapping(
                new KeyMapping(key, InputConstants.Type.KEYSYM, code, category));
    }

    /** {@code /pocket} and its subcommands. */
    private static LiteralArgumentBuilder<FabricClientCommandSource> pocketCommand(
            CommandBuildContext access) {
        var portal =
                literal("portal")
                        .executes(
                                context ->
                                        feedback(
                                                context,
                                                overlays.nether()
                                                        .selectTargeted(
                                                                context.getSource().getClient())))
                        .then(
                                literal("clear")
                                        .executes(
                                                context ->
                                                        feedback(
                                                                context,
                                                                overlays.nether()
                                                                        .clearSelection())));
        var command =
                opens(
                                "command",
                                client -> CommandEditorScreen.open(client, client.gui.screen(), ""))
                        .then(
                                argument("command", StringArgumentType.greedyString())
                                        .executes(
                                                context -> {
                                                    String text =
                                                            StringArgumentType.getString(
                                                                    context, "command");
                                                    return schedule(
                                                            context,
                                                            true,
                                                            client ->
                                                                    CommandEditorScreen.open(
                                                                            client,
                                                                            client.gui.screen(),
                                                                            text));
                                                }));
        return literal("pocket")
                .executes(context -> schedule(context, false, PocketClient::openSettings))
                .then(
                        literal("blocks")
                                .executes(
                                        context ->
                                                schedule(
                                                        context,
                                                        false,
                                                        client ->
                                                                client.gui.setScreen(
                                                                        new BlockEncyclopediaScreen(
                                                                                client.gui
                                                                                        .screen())))))
                .then(
                        literal("entities")
                                .executes(
                                        context ->
                                                schedule(
                                                        context,
                                                        false,
                                                        client ->
                                                                client.gui.setScreen(
                                                                        new EntityEncyclopediaScreen(
                                                                                client.gui
                                                                                        .screen())))))
                .then(portal)
                .then(
                        opens(
                                "give",
                                client ->
                                        GiveSummonScreen.open(client, client.gui.screen(), false)))
                .then(
                        opens(
                                "summon",
                                client -> GiveSummonScreen.open(client, client.gui.screen(), true)))
                .then(command)
                .then(opens("map", client -> MapScreen.open(client, client.gui.screen())))
                .then(WaypointCommands.command(waypoints))
                .then(BlockScanCommands.command(scans, scanPresets, access));
    }

    /** A subcommand that runs {@code action} in a world, on the client thread. */
    private static LiteralArgumentBuilder<FabricClientCommandSource> opens(
            String name, Consumer<Minecraft> action) {
        return literal(name).executes(context -> schedule(context, true, action));
    }

    /** Runs {@code action} on the client thread, unless {@code inWorld} and there is none. */
    private static int schedule(
            CommandContext<FabricClientCommandSource> context,
            boolean inWorld,
            Consumer<Minecraft> action) {
        Minecraft client = context.getSource().getClient();
        client.schedule(
                () -> {
                    if (!inWorld || client.player != null) action.accept(client);
                });
        return 1;
    }

    private static int feedback(CommandContext<FabricClientCommandSource> context, Component text) {
        context.getSource().sendFeedback(text);
        return 1;
    }

    /** Runs {@code action} for every press of {@code key}; presses out of game are dropped. */
    private static void onPress(KeyMapping key, boolean enabled, Runnable action) {
        while (key.consumeClick()) {
            if (enabled) action.run();
        }
    }

    private static void toggleWaypoints(Minecraft client) {
        boolean show = !settings.waypointsInGame.get();
        settings.waypointsInGame.edit(Boolean.toString(show));
        settings.store.save();
        client.gui.hud.setOverlayMessage(
                show
                        ? UiText.component("Waypoints shown in game")
                        : UiText.component("Waypoints hidden in game"),
                false);
    }

    private static void toggleMinimap(Minecraft client) {
        boolean show = !settings.minimap.get();
        settings.minimap.edit(Boolean.toString(show));
        settings.store.save();
        client.gui.hud.setOverlayMessage(
                show ? UiText.component("Minimap shown") : UiText.component("Minimap hidden"),
                false);
    }

    private static void addWaypoint(Minecraft client) {
        Waypoint added =
                waypoints.add(
                        Waypoint.create(
                                waypoints.nextName(),
                                client.level.dimension().identifier().toString(),
                                client.player.getBlockX(),
                                client.player.getBlockY(),
                                client.player.getBlockZ(),
                                waypoints.nextColor()));
        client.gui.hud.setOverlayMessage(
                UiText.component("Added waypoint \"%s\"", added.name()), false);
    }

    /**
     * The settings screen, which also keeps the saved-scans and block screens open between visits.
     */
    public static PocketSettingsScreen settingsHub() {
        if (settingsScreen == null) settingsScreen = new PocketSettingsScreen(null, settings);
        return settingsScreen;
    }

    private static void openSettings(Minecraft client) {
        settingsHub().reopen(client.gui.screen());
    }

    /**
     * Called on the client thread as it starts leaving a world, while block states are still
     * numbered as the server numbers them: the map samples its pending block edits now.
     */
    public static void leavingWorld() {
        if (map != null) map.worldClosed();
    }

    private static void flushPendingWorldClose() {
        if (!pendingWorldClose.getAndSet(false)) return;
        GiveSummonScreen.worldClosed();
        BlockEncyclopedia.worldClosed();
        overlays.nether().clear();
        MapScreen.worldClosed();
        map.worldClosed();
        waypointSync.worldClosed();
    }
}
