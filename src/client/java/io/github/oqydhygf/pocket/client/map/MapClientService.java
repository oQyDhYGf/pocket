package io.github.oqydhygf.pocket.client.map;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.screen.MapScreen;
import io.github.oqydhygf.pocket.client.screen.OverlayScreen;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.map.SurfaceNames;
import io.github.oqydhygf.pocket.text.UiText;
import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

/**
 * Owns client-side world map surface recording, per-world tile storage, batched incremental block
 * updates, server fill requests for unseen chunks, and low-priority saved-chunk refresh checks.
 *
 * <p>Does zero per-frame work and sends zero network traffic while the map screen is closed, except
 * for a {@link MapSync map sync} the player started, which runs in the background.
 */
public final class MapClientService {
    private static final int AUTOSAVE_INTERVAL_TICKS = 100;
    private static final long DIRTY_COLUMN_BUDGET_NS = 350_000L; // 0.35 ms max per tick
    private static final long REFRESH_IDLE_DELAY_NANOS = 500_000_000L; // 0.5 s after panning stops
    private static final int MAX_SCAN_RADIUS_CHUNKS = 32;
    private static final int MAX_IN_FLIGHT_REQUESTS = 2;
    private static final int UNSEEN_BATCH = 32;
    private static final int MAX_CHECKED_MEMORY = 65_536;
    private static final int MAX_BACKOFF_MEMORY = 8_192;
    private static final long REQUEST_TIMEOUT_NANOS = 20_000_000_000L;

    /**
     * How much longer a request is awaited per chunk asked about by it and the requests still
     * awaited before it: a server answers a request once all of it is done, and may be set to send
     * as little as one chunk a second.
     */
    private static final long TIMEOUT_NANOS_PER_AWAITED_CHUNK = 1_000_000_000L;

    private static final long UNAVAILABLE_RETRY_MILLIS = 60_000L;
    // How long a measured disk usage is shown before it is measured again.
    private static final long DISK_USAGE_MAX_AGE_NANOS = 2_000_000_000L;

    /** {@code unseen} when it asked for chunks the client has never seen. */
    private record SentRequest(
            String dimension, long[] chunks, boolean unseen, long sentNanos, long timeoutNanos) {}

    private final Path storageRoot;
    private final PocketSettings settings;
    private final ExecutorService worldOpener =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("pocket-map-open").factory());
    // The current world's store while it opens in the background, until synchronize() takes it.
    private CompletableFuture<MapTileStore> storeOpening;
    private final Long2ObjectOpenHashMap<long[]> dirtyColumns = new Long2ObjectOpenHashMap<>();
    // Chunks whose block light changed: only the light over their columns is read again.
    private final LongOpenHashSet dirtyLight = new LongOpenHashSet();

    // Reusable scratch arrays for client-thread chunk sampling & network decoding.
    private final byte[] scratchColors = new byte[SurfaceData.COLUMNS];
    private final short[] scratchHeights = new short[SurfaceData.COLUMNS];
    private final int[] scratchBlocks = new int[SurfaceData.COLUMNS];
    private final int[] scratchColumns = new int[SurfaceData.COLUMNS];
    // A chunk's column words while its block light is updated.
    private final int[] lightColumnsScratch = new int[SurfaceData.COLUMNS];
    private final SurfaceData.Column scratchColumn = new SurfaceData.Column();
    private final MapTileTextures textures = new MapTileTextures();
    private final Map3DStream voxelStream = new Map3DStream();
    private final MapSync sync = new MapSync(new SyncHost());
    private final MapChunkSelection selection = new MapChunkSelection();
    private final SelectionRefresh refresh = new SelectionRefresh();
    private Consumer<MapSync> syncFinished = ignored -> {};
    // The sync's clock. It stands still while singleplayer is paused: the paused server answers
    // nothing until it resumes, so that time must not count toward a timeout.
    private long syncClockNanos;
    private long syncClockWallNanos = System.nanoTime();
    private boolean syncClockStopped;

    // How blocks look with the current resource packs (rebuilt after a resource reload).
    private BlockAppearance appearance;
    // Set when Fabric renumbered the block states: the appearance, kept by number, is worked out
    // again.
    private boolean statesRenumbered;
    private TexturedColorizer texturedColorizer;
    private ClassicAppearance classicAppearance;
    private boolean appliedTextures;
    private boolean appliedTextures3d;
    private Registry<Biome> appliedBiomes;

    private ClientLevel level;
    private String worldKey;
    private String currentDimension;
    private MapTileStore store;
    private boolean minimapOwnsViewport;
    private CompletableFuture<Void> pendingClose = CompletableFuture.completedFuture(null);
    private long appliedSurfaceCacheBytes;
    private long appliedVoxelCacheBytes;
    private int autosaveTicks;
    // Whether recording was on at the last tick, to catch up on loaded chunks when it turns on.
    private boolean recordingApplied = true;

    /** A world's measured disk usage, and when it was measured. */
    private record MeasuredUsage(String worldKey, MapTileStore.DiskUsage usage, long atNanos) {}

    private volatile @Nullable MeasuredUsage measuredUsage;
    private @Nullable CompletableFuture<Void> measuring;
    // Bumped by each clear, so a measurement begun before it is not shown after it.
    private volatile int usageGeneration;
    private CompletableFuture<Void> clearing = CompletableFuture.completedFuture(null);

    // Server sync state (surface requests + capabilities).
    private MapPayloads.Capabilities serverCaps;

    /** The connection {@link #serverCaps} arrived on. */
    private Object capsConnection;

    // Listed while connected, but saved with the map only once it holds some of theirs: a server
    // may name many, and new ones over time.
    private final Set<String> serverDimensions = new LinkedHashSet<>();
    private int nextRequestId = 1;
    private long unseenChecks;
    private int unseenInView;
    private final Map<Integer, SentRequest> inFlight = new HashMap<>();
    private final LongOpenHashSet inFlightChunks = new LongOpenHashSet();
    private String inFlightDim;
    // The highest request ID the server was last told to cancel the map view's requests below.
    private int surfaceCancelSent;
    private final Map<String, Long2LongLinkedOpenHashMap> checkedAtMillis = new HashMap<>();
    // Chunks the server could not read: retried after a delay instead of on every tick.
    private final Map<String, Long2LongLinkedOpenHashMap> unavailableUntilMillis = new HashMap<>();

    // Chunks the server reported as not generated: never saved, only not asked about again until
    // the time held here.
    private final Map<String, Long2LongLinkedOpenHashMap> notGeneratedUntilMillis = new HashMap<>();

    public MapClientService(Path storageRoot, PocketSettings settings) {
        this.storageRoot = storageRoot;
        this.settings = settings;
    }

    public void register() {
        ClientPlayNetworking.registerGlobalReceiver(
                MapPayloads.Capabilities.TYPE, (payload, context) -> onCapabilities(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                MapPayloads.SurfaceResponse.TYPE, (payload, context) -> onSurfaceResponse(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                MapPayloads.VoxelResponse.TYPE,
                (payload, context) -> voxelStream.onVoxelResponse(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                MapPayloads.SyncRegions.TYPE, (payload, context) -> sync.onRegions(payload));
        ClientPlayNetworking.registerGlobalReceiver(
                MapPayloads.SyncHeaders.TYPE,
                (payload, context) -> sync.onHeaders(payload, syncNanos()));
    }

    /** The time the {@link #sync() sync} goes by, which stops while singleplayer is paused. */
    public long syncNanos() {
        long now = System.nanoTime();
        if (!syncClockStopped) syncClockNanos += now - syncClockWallNanos;
        syncClockWallNanos = now;
        return syncClockNanos;
    }

    /** The background sync of a whole map with the server. */
    public MapSync sync() {
        return sync;
    }

    /** The chunks selected on the map in the world the client is in. */
    public MapChunkSelection selection() {
        return selection;
    }

    /**
     * Why chunks cannot be asked of the server again now ({@link #refreshChunks}), or {@code null}
     * when they can.
     */
    public @Nullable Component refreshProblem() {
        if (!recording()) return UiText.component("Turn on Record map in the settings.");
        if (store == null) return UiText.component("The map is still opening.");
        if (!serverModActive()) {
            return UiText.component("Needs Pocket on the server.");
        }
        MapPayloads.Capabilities caps = serverCapabilities();
        if (caps == null || !caps.canFill()) {
            return UiText.component("This server does not send you map chunks.");
        }
        return null;
    }

    /**
     * Asks the server again for every chunk given of map {@code key}, even ones the map thinks are
     * current; their answers update the map as they arrive. Replaces a refresh still running.
     *
     * @return whether it started
     */
    public boolean refreshChunks(String key, LongCollection chunks) {
        if (refreshProblem() != null || chunks.isEmpty()) return false;
        if (refresh.running()) {
            // The server would answer the old refresh's requests first.
            refresh.cancel();
            cancelViewRequests();
        }
        refresh.start(key, chunks);
        pumpRefresh();
        return true;
    }

    /**
     * Deletes chunks of {@code dimension} from the saved map, its top and its caverns alike: they
     * are no longer drawn, in the close-up or zoomed out, until exploring them, a fill or a map
     * sync brings them back.
     *
     * @return whether the map was open to delete them from
     */
    public boolean forgetChunks(String dimension, LongCollection chunks) {
        if (store == null) return false;
        String caves = MapTileStore.cavesKey(dimension);
        boolean hasCaves = store.knownDimensions().contains(caves);
        LongIterator it = chunks.iterator();
        while (it.hasNext()) {
            long chunk = it.nextLong();
            int x = ChunkPos.getX(chunk);
            int z = ChunkPos.getZ(chunk);
            store.removeChunk(dimension, x, z);
            if (hasCaves) store.removeChunk(caves, x, z);
        }
        return true;
    }

    /** Whether chunks are being asked of the server again ({@link #refreshChunks}). */
    public boolean refreshing() {
        return refresh.running();
    }

    /** How far the refresh is, from 0 to 1. */
    public double refreshProgress() {
        return refresh.progress();
    }

    /** How many refreshes got every answer, counting since the game started. */
    public int refreshesFinished() {
        return refresh.finished();
    }

    /**
     * Sends the refresh's next requests, a few at a time like the map view's own; the server's rate
     * limit paces the rest.
     */
    private void pumpRefresh() {
        if (!refresh.running()) return;
        if (refreshProblem() != null) {
            refresh.cancel();
            return;
        }
        String key = refresh.dimension();
        Identifier dimId = Identifier.tryParse(MapTileStore.dimensionOf(key));
        if (dimId == null) {
            refresh.cancel();
            return;
        }
        long[] batch;
        while ((batch = refresh.next(MAX_IN_FLIGHT_REQUESTS)) != null) {
            int reqId = nextRequestId++;
            refresh.sent(reqId, batch);
            // No hash: the server sends every surface, even one the map has.
            ClientPlayNetworking.send(
                    new MapPayloads.SurfaceRequest(
                            dimId,
                            reqId,
                            batch,
                            new long[batch.length],
                            new long[batch.length],
                            MapTileStore.isCavesKey(key)));
        }
    }

    /** Runs {@code listener} when a sync ends by itself (done or failed), not when cancelled. */
    public void onSyncFinished(Consumer<MapSync> listener) {
        syncFinished = listener;
    }

    /** Whether the server can sync the map: it runs Pocket with map sync, and lets you fill. */
    public boolean syncAvailable() {
        if (!recording() || store == null || !serverModActive() || !serverCaps.canFill())
            return false;
        try {
            return ClientPlayNetworking.canSend(MapPayloads.SyncRegionsRequest.TYPE);
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    /**
     * Starts syncing the map {@code key} (a dimension, or its caverns) with the server in the
     * background; does nothing while a sync runs or when the server cannot sync.
     */
    public boolean startSync(String key) {
        if (key == null || !syncAvailable()) return false;
        Identifier dimId = Identifier.tryParse(MapTileStore.dimensionOf(key));
        if (dimId == null) return false;
        return sync.start(key, dimId, MapTileStore.isCavesKey(key), syncNanos());
    }

    public void cancelSync() {
        sync.cancel();
    }

    private final class SyncHost implements MapSync.Host {
        @Override
        public MapTileStore store() {
            return store;
        }

        @Override
        public int nextRequestId() {
            return nextRequestId++;
        }

        @Override
        public void send(CustomPacketPayload payload) {
            try {
                ClientPlayNetworking.send(payload);
            } catch (IllegalStateException disconnected) {
                // The sync times out and stops, or the world closes and resets it.
            }
        }

        @Override
        public boolean loadedByClient(String key, int chunkX, int chunkZ) {
            return level != null
                    && MapTileStore.dimensionOf(key).equals(currentDimension)
                    && level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false)
                            != null;
        }

        @Override
        public void finished(MapSync finished) {
            syncFinished.accept(finished);
        }

        @Override
        public boolean fast() {
            return fastSyncAllowed() && settings.mapFastSync.get();
        }
    }

    /** Whether the server lets this player sync the map fast ({@link MapSync.Host#fast}). */
    public boolean fastSyncAllowed() {
        return serverModActive() && serverCaps.denyFastSync() == MapPayloads.DENY_NONE;
    }

    /** Whether a running sync goes fast: it is turned on, and the server allows it. */
    public boolean syncingFast() {
        return sync.running() && fastSyncAllowed() && settings.mapFastSync.get();
    }

    public MapTileStore store() {
        return store;
    }

    public MapTileTextures textures() {
        return textures;
    }

    public Map3DStream voxelStream() {
        return voxelStream;
    }

    /** Loaded client chunks and 2D surfaces for the 3D view (local builds and previews). */
    public Map3DStream.LocalSource localSource() {
        return localSource;
    }

    private final Map3DStream.LocalSource localSource =
            new Map3DStream.LocalSource() {
                @Override
                public LevelChunk loadedChunk(String dimension, int chunkX, int chunkZ) {
                    if (level == null || !dimension.equals(currentDimension)) return null;
                    return level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
                }

                @Override
                public boolean copySurface(
                        String dimension,
                        int chunkX,
                        int chunkZ,
                        byte[] colors,
                        short[] heights,
                        int[] blocks) {
                    if (store == null) return false;
                    MapTile tile =
                            store.peekLoadedTile(
                                    dimension,
                                    MapTile.tileCoord(chunkX),
                                    MapTile.tileCoord(chunkZ));
                    if (tile == null) return false;
                    int localIdx = MapTile.localIndex(chunkX, chunkZ);
                    if (tile.status(localIdx) != SurfaceData.STATUS_PRESENT) return false;
                    int off = tile.chunkDataOffset(localIdx);
                    if (off < 0) return false;
                    System.arraycopy(tile.colorsArray(), off, colors, 0, SurfaceData.COLUMNS);
                    System.arraycopy(tile.heightsArray(), off, heights, 0, SurfaceData.COLUMNS);
                    tile.chunkWords(localIdx, blocks, null);
                    return true;
                }

                @Override
                public boolean isSurfaceLoading(String dimension, int chunkX, int chunkZ) {
                    return store != null
                            && store.isLoading(
                                    dimension,
                                    0,
                                    MapTile.tileCoord(chunkX),
                                    MapTile.tileCoord(chunkZ));
                }
            };

    public boolean ready() {
        return store != null && currentDimension != null;
    }

    public MapPayloads.Capabilities serverCapabilities() {
        return serverCaps;
    }

    public boolean serverModActive() {
        if (Minecraft.getInstance().getConnection() == null) return false;
        try {
            return ClientPlayNetworking.canSend(MapPayloads.SurfaceRequest.TYPE)
                    && serverCaps != null;
        } catch (IllegalStateException exception) {
            return false;
        }
    }

    /** Unit-test hook: uses {@code testStore} as the open world's map storage. */
    void useStoreForTest(MapTileStore testStore) {
        store = testStore;
    }

    public Set<String> knownDimensions() {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        if (store != null) {
            for (String key : store.knownDimensions()) {
                if (!MapTileStore.isCavesKey(key)) all.add(key);
            }
        }
        all.addAll(serverDimensions);
        if (currentDimension != null) all.add(currentDimension);
        return all;
    }

    /** Whether a request for chunks the client has never seen is being answered. */
    public boolean filling() {
        return inFlight.values().stream().anyMatch(SentRequest::unseen);
    }

    /** Whether a check of saved chunks for changes is being answered. */
    public boolean updating() {
        return inFlight.values().stream().anyMatch(sent -> !sent.unseen);
    }

    public int inFlightCount() {
        return inFlight.size();
    }

    /** How many times the open map checked its view for unseen chunks to fill. */
    public long unseenChecks() {
        return unseenChecks;
    }

    /**
     * Unseen chunks (including those being filled or whose tiles are still loading) the last check
     * found; 0 means everything on screen is known.
     */
    public int unseenInView() {
        return unseenInView;
    }

    /**
     * Has how blocks look worked out again, as it is kept by block state number: Fabric numbers the
     * states anew when joining a server whose blocks are numbered differently, and back on leaving.
     */
    public void blockStatesRenumbered() {
        statesRenumbered = true;
    }

    /** How blocks look in the 2D and 3D views, or {@code null} before resources are loaded. */
    public BlockAppearance appearance() {
        return appearance;
    }

    /** The textured 2D colorizer, or {@code null} when the classic palette is selected. */
    public TexturedColorizer texturedColorizer() {
        return appliedTextures ? texturedColorizer : null;
    }

    /**
     * The colorizer for drawing real textures when zoomed in on the 2D map, or {@code null} when
     * the selected style keeps colors only.
     */
    public TexturedColorizer detailColorizer() {
        return appliedTextures
                        && PocketSettings.MAP_DETAILED_TEXTURES.equals(settings.map2dStyle.get())
                ? texturedColorizer
                : null;
    }

    /**
     * Builds the block appearance from the loaded models and atlas when missing or stale (after a
     * resource reload) and installs the palette the settings ask for. Render thread only.
     */
    public void refreshAppearance(Minecraft client) {
        boolean textured = !PocketSettings.MAP_CLASSIC_COLORS.equals(settings.map2dStyle.get());
        boolean textured3d = settings.map3dTextures.get();
        boolean rebuilt = false;
        if (appearance == null || statesRenumbered || !appearance.isCurrent(client)) {
            try {
                appearance = BlockAppearance.build(client);
            } catch (RuntimeException exception) {
                // Models are not loaded yet (early startup): keep the classic palette for now.
                return;
            }
            texturedColorizer = new TexturedColorizer(appearance);
            classicAppearance = new ClassicAppearance(appearance);
            appliedBiomes = null;
            statesRenumbered = false;
            rebuilt = true;
        }
        Registry<Biome> biomes =
                client.level == null
                        ? null
                        : client.level.registryAccess().lookupOrThrow(Registries.BIOME);
        if (biomes != appliedBiomes) {
            appliedBiomes = biomes;
            appearance.setBiomes(biomes);
            rebuilt = true;
        }
        // The 3D view draws leaves like the game's leaves option (see-through or opaque).
        boolean leavesChanged = appearance.setCutoutLeaves(client.options.cutoutLeaves().get());
        if (rebuilt || textured3d != appliedTextures3d) {
            appliedTextures3d = textured3d;
            voxelStream.setAppearance(textured3d ? appearance : classicAppearance);
        } else if (leavesChanged) {
            voxelStream.invalidateMeshes();
        }
        if (!rebuilt && textured == appliedTextures) return;
        appliedTextures = textured;
        SurfaceData.setColorizer(textured ? texturedColorizer : SurfaceData.MAP_COLORS);
        textures.invalidateAll();
        if (store != null) store.setLodSignature(SurfaceData.colorizer().signature());
    }

    public void tick(Minecraft client) {
        syncNanos();
        syncClockStopped = client.isPaused();
        refreshAppearance(client);
        pumpRefresh();
        voxelStream.setLiveUpdates(settings.mapLive3DUpdates.get());
        voxelStream.tick();
        synchronize(client);
        applyRecording(client);
        if (store == null) return;
        // When the 2D map screen or HUD minimap is rendering, it advances the epoch once per
        // rendered frame so low-FPS lag spikes cannot double-advance and evict visible tiles
        // mid-frame.
        Screen screen = client.gui.screen();
        Screen rootScreen = screen == null ? null : OverlayScreen.root(screen);
        boolean mapScreenOpen = rootScreen instanceof MapScreen;
        boolean in2DMap = rootScreen instanceof MapScreen mapScreen && !mapScreen.is3DMode();
        boolean minimapVisible = isMinimapVisible(client);
        if (!minimapVisible) {
            setMinimapViewport(null, mapScreenOpen);
        }
        if (shouldAdvanceEpochOnTick(in2DMap, minimapVisible)) {
            store.advanceEpoch();
        }

        long targetBytes = settings.mapSurfaceCacheMb.get().longValue() * 1024L * 1024L;
        if (targetBytes != appliedSurfaceCacheBytes) {
            appliedSurfaceCacheBytes = targetBytes;
            store.setMaxBytes(targetBytes);
            textures.setTargetBudgetBytes(targetBytes);
        }
        long targetVoxelBytes = settings.mapVoxelCacheMb.get().longValue() * 1024L * 1024L;
        if (targetVoxelBytes != appliedVoxelCacheBytes) {
            appliedVoxelCacheBytes = targetVoxelBytes;
            voxelStream.setMaxBytes(targetVoxelBytes);
        }

        store.drainCompleted();
        processDirtyColumns(System.nanoTime() + DIRTY_COLUMN_BUDGET_NS);
        sync.tick(syncNanos());

        if (++autosaveTicks >= AUTOSAVE_INTERVAL_TICKS) {
            autosaveTicks = 0;
            store.saveDirtyAsync(4);
        }
    }

    /** Whether the HUD minimap should currently be visible and rendering. */
    public boolean isMinimapVisible(Minecraft client) {
        return minimapVisible(
                settings.minimap.get(),
                client.gui.screen() != null,
                client.gui.hud.isHidden(),
                client.level != null,
                client.player != null);
    }

    /** Pure visibility rule for the HUD minimap. */
    public static boolean minimapVisible(
            boolean enabled,
            boolean hasScreen,
            boolean hudHidden,
            boolean hasLevel,
            boolean hasPlayer) {
        return enabled && !hasScreen && !hudHidden && hasLevel && hasPlayer;
    }

    /** Pure epoch-advance rule: skip tick advance while 2D MapScreen or minimap owns frames. */
    public static boolean shouldAdvanceEpochOnTick(
            boolean in2DMapScreen, boolean minimapRendering) {
        return !in2DMapScreen && !minimapRendering;
    }

    /**
     * Coordinates {@link MapTileStore#setViewport} for the HUD minimap without overwriting {@link
     * MapScreen}'s viewport. Clears the store viewport only when the minimap previously owned it
     * and {@code MapScreen} is not open.
     */
    public void setMinimapViewport(
            MapTileStore.@Nullable Viewport viewport, boolean mapScreenOpen) {
        if (mapScreenOpen || store == null) {
            minimapOwnsViewport = false;
            return;
        }
        if (viewport != null) {
            store.setViewport(viewport);
            minimapOwnsViewport = true;
        } else if (minimapOwnsViewport) {
            store.setViewport(null);
            minimapOwnsViewport = false;
        }
    }

    boolean minimapOwnsViewport() {
        return minimapOwnsViewport;
    }

    /**
     * Called while {@code MapScreen} is open to drive prioritized server fill (unseen chunks,
     * closest to center first) and low-priority saved-chunk refresh checks (only after panning
     * stops and no unseen chunks remain).
     */
    public void updateViewport(
            Minecraft client,
            String viewedDim,
            int minChunkX,
            int maxChunkX,
            int minChunkZ,
            int maxChunkZ,
            double centerChunkX,
            double centerChunkZ,
            long lastViewMoveNanos) {
        if (store == null || viewedDim == null || !recording() || !serverModActive()) return;
        MapPayloads.Capabilities caps = serverCapabilities();
        if (caps == null || !caps.canFill()) return;
        // A caverns key asks the same dimension for the surface under its roof.
        String baseDim = MapTileStore.dimensionOf(viewedDim);
        Identifier dimId = Identifier.tryParse(baseDim);
        if (dimId == null) return;
        expireTimedOutRequests(System.nanoTime());

        // Clamp scan window around view center so zoomed-out views stay O(1).
        int cCenterX = (int) Math.floor(centerChunkX);
        int cCenterZ = (int) Math.floor(centerChunkZ);
        int scanMinX = Math.max(minChunkX, cCenterX - MAX_SCAN_RADIUS_CHUNKS);
        int scanMaxX = Math.min(maxChunkX, cCenterX + MAX_SCAN_RADIUS_CHUNKS);
        int scanMinZ = Math.max(minChunkZ, cCenterZ - MAX_SCAN_RADIUS_CHUNKS);
        int scanMaxZ = Math.min(maxChunkZ, cCenterZ + MAX_SCAN_RADIUS_CHUNKS);

        // Drop requests for another dimension, or once all their chunks scrolled out of view.
        if (!inFlight.isEmpty()
                && (!viewedDim.equals(inFlightDim)
                        || !anyChunkInBounds(
                                inFlightChunks, scanMinX, scanMaxX, scanMinZ, scanMaxZ))) {
            cancelViewRequests();
        }

        boolean sameClientDim =
                client.level != null
                        && baseDim.equals(client.level.dimension().identifier().toString());
        ChunkWindow window =
                new ChunkWindow(
                        client,
                        viewedDim,
                        dimId,
                        sameClientDim,
                        scanMinX,
                        scanMaxX,
                        scanMinZ,
                        scanMaxZ,
                        centerChunkX,
                        centerChunkZ);

        // First fill unseen chunks, closest to the view center first.
        int unseen = 0;
        if (settings.mapFillUnseen.get()) {
            unseenChecks++;
            unseen = requestUnseenChunks(window);
            unseenInView = unseen;
        }

        // Then recheck saved chunks, once the view rests and nothing else is pending.
        if (unseen > 0 || !inFlight.isEmpty() || !settings.mapRefreshSaved.get()) return;
        if (System.nanoTime() - lastViewMoveNanos < REFRESH_IDLE_DELAY_NANOS) return;
        requestChangedChunks(window);
    }

    /** The chunks of the view a request may ask about. */
    private record ChunkWindow(
            Minecraft client,
            String dimension,
            Identifier dimId,
            boolean sameClientDim,
            int minX,
            int maxX,
            int minZ,
            int maxZ,
            double centerX,
            double centerZ) {
        /** Chunks the client has loaded are recorded live; the server is never asked about them. */
        boolean loadedByClient(int cx, int cz) {
            return sameClientDim
                    && client.level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false)
                            != null;
        }
    }

    private int requestUnseenChunks(ChunkWindow window) {
        String dim = window.dimension;
        int minTx = MapTile.tileCoord(window.minX);
        int maxTx = MapTile.tileCoord(window.maxX);
        int minTz = MapTile.tileCoord(window.minZ);
        int maxTz = MapTile.tileCoord(window.maxZ);
        long nowMillis = System.currentTimeMillis();
        Long2LongLinkedOpenHashMap backoffMap = unavailableUntilMillis.get(dim);
        Long2LongLinkedOpenHashMap notGeneratedMap = notGeneratedUntilMillis.get(dim);
        NearestChunks nearest = new NearestChunks(UNSEEN_BATCH, window.centerX, window.centerZ);
        int totalUnseen = 0;

        // Iterate tile-by-tile (at most 3x3 tiles in the 65x65 chunk window) to avoid per-chunk
        // TileKey allocations and repeated LRU lookups.
        for (int tz = minTz; tz <= maxTz; tz++) {
            int tileMinZ = Math.max(window.minZ, tz << MapTile.TILE_SHIFT);
            int tileMaxZ = Math.min(window.maxZ, ((tz + 1) << MapTile.TILE_SHIFT) - 1);
            for (int tx = minTx; tx <= maxTx; tx++) {
                int tileMinX = Math.max(window.minX, tx << MapTile.TILE_SHIFT);
                int tileMaxX = Math.min(window.maxX, ((tx + 1) << MapTile.TILE_SHIFT) - 1);
                MapTile tile = store.getLoadedTile(dim, tx, tz);
                if (tile == null && !store.isKnownMissing(dim, 0, tx, tz)) {
                    // Still loading from disk: don't mistake saved chunks for unseen ones.
                    store.requestTileAsync(dim, 0, tx, tz);
                    totalUnseen += (tileMaxX - tileMinX + 1) * (tileMaxZ - tileMinZ + 1);
                    continue;
                }
                for (int cz = tileMinZ; cz <= tileMaxZ; cz++) {
                    for (int cx = tileMinX; cx <= tileMaxX; cx++) {
                        if (tile != null
                                && tile.status(MapTile.localIndex(cx, cz))
                                        != SurfaceData.STATUS_ABSENT) {
                            continue;
                        }
                        if (window.loadedByClient(cx, cz)) continue;
                        long packed = ChunkPos.pack(cx, cz);
                        if (inFlightChunks.contains(packed)) {
                            totalUnseen++;
                            continue;
                        }
                        if (inBackoff(backoffMap, packed, nowMillis)
                                || inBackoff(notGeneratedMap, packed, nowMillis)) {
                            continue;
                        }
                        totalUnseen++;
                        nearest.offer(packed, cx, cz);
                    }
                }
            }
        }

        if (nearest.count() > 0 && inFlight.size() < MAX_IN_FLIGHT_REQUESTS) {
            long[] chunks = nearest.toSortedArray();
            send(window, chunks, new long[chunks.length], new long[chunks.length], true);
        }
        return totalUnseen;
    }

    /** Asks whether saved chunks changed since they were last checked (hash and stamp). */
    private void requestChangedChunks(ChunkWindow window) {
        String dim = window.dimension;
        int cap = MapPayloads.MAX_SURFACE_CHUNKS;
        long nowMillis = System.currentTimeMillis();
        long intervalMinutes = settings.mapRefreshIntervalMinutes.get().longValue();
        long intervalMillis = intervalMinutes * 60_000L;
        Long2LongLinkedOpenHashMap checkedMap = checkedAtMillis.get(dim);
        Long2LongLinkedOpenHashMap backoffMap = unavailableUntilMillis.get(dim);

        NearestChunks nearest = new NearestChunks(cap, window.centerX, window.centerZ);
        long[] hashes = new long[cap];
        long[] stamps = new long[cap];

        for (int tz = MapTile.tileCoord(window.minZ); tz <= MapTile.tileCoord(window.maxZ); tz++) {
            int tileMinZ = Math.max(window.minZ, tz << MapTile.TILE_SHIFT);
            int tileMaxZ = Math.min(window.maxZ, ((tz + 1) << MapTile.TILE_SHIFT) - 1);
            for (int tx = MapTile.tileCoord(window.minX);
                    tx <= MapTile.tileCoord(window.maxX);
                    tx++) {
                MapTile tile = store.getLoadedTile(dim, tx, tz);
                if (tile == null) continue;
                int tileMinX = Math.max(window.minX, tx << MapTile.TILE_SHIFT);
                int tileMaxX = Math.min(window.maxX, ((tx + 1) << MapTile.TILE_SHIFT) - 1);
                for (int cz = tileMinZ; cz <= tileMaxZ; cz++) {
                    for (int cx = tileMinX; cx <= tileMaxX; cx++) {
                        int localIdx = MapTile.localIndex(cx, cz);
                        if (tile.status(localIdx) != SurfaceData.STATUS_PRESENT) continue;
                        if (window.loadedByClient(cx, cz)) continue;
                        long packed = ChunkPos.pack(cx, cz);
                        if (inBackoff(backoffMap, packed, nowMillis)) continue;
                        if (checkedMap != null) {
                            long lastChecked = checkedMap.getAndMoveToLast(packed);
                            if (lastChecked != Long.MIN_VALUE
                                    && (intervalMinutes == 0
                                            || nowMillis - lastChecked < intervalMillis)) {
                                continue;
                            }
                        }
                        int slot = nearest.offer(packed, cx, cz);
                        if (slot >= 0) {
                            hashes[slot] = tile.hash(localIdx);
                            stamps[slot] = tile.stamp(localIdx);
                        }
                    }
                }
            }
        }

        int count = nearest.count();
        if (count == 0) return;
        send(
                window,
                nearest.toArray(),
                Arrays.copyOf(hashes, count),
                Arrays.copyOf(stamps, count),
                false);
    }

    private void send(
            ChunkWindow window, long[] chunks, long[] hashes, long[] stamps, boolean unseen) {
        int reqId = track(window.dimension, chunks, unseen);
        ClientPlayNetworking.send(
                new MapPayloads.SurfaceRequest(
                        window.dimId,
                        reqId,
                        chunks,
                        hashes,
                        stamps,
                        MapTileStore.isCavesKey(window.dimension)));
    }

    /** Records an outgoing request and returns its ID (package-private for unit tests). */
    int track(String dimension, long[] chunks, boolean unseen) {
        int reqId = nextRequestId++;
        inFlightDim = dimension;
        for (long p : chunks) inFlightChunks.add(p);
        long awaited = inFlightChunks.size() + refresh.awaitedChunks();
        long timeout = REQUEST_TIMEOUT_NANOS + awaited * TIMEOUT_NANOS_PER_AWAITED_CHUNK;
        inFlight.put(reqId, new SentRequest(dimension, chunks, unseen, System.nanoTime(), timeout));
        return reqId;
    }

    /**
     * Cancels the map view's requests, but never a refresh's. The server cancels every request
     * below an ID, so only those sent before the oldest refresh request still awaited are
     * cancelled; the rest stay awaited (their answers still fill the map), and are cancelled once
     * the refresh requests before them are answered, if they are still out of view.
     */
    private void cancelViewRequests() {
        int keep = Math.min(nextRequestId, refresh.oldestAwaited());
        if (keep > surfaceCancelSent) {
            surfaceCancelSent = keep;
            cancelServerWork(MapPayloads.CANCEL_SURFACE, keep);
        }
        Iterator<Map.Entry<Integer, SentRequest>> it = inFlight.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, SentRequest> entry = it.next();
            if (entry.getKey() >= keep) continue;
            it.remove();
            for (long p : entry.getValue().chunks) inFlightChunks.remove(p);
        }
    }

    private void cancelServerWork(byte kind, int minKeepId) {
        if (!serverModActive()) return;
        try {
            if (ClientPlayNetworking.canSend(MapPayloads.CancelRequest.TYPE)) {
                ClientPlayNetworking.send(new MapPayloads.CancelRequest(kind, minKeepId));
            }
        } catch (IllegalStateException ignored) {
        }
    }

    /**
     * The lowest and highest block Y of dimension {@code dim} as the server reported them, or
     * {@code null} when it did not (no server mod, or not one of its dimensions).
     */
    public int @Nullable [] serverDimensionHeight(String dim) {
        MapPayloads.Capabilities caps = serverCaps;
        if (caps == null) return null;
        for (MapPayloads.Dimension known : caps.dimensions()) {
            if (known.height() > 0 && known.id().toString().equals(dim)) {
                return new int[] {known.minY(), known.maxY()};
            }
        }
        return null;
    }

    private void onCapabilities(MapPayloads.Capabilities payload) {
        // Permissions can change mid-session (operator status, config): drop work the server
        // will no longer answer instead of waiting for it.
        if (!payload.canFill()) {
            inFlight.clear();
            inFlightChunks.clear();
            sync.permissionLost();
        }
        if (!payload.can3D()) voxelStream.cancelRequests();
        serverCaps = payload;
        capsConnection = Minecraft.getInstance().getConnection();
        serverDimensions.clear();
        for (MapPayloads.Dimension dim : payload.dimensions()) {
            serverDimensions.add(dim.id().toString());
        }
    }

    /**
     * Applies an answer to a request still awaited. Every result refers to the chunks the request
     * listed, by position, so a server can never write chunks or dimensions the client did not ask
     * about (package-private for unit tests).
     */
    void onSurfaceResponse(MapPayloads.SurfaceResponse payload) {
        long nowNanos = syncNanos();
        sync.serverAnswered(nowNanos);
        SentRequest sent = inFlight.remove(payload.requestId());
        if (sent != null) {
            for (long p : sent.chunks) inFlightChunks.remove(p);
            applySurfaces(sent.dimension, sent.chunks, payload);
            return;
        }
        String refreshed = refresh.dimension();
        long[] refreshedChunks = refresh.answered(payload.requestId());
        if (refreshedChunks != null) {
            applySurfaces(refreshed, refreshedChunks, payload);
            return;
        }
        MapSync.Sent synced = sync.claim(payload.requestId());
        if (synced != null) {
            int surfaces = applySurfaces(synced.key(), synced.chunks(), payload);
            sync.answered(synced, payload, surfaces, nowNanos);
            return;
        }
        MapSync.Sent late = sync.claimLate(payload.requestId());
        if (late != null) applySurfaces(late.key(), late.chunks(), payload);
    }

    /**
     * Applies an answer about {@code chunks} of map {@code dim} to the store.
     *
     * @return how many chunk surfaces it saved
     */
    private int applySurfaces(String dim, long[] chunks, MapPayloads.SurfaceResponse payload) {
        // Answers to requests sent before recording turned off.
        if (!recording()) return 0;
        if (store == null) return 0;
        long nowMillis = System.currentTimeMillis();
        int saved = 0;

        for (int i = 0; i < chunks.length; i++) {
            if (payload.unavailableBits().get(i)) {
                markBackoff(dim, chunks[i], nowMillis + UNAVAILABLE_RETRY_MILLIS);
            } else if (payload.unchangedBits().get(i)) {
                markChecked(dim, chunks[i], nowMillis);
            }
        }
        short[] stampedIdx = payload.stampedIndices();
        for (int i = 0; i < stampedIdx.length; i++) {
            int idx = stampedIdx[i] & 0xFFFF;
            if (idx < chunks.length) {
                long packed = chunks[idx];
                store.updateStamp(
                        dim,
                        ChunkPos.getX(packed),
                        ChunkPos.getZ(packed),
                        payload.stampedValues()[i]);
            }
        }
        if (payload.changedCompressedBatch().length == 0) return saved;
        try {
            byte[] raw = SurfaceData.inflate(payload.changedCompressedBatch(), 2 * 1024 * 1024);
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
                int count = in.readInt();
                if (count < 0 || count > chunks.length) return saved;
                for (int i = 0; i < count; i++) {
                    int idx = in.readUnsignedShort();
                    byte status = in.readByte();
                    long stamp = 0L;
                    int[] layers = SurfaceData.NO_LAYERS;
                    if (status == SurfaceData.STATUS_PRESENT) {
                        stamp = in.readLong();
                        SurfaceData.readCompactChunk(in, scratchColors, 0, scratchHeights, 0);
                        SurfaceData.readBlockLayer(in, scratchBlocks, 0);
                        SurfaceData.readBlockLayer(in, scratchColumns, 0);
                        SurfaceData.checkColumns(scratchColumns, 0);
                        layers = SurfaceData.readLayers(in, scratchColumns, 0);
                    }
                    if (idx >= chunks.length) continue;
                    long packed = chunks[idx];
                    int cx = ChunkPos.getX(packed);
                    int cz = ChunkPos.getZ(packed);
                    if (status == SurfaceData.STATUS_PRESENT) {
                        store.putChunk(
                                dim,
                                cx,
                                cz,
                                scratchColors,
                                0,
                                scratchHeights,
                                0,
                                scratchBlocks,
                                scratchColumns,
                                0,
                                layers,
                                stamp);
                        saved++;
                        markChecked(dim, packed, nowMillis);
                    } else if (status == SurfaceData.STATUS_NOT_GENERATED) {
                        // Not saved (and forgotten if it was: a reset or trimmed world), only not
                        // asked about again for a while.
                        store.removeChunk(dim, cx, cz);
                        markUntil(
                                notGeneratedUntilMillis,
                                dim,
                                packed,
                                notGeneratedRetryAt(nowMillis));
                    }
                }
            }
        } catch (IOException exception) {
            Pocket.LOGGER.warn("Could not decode map surfaces: {}", exception.getMessage());
        }
        return saved;
    }

    private void markChecked(String dim, long packedPos, long nowMillis) {
        markLru(checkedAtMillis, dim, packedPos, nowMillis, 256, MAX_CHECKED_MEMORY);
    }

    /**
     * When to ask again about a chunk the server reported as not generated, in case someone has
     * explored it since: after the saved chunk recheck interval (never, for "once per session").
     * Reopening the map asks again sooner ({@link #forgetBackoffs}).
     */
    private long notGeneratedRetryAt(long nowMillis) {
        long minutes = settings.mapRefreshIntervalMinutes.get().longValue();
        return minutes <= 0 ? Long.MAX_VALUE : nowMillis + minutes * 60_000L;
    }

    /**
     * Asks again about chunks the server could not read or reported as not generated, when the map
     * opens: someone may have explored them since.
     */
    public void forgetBackoffs() {
        unavailableUntilMillis.clear();
        notGeneratedUntilMillis.clear();
        voxelStream.forgetBackoffs();
    }

    /** Whether the server reported a chunk as not generated and it is not asked about yet. */
    public boolean reportedNotGenerated(String dim, int chunkX, int chunkZ) {
        return inBackoff(
                notGeneratedUntilMillis.get(dim),
                ChunkPos.pack(chunkX, chunkZ),
                System.currentTimeMillis());
    }

    private void markBackoff(String dim, long packedPos, long untilMillis) {
        markUntil(unavailableUntilMillis, dim, packedPos, untilMillis);
    }

    private static void markUntil(
            Map<String, Long2LongLinkedOpenHashMap> maps,
            String dim,
            long packedPos,
            long untilMillis) {
        markLru(maps, dim, packedPos, untilMillis, 64, MAX_BACKOFF_MEMORY);
    }

    private static void markLru(
            Map<String, Long2LongLinkedOpenHashMap> maps,
            String dim,
            long packedPos,
            long value,
            int initialCapacity,
            int maxSize) {
        Long2LongLinkedOpenHashMap map =
                maps.computeIfAbsent(
                        dim,
                        ignored -> {
                            Long2LongLinkedOpenHashMap m =
                                    new Long2LongLinkedOpenHashMap(initialCapacity);
                            m.defaultReturnValue(Long.MIN_VALUE);
                            return m;
                        });
        map.putAndMoveToLast(packedPos, value);
        while (map.size() > maxSize) map.removeFirstLong();
    }

    private static boolean inBackoff(
            Long2LongLinkedOpenHashMap map, long packedPos, long nowMillis) {
        if (map == null || map.isEmpty()) return false;
        long until = map.get(packedPos);
        if (until == Long.MIN_VALUE) return false;
        if (nowMillis < until) return true;
        map.remove(packedPos);
        return false;
    }

    /** Forgets requests the server never answered (dropped packets, server restarts). */
    private void expireTimedOutRequests(long nowNanos) {
        Iterator<SentRequest> it = inFlight.values().iterator();
        while (it.hasNext()) {
            SentRequest sent = it.next();
            if (nowNanos - sent.sentNanos < sent.timeoutNanos) continue;
            it.remove();
            for (long p : sent.chunks) inFlightChunks.remove(p);
        }
    }

    static boolean anyChunkInBounds(
            LongOpenHashSet chunks, int minCx, int maxCx, int minCz, int maxCz) {
        var it = chunks.iterator();
        while (it.hasNext()) {
            long p = it.nextLong();
            int cx = ChunkPos.getX(p);
            int cz = ChunkPos.getZ(p);
            if (cx >= minCx && cx <= maxCx && cz >= minCz && cz <= maxCz) return true;
        }
        return false;
    }

    private void clearInFlightNetwork() {
        inFlight.clear();
        inFlightChunks.clear();
        inFlightDim = null;
        surfaceCancelSent = 0;
        unavailableUntilMillis.clear();
        notGeneratedUntilMillis.clear();
    }

    /** Whether chunks are saved to the map ({@link PocketSettings#mapRecord}). */
    public boolean recording() {
        return settings.mapRecord.get();
    }

    /**
     * Follows {@link #recording()}: turned off, what was waiting to be saved is dropped and the
     * server is asked for nothing more; turned on, the chunks loaded meanwhile are recorded.
     */
    private void applyRecording(Minecraft client) {
        boolean on = recording();
        if (on == recordingApplied) return;
        recordingApplied = on;
        if (!on) {
            dirtyColumns.clear();
            dirtyLight.clear();
            cancelViewRequests();
            refresh.cancel();
            sync.cancel();
        } else if (store != null && level != null) {
            recordCurrentlyLoadedChunks(client, level);
        }
    }

    /**
     * Whether a world is open, whose map {@link #diskUsage} measures and {@link #clearMap} clears.
     */
    public boolean inWorld() {
        return worldKey != null;
    }

    /**
     * How much disk space the current world's map takes, measured in the background now and then:
     * {@code null} outside a world and until the first measurement is done.
     */
    public MapTileStore.@Nullable DiskUsage diskUsage() {
        String key = worldKey;
        if (key == null) return null;
        MeasuredUsage measured = measuredUsage;
        boolean current = measured != null && measured.worldKey().equals(key);
        if ((!current || System.nanoTime() - measured.atNanos() > DISK_USAGE_MAX_AGE_NANOS)
                && (measuring == null || measuring.isDone())) {
            Path folder = MapTileStore.worldDirectory(storageRoot, key);
            int generation = usageGeneration;
            // After a cleared map is deleted, so it never counts what is about to go.
            measuring =
                    pendingClose
                            .handle((ignored, error) -> null)
                            .thenRunAsync(
                                    () -> {
                                        try {
                                            var usage = MapTileStore.diskUsage(folder);
                                            if (generation == usageGeneration)
                                                measuredUsage =
                                                        new MeasuredUsage(
                                                                key, usage, System.nanoTime());
                                        } catch (IOException | RuntimeException exception) {
                                            Pocket.LOGGER.warn(
                                                    "Could not measure the map in {}",
                                                    folder,
                                                    exception);
                                        }
                                    });
        }
        return current ? measured.usage() : null;
    }

    /**
     * Deletes the current world's saved map, every dimension of it: the map closes, its folder is
     * deleted in the background, and it opens again empty (recording the chunks around the player
     * again while {@link #recording()}).
     *
     * @return whether there was a world to clear the map of
     */
    public boolean clearMap() {
        String key = worldKey;
        if (key == null) return false;
        leaveWorld();
        Path folder = MapTileStore.worldDirectory(storageRoot, key);
        usageGeneration++;
        measuredUsage = null;
        // The store reopens once this is done: its opener waits for pendingClose, so this must
        // not run on the opener itself.
        pendingClose =
                pendingClose
                        .handle((ignored, error) -> null)
                        .thenRunAsync(
                                () -> {
                                    int failed =
                                            MapTileStore.deleteWorld(folder, Pocket.LOGGER::warn);
                                    if (failed > 0)
                                        Pocket.LOGGER.warn(
                                                "{} map files in {} could not be deleted",
                                                failed,
                                                folder);
                                });
        clearing = pendingClose;
        return true;
    }

    /** Whether a cleared map is still being deleted. */
    public boolean clearing() {
        return !clearing.isDone();
    }

    public void chunkLoaded(ClientLevel source, LevelChunk chunk) {
        if (source != level || store == null || currentDimension == null) return;
        if (recording()) recordChunk(chunk);
        // The chunk may have changed while it was out of range; refresh its 3D data in place.
        voxelStream.markStale(currentDimension, chunk.getPos().x(), chunk.getPos().z(), true);
    }

    public void blockChanged(ClientLevel source, BlockPos pos) {
        if (source != level || store == null) return;
        int cx = pos.getX() >> 4;
        int cz = pos.getZ() >> 4;
        voxelStream.markStale(currentDimension, cx, cz);
        if (!recording()) return;
        long chunkKey = ChunkPos.pack(cx, cz);
        long[] mask = dirtyColumns.get(chunkKey);
        if (mask == null) {
            mask = new long[4];
            dirtyColumns.put(chunkKey, mask);
        }
        int idx = ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
        mask[idx >>> 6] |= 1L << (idx & 63);
    }

    /**
     * The block light in a section of chunk {@code (chunkX, chunkZ)} changed: its columns read the
     * light over their surface again, which only changes the map where that light did (not for a
     * torch deep underground). The 3D view draws no light, so it keeps its data.
     */
    public void lightChanged(ClientLevel source, int chunkX, int chunkZ) {
        if (source != level || store == null || !recording()) return;
        dirtyLight.add(ChunkPos.pack(chunkX, chunkZ));
    }

    public void flush() {
        processDirtyColumns(Long.MAX_VALUE);
        if (store != null) store.flush();
    }

    public void worldClosed() {
        leaveWorld();
        serverCaps = null;
        capsConnection = null;
        serverDimensions.clear();
        level = null;
        currentDimension = null;
        worldKey = null;
    }

    /**
     * Drops what belongs to the world being left, whether it closed or another one replaced it:
     * block edits are saved into its store, which closes in the background, and requests in flight,
     * tile textures and 3D meshes are forgotten.
     */
    private void leaveWorld() {
        // Block edits not yet written into their tiles are saved with the store below.
        processDirtyColumns(Long.MAX_VALUE);
        dirtyColumns.clear();
        dirtyLight.clear();
        clearInFlightNetwork();
        sync.reset();
        refresh.cancel();
        selection.clearAll();
        checkedAtMillis.clear();
        minimapOwnsViewport = false;
        textures.closeAll();
        voxelStream.clearAll();
        abandonStoreOpening();
        if (store != null) {
            MapTileStore closing = store;
            store = null;
            pendingClose = CompletableFuture.allOf(pendingClose, closing.closeAsync());
        }
    }

    /**
     * Forgets a store still opening. Cancelling would not stop an open already running, so the
     * store it opens is closed instead (never leaking its writer), and the next open waits for it.
     */
    private void abandonStoreOpening() {
        if (storeOpening == null) return;
        CompletableFuture<Void> closed =
                storeOpening
                        .handle((opened, error) -> opened)
                        .thenCompose(
                                opened ->
                                        opened == null
                                                ? CompletableFuture.<Void>completedFuture(null)
                                                : opened.closeAsync())
                        .handle((ignored, error) -> null);
        pendingClose = CompletableFuture.allOf(pendingClose, closed);
        storeOpening = null;
    }

    public void close() {
        worldClosed();
        try {
            pendingClose.get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        voxelStream.close();
        worldOpener.shutdown();
    }

    private static SurfaceNames.Biomes biomeNames(Registry<Biome> registry) {
        return new SurfaceNames.Biomes() {
            @Override
            public int id(String name) {
                Identifier id = Identifier.tryParse(name);
                Biome biome = id == null ? null : registry.getValue(id);
                return biome == null ? -1 : registry.getId(biome);
            }

            @Override
            public String name(int id) {
                Biome biome = registry.byId(id);
                Identifier key = biome == null ? null : registry.getKey(biome);
                return key == null ? null : key.toString();
            }
        };
    }

    private void synchronize(Minecraft client) {
        ClientLevel nextLevel = client.level;
        if (nextLevel == null) {
            if (level != null || store != null) worldClosed();
            return;
        }
        String nextWorldKey = BlockScanner.worldKey(client);
        if (nextWorldKey == null) return;
        String nextDim = nextLevel.dimension().identifier().toString();

        if (!Objects.equals(nextWorldKey, worldKey)) {
            leaveWorld();
            // Capabilities can arrive before this tick notices the new world; only those from an
            // earlier connection describe the server being left.
            if (capsConnection != client.getConnection()) {
                serverCaps = null;
                capsConnection = null;
                serverDimensions.clear();
            }
            worldKey = nextWorldKey;
            level = nextLevel;
            currentDimension = nextDim;
            appliedSurfaceCacheBytes = settings.mapSurfaceCacheMb.get().longValue() * 1024L * 1024L;
            textures.setTargetBudgetBytes(appliedSurfaceCacheBytes);
        }

        if (store == null) {
            // Follow dimension changes while the store opens: loaded chunks are recorded under
            // the dimension current when it is ready.
            level = nextLevel;
            currentDimension = nextDim;
            if (storeOpening == null) {
                long capBytes = appliedSurfaceCacheBytes;
                String keyToOpen = worldKey;
                CompletableFuture<Void> waitClose = pendingClose;
                SurfaceNames.Biomes names =
                        biomeNames(nextLevel.registryAccess().lookupOrThrow(Registries.BIOME));
                // Fabric has numbered states for this server by now, and numbers them back on
                // leaving it, maybe before the store has saved everything.
                SurfaceNames.Blocks blocks = SurfaceNames.fixedBlocks();
                storeOpening =
                        CompletableFuture.supplyAsync(
                                () -> {
                                    waitClose.join();
                                    return new MapTileStore(
                                            storageRoot,
                                            keyToOpen,
                                            capBytes,
                                            Pocket.LOGGER::warn,
                                            blocks,
                                            names);
                                },
                                worldOpener);
            }
            if (!storeOpening.isDone()) return;
            CompletableFuture<MapTileStore> opened = storeOpening;
            storeOpening = null;
            try {
                store = opened.join();
            } catch (CompletionException exception) {
                Pocket.LOGGER.warn("Could not open map storage for {}", worldKey, exception);
                return;
            }
            // The store may have opened before the palette settled; draw LODs with the current.
            store.setLodSignature(SurfaceData.colorizer().signature());
            store.registerDimension(nextDim);
            recordCurrentlyLoadedChunks(client, nextLevel);
            return;
        }

        if (nextLevel != level || !Objects.equals(nextDim, currentDimension)) {
            processDirtyColumns(Long.MAX_VALUE);
            dirtyColumns.clear();
            dirtyLight.clear();
            level = nextLevel;
            currentDimension = nextDim;
            store.registerDimension(nextDim);
            recordCurrentlyLoadedChunks(client, nextLevel);
        }
    }

    private void recordCurrentlyLoadedChunks(Minecraft client, ClientLevel targetLevel) {
        if (client.player == null || !recording()) return;
        ChunkPos center = client.player.chunkPosition();
        int radius = Math.max(2, client.options.getEffectiveRenderDistance() + 2);
        ChunkTrackingView.of(center, radius)
                .forEach(
                        pos -> {
                            LevelChunk chunk =
                                    targetLevel
                                            .getChunkSource()
                                            .getChunk(pos.x(), pos.z(), ChunkStatus.FULL, false);
                            if (chunk != null) recordChunk(chunk);
                        });
    }

    private void recordChunk(LevelChunk chunk) {
        recordSurface(chunk, currentDimension, false);
        // A ceiling dimension keeps its caverns as a second map, for the caverns view.
        if (chunk.getLevel().dimensionType().hasCeiling()) {
            recordSurface(chunk, MapTileStore.cavesKey(currentDimension), true);
        }
    }

    private void recordSurface(LevelChunk chunk, String key, boolean underRoof) {
        int[] layers =
                SurfaceData.sampleLoadedChunk(
                        chunk,
                        scratchColors,
                        0,
                        scratchHeights,
                        0,
                        scratchBlocks,
                        scratchColumns,
                        0,
                        underRoof);
        ChunkPos pos = chunk.getPos();
        store.putChunk(
                key,
                pos.x(),
                pos.z(),
                scratchColors,
                0,
                scratchHeights,
                0,
                scratchBlocks,
                scratchColumns,
                0,
                layers,
                0L);
    }

    private void processDirtyColumns(long deadlineNanos) {
        if ((dirtyColumns.isEmpty() && dirtyLight.isEmpty())
                || level == null
                || store == null
                || currentDimension == null) {
            return;
        }
        Iterator<Long2ObjectOpenHashMap.Entry<long[]>> it =
                dirtyColumns.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            Long2ObjectOpenHashMap.Entry<long[]> entry = it.next();
            long chunkKey = entry.getLongKey();
            long[] mask = entry.getValue();
            it.remove();
            applyDirtyChunk(chunkKey, mask);
            if (deadlineNanos != Long.MAX_VALUE && System.nanoTime() - deadlineNanos >= 0) return;
        }
        LongIterator lit = dirtyLight.iterator();
        while (lit.hasNext()) {
            long chunkKey = lit.nextLong();
            lit.remove();
            applyLightChunk(chunkKey);
            if (deadlineNanos != Long.MAX_VALUE && System.nanoTime() - deadlineNanos >= 0) return;
        }
    }

    private void applyLightChunk(long chunkKey) {
        int cx = ChunkPos.getX(chunkKey);
        int cz = ChunkPos.getZ(chunkKey);
        LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        if (chunk == null) return;
        if (!applyLight(chunk, currentDimension)) {
            recordChunk(chunk);
        } else if (level.dimensionType().hasCeiling()) {
            String caves = MapTileStore.cavesKey(currentDimension);
            if (!applyLight(chunk, caves)) recordSurface(chunk, caves, true);
        }
    }

    /**
     * Reads the light over each column of {@code chunk} in the map under {@code key} again.
     *
     * @return {@code false} if the chunk is not saved there yet (record it whole instead)
     */
    private boolean applyLight(LevelChunk chunk, String key) {
        ChunkPos pos = chunk.getPos();
        int localIdx = MapTile.localIndex(pos.x(), pos.z());
        MapTile tile =
                store.getLoadedTile(key, MapTile.tileCoord(pos.x()), MapTile.tileCoord(pos.z()));
        if (tile == null || tile.status(localIdx) != SurfaceData.STATUS_PRESENT) return false;
        int off = tile.chunkDataOffset(localIdx);
        if (off < 0) return false;
        int beforeBytes = tile.estimatedBytes();
        boolean anyChanged = false;
        int[] columns = lightColumnsScratch;
        tile.chunkWords(localIdx, null, columns);
        for (int lz = 0; lz < SurfaceData.CHUNK_SIDE; lz++) {
            for (int lx = 0; lx < SurfaceData.CHUNK_SIDE; lx++) {
                anyChanged |=
                        SurfaceData.updateLoadedLight(
                                chunk,
                                lx,
                                lz,
                                tile.colorsArray(),
                                off,
                                tile.heightsArray(),
                                off,
                                columns,
                                0);
            }
        }
        if (anyChanged) {
            for (int i = 0; i < SurfaceData.COLUMNS; i++) tile.setColumnWord(off + i, columns[i]);
            tile.commitInPlaceChange(localIdx);
            store.markResidentDirty(key, tile, beforeBytes);
        }
        return true;
    }

    private void applyDirtyChunk(long chunkKey, long[] mask) {
        int cx = ChunkPos.getX(chunkKey);
        int cz = ChunkPos.getZ(chunkKey);
        LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        if (chunk == null) return;
        if (!applyDirtyColumns(chunk, mask, currentDimension, false)) {
            recordChunk(chunk);
        } else if (level.dimensionType().hasCeiling()) {
            String caves = MapTileStore.cavesKey(currentDimension);
            if (!applyDirtyColumns(chunk, mask, caves, true)) recordSurface(chunk, caves, true);
        }
    }

    /**
     * Updates the masked columns of {@code chunk} in the map under {@code key} in place.
     *
     * @return {@code false} if the chunk is not saved there yet (record it whole instead)
     */
    private boolean applyDirtyColumns(
            LevelChunk chunk, long[] mask, String key, boolean underRoof) {
        ChunkPos pos = chunk.getPos();
        int tx = MapTile.tileCoord(pos.x());
        int tz = MapTile.tileCoord(pos.z());
        int localIdx = MapTile.localIndex(pos.x(), pos.z());
        MapTile tile = store.getLoadedTile(key, tx, tz);
        if (tile == null || tile.status(localIdx) != SurfaceData.STATUS_PRESENT) return false;
        int off = tile.chunkDataOffset(localIdx);
        if (off < 0) return false;
        int beforeBytes = tile.estimatedBytes();
        boolean anyChanged = false;
        SurfaceData.Column sample = scratchColumn;
        for (int word = 0; word < 4; word++) {
            long bits = mask[word];
            while (bits != 0L) {
                int bit = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int idx = (word << 6) | bit;
                SurfaceData.sampleLoadedColumn(chunk, idx & 15, idx >>> 4, underRoof, sample);
                anyChanged |= tile.updateColumn(localIdx, idx, sample);
            }
        }
        if (anyChanged) {
            tile.commitInPlaceChange(localIdx);
            store.markResidentDirty(key, tile, beforeBytes);
        }
        return true;
    }
}
