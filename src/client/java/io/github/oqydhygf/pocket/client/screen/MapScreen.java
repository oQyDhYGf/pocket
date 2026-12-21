package io.github.oqydhygf.pocket.client.screen;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.Map3DStream;
import io.github.oqydhygf.pocket.client.map.MapChunkSelection;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.map.MapHatch;
import io.github.oqydhygf.pocket.client.map.MapHeatmap;
import io.github.oqydhygf.pocket.client.map.MapLighting;
import io.github.oqydhygf.pocket.client.map.MapTileTextures;
import io.github.oqydhygf.pocket.client.mixin.GuiGraphicsExtractorAccessor;
import io.github.oqydhygf.pocket.client.render.Map3DRenderState;
import io.github.oqydhygf.pocket.client.render.Map3DRenderer;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.PendingRuns;
import io.github.oqydhygf.pocket.client.waypoint.MarkerIcons;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointClientService;
import io.github.oqydhygf.pocket.client.waypoint.WaypointRenderer;
import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.map.MapPayloads;
import io.github.oqydhygf.pocket.map.MapTile;
import io.github.oqydhygf.pocket.map.MapTileStore;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.text.UiText;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Util;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

/**
 * Full-screen world map with smooth pan, cursor-centered zoom, LOD pyramid rendering, coarse tile
 * fallback during async loads, pan-direction prefetching, player marker, cursor coordinates,
 * per-dimension switching, and GPU-resident 3D voxel orbit view.
 */
public final class MapScreen extends Screen {
    // The zoom range is a setting: from 1/128 px per block (LOD 7) up to 128.
    private static final double MAX_WORLD_COORD = 30_000_000.0;
    private static final double MIN_ORBIT_PITCH = Math.toRadians(-85.0);
    private static final double MAX_ORBIT_PITCH = Math.toRadians(88.0);
    private static final double MIN_ORBIT_DISTANCE = 16.0;
    private static final double MAX_ORBIT_DISTANCE = 512.0;
    private static final double SMOOTH_RATE = 14.0;
    private static final double DEFAULT_PITCH = Math.toRadians(45.0);
    private static final double KEY_RAMP_RATE = 8.0;

    /** How fast the 3D focus eases toward the ground height while following it. */
    private static final double TERRAIN_FOLLOW_RATE = 5.0;

    /** 3D orbit turn and tilt per pixel dragged. */
    private static final double ORBIT_RADIANS_PER_PIXEL = 0.01;

    /** How long the switch between the flat map and the 3D view takes. */
    private static final double TRANSITION_SECONDS = 0.9;

    /**
     * Field of view at the flat-map end of a switch, in degrees: narrow enough that blocks at any
     * height land within a fraction of a pixel of where the flat map draws them.
     */
    private static final double FLAT_FOV_DEGREES = 0.2;

    // Along a switch (0 = flat map, 1 = 3D): the 3D view fades in over the flat map until
    // FADE_3D_END, the camera starts to rise at RISE_START, and the flat map around the 3D area
    // fades out by FLAT_FADE_END.
    private static final double FADE_3D_END = 0.25;
    private static final double RISE_START = 0.12;
    private static final double FLAT_FADE_END = 0.5;

    private static final int CANVAS_BG = 0xFF101215;

    private static final int CLICK_SLOP = 4;

    // A right press in 3D pans only once it is clearly a drag: held this long or moved this far
    // past the click slop. Quicker, shorter ones are clicks, even with the mouse moving.
    private static final long RIGHT_DRAG_NANOS = 200_000_000L;
    private static final int RIGHT_DRAG_SLOP = 24;
    // The chunk outlined in the last frame, if any (tests).
    private boolean outlineShown;
    private int outlinedChunkX;
    private int outlinedChunkZ;
    // The single pixels the selection washed this frame, far out where chunks share them.
    private final LongOpenHashSet selectionPixels = new LongOpenHashSet();

    private static final int LEGEND_WIDTH = 168;
    private static final int LEGEND_PAD = 6;

    /** Height of each line of the empty legend's message. */
    private static final int LEGEND_LINE = 10;

    private static final int LEGEND_PICKER_Y = 18;
    private static final long HINT_NANOS = 7_000_000_000L;

    /** Darkening laid over the map while the heatmap is on. */
    private static final int HEAT_DIM = 0x8A0C0C0E;

    /**
     * On the 2D map a waypoint's tag shows only for the pin nearest the cursor, within this many
     * GUI pixels of its head.
     */
    private static final double NAME_RANGE = 10.0;

    /** While zoomed out, pending changes reach the downsampled levels at most this often... */
    private static final long LOD_NUDGE_NANOS = 1_000_000_000L;

    /** ...saving up to this many changed tiles each time. */
    private static final int LOD_NUDGE_TILES = 32;

    /**
     * Up to this level, a downsampled tile built before recent changes has them drawn over it (at
     * most 16 level-0 tiles each); further out, it waits for its rebuild.
     */
    private static final int MAX_STALE_OVERLAY_LEVEL = 2;

    private long lastLodNudgeNanos;

    private static final class ViewState {
        double centerX;
        double centerZ;
        double logZoom = 0.0; // 1 px per block
    }

    private static final Map<String, ViewState> savedViews = new LinkedHashMap<>();
    // Heatmap choice lasts for the session, like the view.
    private static boolean heatmapOn;
    private static String heatmapScan;
    // How fast the 2D map's darkness moves toward night or day, per second (0 day, 1 night).
    private static final double DARKNESS_RATE = 2.0;

    /** The map that may hold a heatmap image and 3D requests, until it is left for good. */
    private static MapScreen live;

    /** Closed worlds so far, so a map kept from an earlier world is never shown again. */
    private static int worldsClosed;

    private final int world = worldsClosed;
    private final Screen parent;

    private String dimension;
    private double viewCenterX;
    private double viewCenterZ;
    private double targetCenterX;
    private double targetCenterZ;
    private double viewLogZoom;
    private double targetLogZoom;
    private double anchorWorldX;
    private double anchorWorldZ;
    private double anchorScreenX;
    private double anchorScreenY;
    private boolean hasZoomAnchor;
    private double panVelX;
    private double panVelZ;
    private long lastFrameNanos;
    // The darkness shown, easing toward targetDarkness(); NaN until the first frame sets it.
    private double shownDarkness = Double.NaN;
    private long lastViewMoveNanos;
    private boolean dragging;

    private Button modeButton;
    // Whether the caverns were shown when the setting was last applied.
    private boolean cavernsApplied;
    private MapToolButton heatmapTool;
    // Shown only when the server can sync the map; the tools are laid out again when that changes.
    private boolean syncShown;
    private Button heatScanPicker;
    private boolean legendHasPicker;
    // Refreshes that finished before this map last looked, so each one is announced once.
    private int refreshesSeen =
            PocketClient.map() == null ? 0 : PocketClient.map().refreshesFinished();
    // The field to type coordinates to go to, beside the tools while it is open (below them when
    // the bar has no room), and what was last typed in it.
    private boolean goToOpen;
    private String goToDraft = "";
    private PocketEditBox goToField;
    private boolean goToBelow;
    private boolean focusGoTo;
    private long entered3DNanos;

    /** Opacity the 2D map draws with: below 1 only while switching to or from 3D. */
    private float mapAlpha = 1.0F;

    private final MapHeatmap heatmap = new MapHeatmap();
    private final MapHatch hatch = new MapHatch();
    private final MapDetailLayer detail = new MapDetailLayer();
    // The level of the image pyramid shown last frame (see MapLevels).
    private int shownLevel;
    // Whether the view is currently sweeping across levels in a fast zoom.
    private boolean zoomSweeping;

    // How far (in log2 of the zoom) the view must still be from where it is zooming to for the
    // levels it passes on the way not to be read.
    private static final double SWEEP_ZOOM = 0.35;
    private List<BlockScanner.HeatScan> heatScans = List.of();
    private MapContextMenu contextMenu;
    private boolean mode3D;
    // Store key of this dimension's caverns map (see surfaceKey()).
    private String cavesKey;
    // Left (closed or replaced) since it was last shown: the menu can show it again later.
    private boolean left;
    private double tilt3D; // 0.0 = flat 2D, 1.0 = tilted 3D orbit
    private double heldTransition = Double.NaN;
    private double orbitYaw = Math.toRadians(35.0);
    private double targetOrbitYaw = Math.toRadians(35.0);
    private double orbitPitch = Math.toRadians(45.0);
    private double targetOrbitPitch = Math.toRadians(45.0);
    private double orbitDistance = 96.0;
    private double targetOrbitDistance = 96.0;
    private double focusY = 64.0;
    private double targetFocusY = 64.0;
    private Drag drag = Drag.NONE;
    private int pressButton = -1;
    private double pressX;
    private double pressY;
    private long pressNanos;
    private boolean pressDragged;
    // A right drag on the flat map selects the area between the chunk it started on and the chunk
    // under the cursor, replacing the selection: the first corner, and the other as last selected.
    private int pressChunkX;
    private int pressChunkZ;
    private int selectChunkX;
    private int selectChunkZ;
    private boolean selectStarted;
    // Whether this drag has said that its area stopped growing at the most an area spans.
    private boolean selectCapShown;
    // Where the cursor last dragged to: the area follows it once a frame, not on every event.
    private double selectCursorX;
    private double selectCursorY;
    // Where the last press that stayed a click (not a drag) was, for double clicks.
    private double lastClickX = Double.NaN;
    private double lastClickY;
    private boolean lastClickOpenedMenu;

    /** Whether the focused control was reached with Tab or arrows rather than a click. */
    private boolean keyboardFocus;

    private static final long NOTICE_NANOS = 2_000_000_000L;
    private String notice;
    private long noticeUntilNanos;

    private long lastDragNanos;
    private double dragVelX;
    private double dragVelZ;
    private double glideX;
    private double glideZ;
    private boolean followTerrain = true;
    private final double[] groundSamples = new double[25];
    private final double[] keyMotion = new double[4];
    private List<String> dimIds = List.of();
    private List<String> dimLabels = List.of();
    private final Map<String, ItemStack> dimensionIcons = new HashMap<>();
    private int modeTooltipState = -1;
    private int modeTooltipArea = -1;
    // The 3D camera's view-projection and the camera it was built for.
    private final Matrix4f viewProjection = new Matrix4f();
    private final Vector4f projectScratch = new Vector4f();
    private float projectedW;
    private float projectedH;
    private float projectedDist = Float.NaN;
    private float projectedPitch;
    private float projectedYaw;
    private float projectedFov;

    public MapScreen(Screen parent) {
        super(UiText.component("Map"));
        this.parent = parent;
    }

    public static void open(Minecraft client, Screen parent) {
        if (client.player == null) return;
        // Areas the server could not read or had not generated are asked about again.
        if (PocketClient.map() != null) PocketClient.map().forgetBackoffs();
        client.gui.setScreen(new MapScreen(parent));
    }

    public static void worldClosed() {
        savedViews.clear();
        heatmapScan = null;
        worldsClosed++;
        if (live != null) live.release();
    }

    /** Whether this map belongs to a world that has since been closed. */
    boolean fromClosedWorld() {
        return world != worldsClosed;
    }

    /** Readable name of a dimension, such as "The Nether". */
    public static String dimensionName(String id) {
        return UiText.text(dimensionLabel(id));
    }

    /** Switches to a waypoint's dimension and centers the map on it. */
    public void focusOn(Waypoint waypoint) {
        if (!Objects.equals(waypoint.dimension(), dimension)) {
            selectDimension(waypoint.dimension(), false);
            if (minecraft != null) rebuildWidgets();
        }
        targetCenterX = clampCoord(waypoint.x() + 0.5);
        targetCenterZ = clampCoord(waypoint.z() + 0.5);
        targetFocusY = waypoint.y();
        hasZoomAnchor = false;
        lastViewMoveNanos = System.nanoTime();
    }

    void setHeatmapForTest(boolean on) {
        heatmapOn = on;
        heatmap.invalidate();
    }

    /** Sets the 2D map's time and shows it at once, without easing into it (tests). */
    void setTimeForTest(String time) {
        PocketClient.settings().mapTime.edit(time);
        shownDarkness = Double.NaN;
    }

    /** The darkness the 2D map is drawn at now, 0 (day) to 1 (night) (tests). */
    float darknessForTest() {
        updateDarkness(0.0);
        return darkness();
    }

    /** Opens the right-click menu at a map position, as a click there would (tests). */
    void openContextMenuForTest(double mouseX, double mouseY) {
        openContextMenu(mouseX, mouseY);
    }

    public boolean contextMenuOpen() {
        return contextMenu != null;
    }

    public boolean is3DMode() {
        return mode3D;
    }

    public boolean mode3DButtonActive() {
        return modeButton != null && modeButton.active;
    }

    void setMode3DForTest(boolean enable) {
        if (enable && canEnable3D()) {
            enter3D();
        } else if (!enable && mode3D) {
            leave3D();
        }
        updateModeButton();
    }

    void orbitForTest(float dYaw, float dPitch) {
        targetOrbitYaw += dYaw;
        orbitYaw = targetOrbitYaw;
        targetOrbitPitch = Math.clamp(targetOrbitPitch + dPitch, MIN_ORBIT_PITCH, MAX_ORBIT_PITCH);
        orbitPitch = targetOrbitPitch;
    }

    /** Pans the 3D view as dragging by (dx, dy) would, and returns the focus (x, y, z). */
    double[] pan3DForTest(double dx, double dy) {
        pan3D(dx, dy);
        return new double[] {viewCenterX, focusY, viewCenterZ};
    }

    /** The dimension the map shows. */
    public String viewedDimension() {
        return dimension;
    }

    /**
     * Where the view is headed and how it is shown (tests): its target center x and z, its target
     * zoom, the zoom drawn now, and how far it is tilted into 3D.
     */
    double[] viewForTest() {
        return new double[] {targetCenterX, targetCenterZ, targetLogZoom, viewLogZoom, tilt3D};
    }

    /** The open menu's row labels, top first, or none without a menu (tests). */
    List<String> contextMenuLabelsForTest() {
        return contextMenu == null ? List.of() : contextMenu.labels();
    }

    /** The middle of the open menu's row labeled {@code label}, in GUI pixels, or null (tests). */
    int[] contextMenuRowForTest(String label) {
        return contextMenu == null ? null : contextMenu.rowCenter(label);
    }

    /**
     * The chunk outlined under the cursor (or at a selected area's far corner), or null (tests).
     */
    int[] outlinedChunkForTest() {
        return outlineShown ? new int[] {outlinedChunkX, outlinedChunkZ} : null;
    }

    /** The notice shown last, or null before any (tests). */
    String noticeForTest() {
        return notice;
    }

    /** The selection readout as shown, or an empty string without a selection (tests). */
    String selectionReadoutForTest() {
        return String.join(" ", selectionReadout());
    }

    /** Where a world column is on the 2D map, in GUI pixels (tests). */
    double[] screenPosForTest(double x, double z) {
        return screenPos(x, 0, z);
    }

    /** Where a world point is on screen, in GUI pixels, or null behind the 3D camera (tests). */
    double[] screenPosForTest(double x, double y, double z) {
        return screenPos(x, y, z);
    }

    /** Holds the 3D view's focus at height {@code y}, whatever the ground there (tests). */
    void setFocusYForTest(double y) {
        focusY = targetFocusY = y;
        followTerrain = false;
    }

    /** Where a waypoint's spot is on screen, in GUI pixels, or null when off view (tests). */
    double[] waypointScreenPosForTest(Waypoint waypoint) {
        return waypointScreenPos(waypoint);
    }

    /** Store key of the map drawn (tests): the dimension's top or its caverns. */
    String surfaceKeyForTest() {
        return surfaceKey();
    }

    /** Shows the caverns or the roof, as the setting does once the map is shown again (tests). */
    void setCavernsForTest(boolean on) {
        PocketClient.settings().mapCaverns.edit(Boolean.toString(on));
        applyCavernsSetting();
    }

    /** Holds a 2D/3D switch at {@code progress} (0 = flat map, 1 = 3D), or lets it run (NaN). */
    void holdTransitionForTest(double progress) {
        heldTransition = progress;
    }

    /** Programmatically moves the map view (used by game tests). */
    public void setViewImmediate(double cx, double cz, double logZoom) {
        viewCenterX = targetCenterX = clampCoord(cx);
        viewCenterZ = targetCenterZ = clampCoord(cz);
        viewLogZoom = targetLogZoom = Math.clamp(logZoom, minLogZoom(), maxLogZoom());
        hasZoomAnchor = false;
        lastViewMoveNanos = System.nanoTime();
    }

    public void panByBlocks(double dx, double dz) {
        targetCenterX = clampCoord(targetCenterX + dx);
        targetCenterZ = clampCoord(targetCenterZ + dz);
        viewCenterX = clampCoord(viewCenterX + dx);
        viewCenterZ = clampCoord(viewCenterZ + dz);
        panVelX = dx;
        panVelZ = dz;
        hasZoomAnchor = false;
        lastViewMoveNanos = System.nanoTime();
    }

    @Override
    public void added() {
        if (parent instanceof PocketSettingsScreen hub) hub.remember(this);
        // Only one map is shown at a time; another one left open under a closed overlay lets go.
        if (live != null && live != this) live.release();
        live = this;
        if (minecraft != null && minecraft.level != null) {
            String curDim = minecraft.level.dimension().identifier().toString();
            if (dimension == null) {
                selectDimension(curDim, true);
            } else if (left) {
                // Shown again later (the menu reopens its last tab): open where the player is.
                selectDimension(curDim, false);
            }
        }
        left = false;
        MapTileStore store = PocketClient.map() == null ? null : PocketClient.map().store();
        if (store != null) {
            store.saveDirtyAsync(8);
            // Zoomed-out views read the LOD pyramid; bring it up to date now.
            store.rebuildLodsNow();
        }
    }

    @Override
    protected void init() {
        contextMenu = null;
        AppTabs.add(this::addRenderableWidget, AppTabs.Tab.MAP, parent);
        if (dimension == null && minecraft != null && minecraft.level != null) {
            selectDimension(minecraft.level.dimension().identifier().toString(), true);
        }
        rebuildDimensionChoices();

        // Top left: where you are looking (dimension) and how (2D or 3D).
        int barY = PocketStyle.BAR + 6;
        int x = 8;
        int dimWidth = Math.clamp(maxLabelWidth(dimLabels) + 26 + 18, 100, 160);
        String currentLabel = dimensionLabel(dimension);
        addRenderableWidget(
                CategoryDropdownScreen.button(
                        this,
                        UiText.mark("Dimension"),
                        dimLabels,
                        currentLabel,
                        this::chooseDimensionLabel,
                        x,
                        barY,
                        dimWidth,
                        this::dimensionIcon));
        x += dimWidth + 4;

        Component modeLabel = UiText.component("3D");
        int modeWidth = Math.max(44, font.width(modeLabel) + 16);
        modeButton =
                addRenderableWidget(
                        PocketStyle.button(modeLabel, button -> toggle3D())
                                .bounds(x, barY, modeWidth, PocketStyle.CONTROL_HEIGHT)
                                .build());
        PocketStyle.selected(modeButton, () -> mode3D);

        // Top right: tools that act on the map. Rightmost first, so they never shift.
        int toolX = width - 8 - MapToolButton.WIDTH;
        heatmapTool =
                addRenderableWidget(
                        MapToolButton.toggle(
                                toolX,
                                barY,
                                MapToolButton.HEATMAP,
                                UiText.component("Scan heatmap"),
                                UiText.component(
                                        "Shade the 2D map by how many blocks your saved scans found in each area."),
                                button -> {
                                    heatmapOn = !heatmapOn;
                                    // Turning it off frees the texture and the scanner's counts.
                                    if (heatmapOn) heatmap.invalidate();
                                    else heatmap.close();
                                    rebuildWidgets();
                                }));
        heatmapTool.setSelected(() -> heatmapOn);
        toolX -= MapToolButton.WIDTH;
        addRenderableWidget(
                MapToolButton.action(
                        toolX,
                        barY,
                        MapToolButton.WAYPOINTS,
                        UiText.component("Waypoints"),
                        UiText.component(
                                "List, edit and share waypoints. Right-click the map to add one."),
                        button -> minecraft.gui.setScreen(new WaypointsScreen(this))));
        toolX -= MapToolButton.WIDTH;
        addRenderableWidget(
                MapToolButton.action(
                        toolX,
                        barY,
                        MapToolButton.LOCATE,
                        UiText.component("Center on player"),
                        UiText.component("Center the map on your current position and dimension."),
                        button -> centerOnPlayer()));
        toolX -= MapToolButton.WIDTH;
        MapToolButton goToTool =
                addRenderableWidget(
                        MapToolButton.toggle(
                                toolX,
                                barY,
                                MapToolButton.GO_TO,
                                UiText.component("Go to coordinates"),
                                UiText.component(
                                        "Type coordinates to center the map on, as X Z or X Y Z."),
                                button -> toggleGoTo()));
        goToTool.setSelected(() -> goToOpen);
        syncShown = syncAvailable();
        if (syncShown) {
            toolX -= MapToolButton.WIDTH;
            MapToolButton syncTool =
                    addRenderableWidget(
                            MapToolButton.toggle(
                                    toolX,
                                    barY,
                                    MapToolButton.SYNC,
                                    UiText.component("Sync map"),
                                    UiText.component(
                                            "Download every chunk the server has saved in this dimension that your map is missing or has outdated. Keeps running when the map is closed. Press again to stop; the next sync picks up where it left off. Turn on Fast map sync in the settings to go as fast as the server allows."),
                                    button -> toggleSync()));
            syncTool.setSelected(this::syncRunning);
        }
        addGoToField(barY, x + modeWidth + 8);

        // Bottom left, above the coordinates: the heatmap's legend, with its scan picker.
        heatScans = currentHeatScans();
        legendHasPicker = heatmapOn && heatScans.size() > 1;
        if (legendHasPicker) {
            List<String> choices = new ArrayList<>();
            choices.add(UiText.mark("All scans"));
            String selected = UiText.mark("All scans");
            for (int i = 0; i < heatScans.size(); i++) {
                String label = heatScanLabel(i);
                choices.add(label);
                if (heatScans.get(i).id().equals(heatmapScan)) selected = label;
            }
            int[] legend = legendBounds();
            heatScanPicker =
                    addRenderableWidget(
                            CategoryDropdownScreen.button(
                                    this,
                                    UiText.mark("Heatmap scans"),
                                    choices,
                                    selected,
                                    this::chooseHeatScan,
                                    legend[0] + LEGEND_PAD,
                                    legend[1] + LEGEND_PICKER_Y,
                                    legend[2] - LEGEND_PAD * 2));
            heatScanPicker.visible = legendShown();
        } else {
            heatScanPicker = null;
        }

        modeTooltipState = -1;
        updateModeButton();
        applyCavernsSetting();
        lastFrameNanos = System.nanoTime();
    }

    private List<BlockScanner.HeatScan> currentHeatScans() {
        BlockScanner scans = PocketClient.scans();
        if (scans == null || dimension == null || minecraft == null) return List.of();
        if (!scans.available(minecraft)) return List.of();
        return scans.scansIn(dimension);
    }

    private String heatScanLabel(int index) {
        String query = heatScans.get(index).query();
        String label = query == null || query.isBlank() ? UiText.text("Scan") : query;
        if (label.length() > 32) label = label.substring(0, 31) + "…";
        return UiText.format("%s. %s", index + 1, label);
    }

    private void chooseHeatScan(String label) {
        heatmapScan = null;
        for (int i = 0; i < heatScans.size(); i++) {
            if (heatScanLabel(i).equals(label)) heatmapScan = heatScans.get(i).id();
        }
        heatmap.invalidate();
        rebuildWidgets();
    }

    @Override
    public void tick() {
        super.tick();
        if (dimensionsChanged() || syncAvailable() != syncShown) {
            rebuildWidgets();
        }
        // Only drive 2D fill/refresh requests when actually viewing in 2D mode.
        if (!mode3D) {
            driveServerRequests();
        }
    }

    private boolean dimensionsChanged() {
        LinkedHashSet<String> current = collectDimensionIds();
        return current.size() != dimIds.size() || !current.containsAll(dimIds);
    }

    private LinkedHashSet<String> collectDimensionIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (minecraft != null && minecraft.level != null) {
            ids.add(minecraft.level.dimension().identifier().toString());
        }
        MapClientService map = PocketClient.map();
        if (map != null) {
            ids.addAll(map.knownDimensions());
        }
        if (dimension != null) ids.add(dimension);
        return ids;
    }

    private void driveServerRequests() {
        MapClientService map = PocketClient.map();
        if (map == null || minecraft == null || dimension == null) return;
        double ppb = Math.pow(2.0, viewLogZoom);
        int top = mapTop();
        double halfW = width * 0.5 / ppb;
        double halfH = (height - top) * 0.5 / ppb;
        int minCx = Math.floorDiv((int) Math.floor(viewCenterX - halfW), 16);
        int maxCx = Math.floorDiv((int) Math.floor(viewCenterX + halfW), 16);
        int minCz = Math.floorDiv((int) Math.floor(viewCenterZ - halfH), 16);
        int maxCz = Math.floorDiv((int) Math.floor(viewCenterZ + halfH), 16);
        map.updateViewport(
                minecraft,
                surfaceKey(),
                minCx,
                maxCx,
                minCz,
                maxCz,
                viewCenterX / 16.0,
                viewCenterZ / 16.0,
                lastViewMoveNanos);
    }

    @Override
    public void onClose() {
        // Back to the game (or wherever the menu was opened from), not to the previous tab.
        if (parent instanceof PocketSettingsScreen hub) hub.exit();
        else minecraft.gui.setScreen(parent);
    }

    @Override
    public void removed() {
        // Whether the map is left (Esc, a tab, teleport, chat, death...) or only covered by a
        // screen that draws it and comes back (a dropdown, the waypoint list or editor) is known
        // once the next screen is set.
        minecraft.schedule(this::leaveUnlessCovered);
        super.removed();
    }

    /**
     * A screen drawn over this map has been removed. When it went anywhere but back to the map (the
     * waypoint list teleports, or opens chat), the map is left too, as if it had been closed.
     */
    void coverRemoved() {
        minecraft.schedule(this::leaveUnlessCovered);
    }

    private void leaveUnlessCovered() {
        Screen shown = minecraft.gui.screen();
        if (shown != null && OverlayScreen.root(shown) == this) {
            return;
        }
        contextMenu = null;
        if (!fromClosedWorld()) {
            if (mode3D) sync2DZoomFrom3D();
            saveCurrentView();
        }
        release();
        left = true;
    }

    /** Lets go of what only a shown map needs; it is all built again when shown. */
    private void release() {
        heatmap.close();
        hatch.close();
        detail.release();
        if (live != this) return;
        live = null;
        MapClientService map = PocketClient.map();
        if (map != null) {
            map.voxelStream().cancelRequests();
            // No view to read tiles for: all that are asked for are read, in turn.
            MapTileStore store = map.store();
            if (store != null) store.setViewport(null);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /**
     * MapScreen draws a completely opaque canvas and top bar, so skip vanilla's full-screen world
     * blur and menu background passes.
     */
    @Override
    public void extractBackground(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {}

    private void rebuildDimensionChoices() {
        dimIds = new ArrayList<>(collectDimensionIds());
        dimLabels = new ArrayList<>(dimIds.size());
        for (String id : dimIds) {
            dimLabels.add(dimensionLabel(id));
        }
    }

    private void chooseDimensionLabel(String label) {
        for (int i = 0; i < dimLabels.size(); i++) {
            if (dimLabels.get(i).equals(label)) {
                selectDimension(dimIds.get(i), false);
                rebuildWidgets();
                return;
            }
        }
    }

    public void selectDimension(String nextDimension, boolean initial) {
        if (nextDimension == null) return;
        if (!initial && Objects.equals(nextDimension, dimension)) return;
        if (mode3D) sync2DZoomFrom3D();
        saveCurrentView();
        dimension = nextDimension;
        cavesKey = MapTileStore.cavesKey(nextDimension);
        ViewState state = savedViews.get(nextDimension);
        if (state != null) {
            viewCenterX = targetCenterX = clampCoord(state.centerX);
            viewCenterZ = targetCenterZ = clampCoord(state.centerZ);
            viewLogZoom = targetLogZoom = Math.clamp(state.logZoom, minLogZoom(), maxLogZoom());
        } else if (minecraft != null
                && minecraft.player != null
                && minecraft.level != null
                && nextDimension.equals(minecraft.level.dimension().identifier().toString())) {
            viewCenterX = targetCenterX = clampCoord(minecraft.player.getX());
            viewCenterZ = targetCenterZ = clampCoord(minecraft.player.getZ());
            viewLogZoom = targetLogZoom = Math.clamp(0.0, minLogZoom(), maxLogZoom());
        } else {
            viewCenterX = targetCenterX = 0.0;
            viewCenterZ = targetCenterZ = 0.0;
            viewLogZoom = targetLogZoom = Math.clamp(0.0, minLogZoom(), maxLogZoom());
        }
        updateFocusYForCenter(true);
        applyRoofCutSetting();
        hasZoomAnchor = false;
        panVelX = 0;
        panVelZ = 0;
        lastViewMoveNanos = System.nanoTime();
    }

    private void saveCurrentView() {
        if (dimension == null) return;
        ViewState state = savedViews.computeIfAbsent(dimension, ignored -> new ViewState());
        state.centerX = targetCenterX;
        state.centerZ = targetCenterZ;
        state.logZoom = targetLogZoom;
    }

    private void centerOnPlayer() {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) return;
        String playerDim = minecraft.level.dimension().identifier().toString();
        if (!playerDim.equals(dimension)) {
            selectDimension(playerDim, false);
            rebuildWidgets();
        }
        targetCenterX = clampCoord(minecraft.player.getX());
        targetCenterZ = clampCoord(minecraft.player.getZ());
        targetFocusY = minecraft.player.getY();
        hasZoomAnchor = false;
        lastViewMoveNanos = System.nanoTime();
    }

    private void updateFocusYForCenter(boolean immediate) {
        double nextY = 64.0;
        double ground = groundHeightNear(viewCenterX, viewCenterZ);
        if (!Double.isNaN(ground)) {
            nextY = ground;
        } else if (minecraft != null
                && minecraft.player != null
                && minecraft.level != null
                && Objects.equals(dimension, minecraft.level.dimension().identifier().toString())) {
            nextY = minecraft.player.getY();
        }
        targetFocusY = nextY;
        if (immediate) focusY = nextY;
    }

    private boolean isCeilingDimension() {
        if (dimension == null) return false;
        if (minecraft != null
                && minecraft.level != null
                && dimension.equals(minecraft.level.dimension().identifier().toString())) {
            return minecraft.level.dimensionType().hasCeiling();
        }
        return "minecraft:the_nether".equals(dimension);
    }

    /** Whether the caverns under this dimension's roof are shown instead of the roof. */
    private boolean showCaverns() {
        return PocketClient.settings().mapCaverns.get() && isCeilingDimension();
    }

    /** Store key of the map shown: the dimension's caverns or its top. */
    private String surfaceKey() {
        return cavesKey != null && showCaverns() ? cavesKey : dimension;
    }

    /**
     * How dark the 2D map should be, 0 (day) to 1 (night): as the settings say, or following the
     * time of day where the player is, when the map shows that dimension.
     */
    private double targetDarkness() {
        String time = PocketClient.settings().mapTime.get();
        if (PocketSettings.MAP_TIME_NIGHT.equals(time)) return 1.0;
        if (PocketSettings.MAP_TIME_DAY.equals(time)) return 0.0;
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null || !level.dimension().identifier().toString().equals(dimension)) {
            return 0.0;
        }
        return MapLighting.worldDarkness(level);
    }

    /** Eases the shown darkness toward its target, {@code dt} seconds after the last frame. */
    private void updateDarkness(double dt) {
        double target = targetDarkness();
        if (Double.isNaN(shownDarkness)) {
            shownDarkness = target;
        } else {
            double step = DARKNESS_RATE * dt;
            shownDarkness += Math.clamp(target - shownDarkness, -step, step);
        }
    }

    /** The darkness the 2D map is drawn at: the shown darkness, at its stage. */
    private float darkness() {
        return Double.isNaN(shownDarkness) ? 0.0f : MapLighting.stage((float) shownDarkness);
    }

    /** Applies the caverns setting, which may have changed on the settings tab. */
    private void applyCavernsSetting() {
        boolean caverns = showCaverns();
        if (caverns != cavernsApplied) {
            cavernsApplied = caverns;
            updateFocusYForCenter(false);
        }
        applyRoofCutSetting();
    }

    /**
     * The top of the roofed part of this dimension (Y 127 in The Nether), above which the 3D view
     * cuts each column down to its caverns, or {@link Integer#MAX_VALUE} for no cut.
     */
    private int roofTop() {
        if (!showCaverns()) return Integer.MAX_VALUE;
        int minY = 0;
        int maxY = 255;
        int logicalHeight = 128;
        if (minecraft != null
                && minecraft.level != null
                && dimension.equals(minecraft.level.dimension().identifier().toString())) {
            minY = minecraft.level.getMinY();
            maxY = minecraft.level.getMaxY();
            logicalHeight = minecraft.level.dimensionType().logicalHeight();
        }
        // As the 2D caverns view samples it.
        return Math.min(maxY, minY + logicalHeight - 1);
    }

    private void applyRoofCutSetting() {
        MapClientService map = PocketClient.map();
        if (map != null) {
            map.voxelStream().setRoofCut(roofTop());
        }
    }

    private void toggle3D() {
        if (mode3D) {
            leave3D();
            updateModeButton();
            return;
        }
        if (canEnable3D()) {
            enter3D();
            updateModeButton();
        }
    }

    private void enter3D() {
        mode3D = true;
        entered3DNanos = System.nanoTime();
        // Start straight down at exactly the 2D map's scale, so the switch begins seamlessly.
        double maxAllowedDist = maxOrbitDistanceForArea(currentMax3DArea());
        orbitDistance =
                targetOrbitDistance =
                        Math.clamp(
                                orbitDistanceForZoom(viewLogZoom),
                                MIN_ORBIT_DISTANCE,
                                Math.min(MAX_ORBIT_DISTANCE, maxAllowedDist));
        followTerrain = true;
        updateFocusYForCenter(true);
        orbitYaw = targetOrbitYaw = 0.0;
        orbitPitch = targetOrbitPitch = DEFAULT_PITCH;
        glideX = 0;
        glideZ = 0;
        applyRoofCutSetting();
    }

    private void leave3D() {
        mode3D = false;
        MapClientService map = PocketClient.map();
        if (map != null) map.voxelStream().cancelRequests();
        sync2DZoomFrom3D();
        glideX = 0;
        glideZ = 0;
        hasZoomAnchor = false;
    }

    /** Tangent of half the 3D view's vertical field of view. */
    private static double halfFovTan() {
        return Math.tan(Math.toRadians(Map3DRenderer.FOV_DEGREES) * 0.5);
    }

    /** The 3D distance at which looking straight down shows what the 2D map shows at a zoom. */
    private double orbitDistanceForZoom(double logZoom) {
        double visibleBlocks = Math.max(1, height - mapTop()) / Math.pow(2.0, logZoom);
        return visibleBlocks / (2.0 * halfFovTan());
    }

    /** The farthest the 2D map zooms out (log2 of pixels per block), from the settings. */
    private static double minLogZoom() {
        return Math.log(Math.clamp(PocketClient.settings().mapMinZoom.get(), 1.0 / 128, 1.0))
                / Math.log(2.0);
    }

    /** The closest the 2D map zooms in (log2 of pixels per block), from the settings. */
    private static double maxLogZoom() {
        return Math.log(Math.clamp(PocketClient.settings().mapMaxZoom.get(), 1.0, 128.0))
                / Math.log(2.0);
    }

    private void sync2DZoomFrom3D() {
        double visibleBlocks = Math.max(8.0, orbitDistance * 2.0 * halfFovTan());
        double ppb = Math.max(1, height - mapTop()) / visibleBlocks;
        viewLogZoom =
                targetLogZoom =
                        Math.clamp(Math.log(ppb) / Math.log(2.0), minLogZoom(), maxLogZoom());
    }

    private int currentMax3DArea() {
        MapClientService map = PocketClient.map();
        MapPayloads.Capabilities caps = map == null ? null : map.serverCapabilities();
        return caps == null ? 256 : Math.max(1, caps.max3DAreaChunks());
    }

    private static int max3DRadius(int maxAreaChunks) {
        return Math.max(0, (int) Math.floor((Math.sqrt(maxAreaChunks) - 1.0) * 0.5));
    }

    private static int orbitChunkRadius(double distance, int maxAreaChunks) {
        double groundHalfBlocks = distance * 0.65;
        int raw = (int) Math.ceil(groundHalfBlocks / 16.0);
        return maxAreaChunks < 9 ? Math.max(0, raw - 1) : Math.max(1, raw);
    }

    /** Largest orbit distance whose 3D chunk box fits within {@code maxAreaChunks}. */
    private static double maxOrbitDistanceForArea(int maxAreaChunks) {
        if (maxAreaChunks < 9) return 24.0;
        int maxRadius = max3DRadius(maxAreaChunks);
        return Math.max(MIN_ORBIT_DISTANCE, (maxRadius * 16.0) / 0.65 - 0.5);
    }

    private long visibleChunkCount(double dist3D, int maxAreaChunks) {
        if (mode3D) {
            long r = orbitChunkRadius(dist3D, maxAreaChunks);
            long side = 2L * r + 1L;
            return side * side;
        }
        double ppb = Math.pow(2.0, viewLogZoom);
        int top = mapTop();
        double halfW = width * 0.5 / ppb;
        double halfH = (height - top) * 0.5 / ppb;
        long chunksX =
                (long) Math.floorDiv((int) Math.floor(viewCenterX + halfW), 16)
                        - Math.floorDiv((int) Math.floor(viewCenterX - halfW), 16)
                        + 1;
        long chunksZ =
                (long) Math.floorDiv((int) Math.floor(viewCenterZ + halfH), 16)
                        - Math.floorDiv((int) Math.floor(viewCenterZ - halfH), 16)
                        + 1;
        return Math.max(1L, chunksX) * Math.max(1L, chunksZ);
    }

    private boolean canEnable3D() {
        return canEnable3D(targetOrbitDistance);
    }

    private boolean canEnable3D(double dist3D) {
        MapClientService map = PocketClient.map();
        if (map == null || !map.serverModActive()) return false;
        MapPayloads.Capabilities caps = map.serverCapabilities();
        if (caps == null || !caps.can3D()) return false;
        return visibleChunkCount(dist3D, caps.max3DAreaChunks()) <= caps.max3DAreaChunks();
    }

    private void updateModeButton() {
        if (modeButton == null) return;
        boolean allowed = canEnable3D();
        if (!allowed && mode3D) {
            leave3D();
        }
        modeButton.active = mode3D || allowed;
        if (heatmapTool != null) heatmapTool.active = !mode3D;
        MapClientService map = PocketClient.map();
        MapPayloads.Capabilities caps = map == null ? null : map.serverCapabilities();
        int area = caps == null ? 0 : caps.max3DAreaChunks();
        int state;
        if (mode3D) {
            state = 0;
        } else if (map == null || !map.serverModActive() || caps == null) {
            state = 1;
        } else if (!caps.can3D()) {
            state = caps.deny3DReason() == MapPayloads.DENY_OPS_ONLY ? 2 : 3;
        } else if (visibleChunkCount(targetOrbitDistance, area) > area) {
            state = 4;
        } else {
            state = 5;
        }
        // Tooltips are only rebuilt when their text changes, not every frame.
        if (state == modeTooltipState && area == modeTooltipArea) return;
        modeTooltipState = state;
        modeTooltipArea = area;
        Component text =
                switch (state) {
                    case 0 -> UiText.component("Back to the 2D map.");
                    case 1 -> UiText.component("The 3D map needs Pocket on the server.");
                    case 2 -> UiText.component("Only operators can use the 3D map on this server.");
                    case 3 -> UiText.component("The 3D map is turned off on this server.");
                    case 4 ->
                            UiText.component(
                                    "Zoom in to use the 3D view (at most %s chunks on screen).",
                                    area);
                    default ->
                            UiText.component(
                                    "Switch to the 3D view. Drag to orbit, right-drag to pan, scroll to zoom. WASD moves, Space and Shift go up and down, R faces north.");
                };
        modeButton.setTooltip(Tooltip.create(text));
    }

    private int maxLabelWidth(List<String> labels) {
        int max = 48;
        for (String label : labels) {
            max = Math.max(max, font.width(UiText.text(label)));
        }
        return max;
    }

    /** The block a dimension is known by, shown beside its name (asked for every frame). */
    private ItemStack dimensionIcon(String label) {
        return dimensionIcons.computeIfAbsent(
                label,
                ignored -> {
                    String id = null;
                    for (String candidate : dimIds) {
                        if (dimensionLabel(candidate).equals(label)) id = candidate;
                    }
                    var item =
                            switch (id == null ? "" : id) {
                                case "minecraft:overworld" -> Items.GRASS_BLOCK;
                                case "minecraft:the_nether" -> Items.NETHERRACK;
                                case "minecraft:the_end" -> Items.END_STONE;
                                default -> Items.MAP;
                            };
                    return new ItemStack(item);
                });
    }

    private static String dimensionLabel(String id) {
        if (id == null) return UiText.mark("Overworld");
        return switch (id) {
            case "minecraft:overworld" -> UiText.mark("Overworld");
            case "minecraft:the_nether" -> UiText.mark("The Nether");
            case "minecraft:the_end" -> UiText.mark("The End");
            default -> id;
        };
    }

    private static double clampCoord(double coord) {
        return Math.clamp(coord, -MAX_WORLD_COORD, MAX_WORLD_COORD);
    }

    private int mapTop() {
        return PocketStyle.BAR;
    }

    private double mapCenterScreenX() {
        return width * 0.5;
    }

    private double mapCenterScreenY() {
        return mapTop() + (height - mapTop()) * 0.5;
    }

    private double screenToWorldX(double sx, double logZoom, double cx) {
        return cx + (sx - mapCenterScreenX()) / Math.pow(2.0, logZoom);
    }

    private double screenToWorldZ(double sy, double logZoom, double cz) {
        return cz + (sy - mapCenterScreenY()) / Math.pow(2.0, logZoom);
    }

    // ---------------------------------------------------------------------------------------
    // Input. 2D: drag moves the map (and a flick glides), scroll and double-click zoom toward the
    // cursor. 3D: drag orbits, right-drag pans, scroll zooms toward the center. A right click
    // opens the actions menu in both. Held keys move smoothly: WASD or arrows move, Space and
    // Shift rise and sink (3D), + and - zoom.
    // ---------------------------------------------------------------------------------------

    private enum Drag {
        NONE,
        PAN,
        ROTATE,
        SELECT
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        // Vanilla's double click is any two quick presses of a button; here both must be clicks
        // on the same spot, so two quick flicks of the map are not one.
        boolean repeat =
                doubleClick
                        && Math.abs(event.x() - lastClickX) + Math.abs(event.y() - lastClickY)
                                <= CLICK_SLOP;
        boolean afterMenuClick = repeat && lastClickOpenedMenu;
        lastClickX = Double.NaN;
        if (contextMenu != null) {
            // The second press of the double click that opened the menu leaves it open.
            if (afterMenuClick) return true;
            // While the menu is open every click goes to it; a click outside just closes it,
            // except a right click on the map, which opens the menu there instead.
            boolean reopen =
                    event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                            && !contextMenu.contains(event.x(), event.y())
                            && event.y() >= mapTop();
            if (contextMenu.click(event.x(), event.y(), event.button())) contextMenu = null;
            if (!reopen) return true;
        }
        if (super.mouseClicked(event, doubleClick)) return true;
        if (event.y() < mapTop()) return false;
        // Clicking the canvas clears widget focus so keys move the map, and closes the go-to field.
        setFocused(null);
        closeGoTo();
        glideX = 0;
        glideZ = 0;
        int button = event.button();
        // In 3D a left press orbits, so double-clicking only zooms the flat map.
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && repeat
                && !afterMenuClick
                && !mode3D
                && waypointAt(event.x(), event.y()) == null) {
            zoom2DAt(event.x(), event.y(), 1.0);
            return true;
        }
        pressButton = button;
        pressX = event.x();
        pressY = event.y();
        pressNanos = System.nanoTime();
        pressDragged = false;
        lastDragNanos = pressNanos;
        pressChunkX = chunkXAt(pressX);
        pressChunkZ = chunkZAt(pressY);
        selectStarted = false;
        selectCapShown = false;
        // In 3D, left-drag orbits and right-drag pans; Ctrl or Alt with left-drag (or the middle
        // button) also pans, for trackpads. On the flat map, right-drag selects chunks.
        boolean panHeld = event.hasControlDown() || event.hasAltDown();
        drag =
                switch (button) {
                    case GLFW.GLFW_MOUSE_BUTTON_LEFT -> mode3D && !panHeld ? Drag.ROTATE : Drag.PAN;
                    case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> mode3D ? Drag.PAN : Drag.SELECT;
                    case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> Drag.PAN;
                    default -> Drag.NONE;
                };
        dragging = drag == Drag.PAN;
        hasZoomAnchor = false;
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == pressButton) {
            boolean click = !pressDragged;
            if (click && pressButton == GLFW.GLFW_MOUSE_BUTTON_LEFT && contextMenu == null) {
                // A click (no drag) on a waypoint marker opens its menu.
                Waypoint hit = waypointAt(event.x(), event.y());
                if (hit != null) openWaypointMenu(hit, event.x(), event.y());
            }
            if (click
                    && pressButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                    && pressY >= mapTop()
                    && contextMenu == null) {
                // Where the button went down: the mouse may have moved on since.
                clearSelectionAwayFrom(pressX, pressY);
                openContextMenu(pressX, pressY);
            }
            if (click) {
                lastClickX = pressX;
                lastClickY = pressY;
                lastClickOpenedMenu = contextMenu != null;
            }
            // The area ends on the chunk let go on, even when it was reached since the last frame.
            if (drag == Drag.SELECT && pressDragged) dragSelection(event.x(), event.y());
            // Let a flicked flat map glide on, unless the cursor had stopped before letting go.
            if (drag == Drag.PAN
                    && !mode3D
                    && pressDragged
                    && System.nanoTime() - lastDragNanos < 60_000_000L) {
                glideX = dragVelX;
                glideZ = dragVelZ;
            }
            drag = Drag.NONE;
            dragging = false;
            pressButton = -1;
            dragVelX = 0;
            dragVelZ = 0;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (event.button() != pressButton) return super.mouseDragged(event, dx, dy);
        if (!pressDragged) pressDragged = becameDrag(event.x(), event.y());
        if (drag == Drag.NONE) return true;
        if (drag == Drag.SELECT) {
            selectCursorX = event.x();
            selectCursorY = event.y();
            return true;
        }
        // A right press only moves the view once it is clearly a drag, not a click (which opens
        // the menu).
        if (pressButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT && !pressDragged) return true;
        long now = System.nanoTime();
        double seconds = Math.max(1e-3, (now - lastDragNanos) * 1e-9);
        lastDragNanos = now;
        if (drag == Drag.ROTATE) {
            targetOrbitYaw -= dx * ORBIT_RADIANS_PER_PIXEL;
            targetOrbitPitch =
                    Math.clamp(
                            targetOrbitPitch + dy * ORBIT_RADIANS_PER_PIXEL,
                            MIN_ORBIT_PITCH,
                            MAX_ORBIT_PITCH);
            lastViewMoveNanos = now;
            return true;
        }
        double worldDx;
        double worldDz;
        if (mode3D) {
            pan3D(dx, dy);
            return true;
        }
        double ppb = Math.pow(2.0, viewLogZoom);
        worldDx = -dx / ppb;
        worldDz = -dy / ppb;
        moveCenter(worldDx, worldDz, true);
        double k = 0.45;
        dragVelX = dragVelX * (1 - k) + worldDx / seconds * k;
        dragVelZ = dragVelZ * (1 - k) + worldDz / seconds * k;
        panVelX = panVelX * 0.5 + worldDx * 0.5;
        panVelZ = panVelZ * 0.5 + worldDz * 0.5;
        return true;
    }

    /**
     * Selects the area a right drag spans with the mouse at (x, y): from the chunk it started on to
     * the chunk under the cursor, both corners included, in place of what was selected before.
     */
    private void dragSelection(double x, double y) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null || tilt3D > 0.02) return;
        int cx = chunkXAt(x);
        int cz = chunkZAt(y);
        // The far corner, pulled in where the cursor is further than an area can span.
        int toX = MapChunkSelection.areaCorner(pressChunkX, cx);
        int toZ = MapChunkSelection.areaCorner(pressChunkZ, cz);
        if ((toX != cx || toZ != cz) && !selectCapShown) {
            selectCapShown = true;
            showNotice(
                    UiText.component(
                            "Areas span at most %s chunks a side",
                            MapChunkSelection.MAX_AREA_SIDE));
        }
        // Rebuilt only when the corner reaches another chunk: a wide area is many chunks.
        if (selectStarted && toX == selectChunkX && toZ == selectChunkZ) return;
        selectStarted = true;
        selectChunkX = toX;
        selectChunkZ = toZ;
        map.selection().selectArea(dimension, pressChunkX, pressChunkZ, toX, toZ);
    }

    /**
     * Keeps a right drag on the flat map selecting, once a frame however many drag events came: the
     * area follows the cursor, and the chunk the map moves under it while held (keys, a glide). A
     * press that has not moved past a click is never a selection, however long it is held: it opens
     * the menu.
     */
    private void continueSelection() {
        if (drag == Drag.SELECT && pressDragged) dragSelection(selectCursorX, selectCursorY);
    }

    /**
     * A right click at (x, y) on the flat map away from the selection (outside the box around it)
     * clears it, as a new selection would: judged on the chunk the menu it opens there is for, and
     * only where that menu offers the selection's actions. A waypoint's marker keeps it, as that
     * opens the waypoint's menu.
     */
    private void clearSelectionAwayFrom(double x, double y) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null || rise() >= 0.5 || waypointAt(x, y) != null) return;
        MapChunkSelection.Extent extent = map.selection().extent(dimension);
        if (extent == null) return;
        int cx = chunkXAt(x);
        int cz = chunkZAt(y);
        if (cx < extent.minX() >> 4
                || cx > extent.maxX() >> 4
                || cz < extent.minZ() >> 4
                || cz > extent.maxZ() >> 4) {
            map.selection().clear(dimension);
        }
    }

    /** The chunk column under screen x on the flat map, as it is shown now. */
    private int chunkXAt(double x) {
        return Math.floorDiv((int) Math.floor(screenToWorldX(x, viewLogZoom, viewCenterX)), 16);
    }

    /** The chunk row under screen y on the flat map, as it is shown now. */
    private int chunkZAt(double y) {
        return Math.floorDiv((int) Math.floor(screenToWorldZ(y, viewLogZoom, viewCenterZ)), 16);
    }

    /**
     * Whether the press held now, with the mouse at (x, y), has become a drag rather than a click.
     * A right press opens the actions menu, so it stays a click until it has moved past a click,
     * and further unless it was held a while: a right click made while moving the mouse still opens
     * the menu. Held still, it stays a click however long.
     */
    private boolean becameDrag(double x, double y) {
        double moved = Math.abs(x - pressX) + Math.abs(y - pressY);
        if (moved <= CLICK_SLOP) return false;
        if (pressButton != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return true;
        if (drag == Drag.NONE) return false;
        return System.nanoTime() - pressNanos >= RIGHT_DRAG_NANOS
                || moved > CLICK_SLOP + RIGHT_DRAG_SLOP;
    }

    /**
     * Pans the 3D view across the screen: sideways and along the camera's up direction, so what is
     * under the cursor stays under it. Looking across the terrain, dragging up and down moves the
     * view up and down (and then stops following the ground, like Space and Shift); looking
     * straight down, it slides along the ground like the flat map.
     */
    private void pan3D(double dx, double dy) {
        double scale = 2.0 * orbitDistance * halfFovTan() / Math.max(1.0, height - mapTop());
        double sinYaw = Math.sin(orbitYaw);
        double cosYaw = Math.cos(orbitYaw);
        double sinPitch = Math.sin(orbitPitch);
        double cosPitch = Math.cos(orbitPitch);
        // Camera right is (cos yaw, 0, -sin yaw) and up (-sin pitch sin yaw, cos pitch,
        // -sin pitch cos yaw); the view moves against the drag.
        double rise = dy * cosPitch * scale;
        if (Math.abs(rise) > 1e-9 && cosPitch > 0.1) {
            followTerrain = false;
            targetFocusY = Math.clamp(targetFocusY + rise, -2048.0, 2048.0);
            focusY = Math.clamp(focusY + rise, -2048.0, 2048.0);
        }
        moveCenter(
                (-dx * cosYaw - dy * sinPitch * sinYaw) * scale,
                (dx * sinYaw - dy * sinPitch * cosYaw) * scale,
                true);
    }

    /** Moves the view by a world offset, at once or through the usual smoothing. */
    private void moveCenter(double worldDx, double worldDz, boolean immediate) {
        targetCenterX = clampCoord(targetCenterX + worldDx);
        targetCenterZ = clampCoord(targetCenterZ + worldDz);
        if (immediate) {
            viewCenterX = clampCoord(viewCenterX + worldDx);
            viewCenterZ = clampCoord(viewCenterZ + worldDz);
        }
        if (mode3D && followTerrain) {
            double ground = groundHeightNear(targetCenterX, targetCenterZ);
            if (!Double.isNaN(ground)) targetFocusY = ground;
        }
        hasZoomAnchor = false;
        lastViewMoveNanos = System.nanoTime();
    }

    /**
     * The ground height the 3D camera follows around a point: the middle of the mapped surface
     * heights over an area that grows with the zoom, so trees, lone columns and one-block steps
     * passing under the center do not bob the view. NaN when nothing there is mapped.
     */
    private double groundHeightNear(double x, double z) {
        double spacing = Math.clamp(orbitDistance * 0.04, 1.0, 12.0);
        double[] samples = groundSamples;
        int n = 0;
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                short h =
                        lookupSurfaceHeight(
                                (int) Math.floor(x + i * spacing),
                                (int) Math.floor(z + j * spacing));
                if (h != SurfaceData.NO_HEIGHT) samples[n++] = h;
            }
        }
        if (n == 0) return Double.NaN;
        Arrays.sort(samples, 0, n);
        // The mean of the middle half: ignores tree tops and pits, and moves in small steps.
        int lo = n / 4;
        int hi = n - n / 4;
        double sum = 0.0;
        for (int k = lo; k < hi; k++) sum += samples[k];
        return sum / (hi - lo);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) return true;
        if (mouseY < mapTop() || scrollY == 0.0 || contextMenu != null) return false;
        glideX = 0;
        glideZ = 0;
        if (mode3D) return zoom3D(Math.pow(0.85, scrollY));
        zoom2DAt(mouseX, mouseY, scrollY * 0.35);
        return true;
    }

    /** Zooms the 2D map by {@code steps} powers of two, keeping the point under the cursor. */
    private void zoom2DAt(double mouseX, double mouseY, double steps) {
        double nextZoom = Math.clamp(targetLogZoom + steps, minLogZoom(), maxLogZoom());
        if (nextZoom == targetLogZoom) return;
        anchorScreenX = mouseX;
        anchorScreenY = mouseY;
        anchorWorldX = screenToWorldX(mouseX, viewLogZoom, viewCenterX);
        anchorWorldZ = screenToWorldZ(mouseY, viewLogZoom, viewCenterZ);
        hasZoomAnchor = true;
        targetLogZoom = nextZoom;
        double targetPpb = Math.pow(2.0, targetLogZoom);
        targetCenterX = clampCoord(anchorWorldX - (anchorScreenX - mapCenterScreenX()) / targetPpb);
        targetCenterZ = clampCoord(anchorWorldZ - (anchorScreenY - mapCenterScreenY()) / targetPpb);
        lastViewMoveNanos = System.nanoTime();
    }

    /** Zooms the 3D view toward its center; zooming out past the area limit returns to 2D. */
    private boolean zoom3D(double factor) {
        targetOrbitDistance =
                Math.clamp(targetOrbitDistance * factor, MIN_ORBIT_DISTANCE, MAX_ORBIT_DISTANCE);
        lastViewMoveNanos = System.nanoTime();
        if (!canEnable3D(targetOrbitDistance)) {
            orbitDistance = targetOrbitDistance;
            leave3D();
            updateModeButton();
        }
        return true;
    }

    /**
     * Keys that move the map while held; handled every frame in {@link #applyHeldKeys}. Panning and
     * going down follow the player's movement keys; jump is handled in {@link #keyPressed}.
     */
    private boolean isMoveKey(KeyEvent event) {
        var options = minecraft.options;
        if (options.keyUp.matches(event)
                || options.keyDown.matches(event)
                || options.keyLeft.matches(event)
                || options.keyRight.matches(event)
                || options.keyShift.matches(event)) return true;
        return switch (event.key()) {
            case GLFW.GLFW_KEY_RIGHT_SHIFT,
                    GLFW.GLFW_KEY_PAGE_UP,
                    GLFW.GLFW_KEY_PAGE_DOWN,
                    GLFW.GLFW_KEY_EQUAL,
                    GLFW.GLFW_KEY_MINUS,
                    GLFW.GLFW_KEY_KP_ADD,
                    GLFW.GLFW_KEY_KP_SUBTRACT ->
                    true;
            default -> false;
        };
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (contextMenu != null && event.key() == GLFW.GLFW_KEY_ESCAPE) {
            contextMenu = null;
            return true;
        }
        if (contextMenu == null && typingGoTo()) {
            // Typing coordinates: no key moves the map or closes it.
            switch (event.key()) {
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    goToTyped();
                    return true;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    closeGoTo();
                    return true;
                }
                default -> {
                    return super.keyPressed(event);
                }
            }
        }
        if (PocketClient.openMapKey() != null && PocketClient.openMapKey().matches(event)) {
            onClose();
            return true;
        }
        // The open menu takes every other key: none may act on the map or the controls behind.
        if (contextMenu != null) return true;
        int key = event.key();
        boolean isArrow =
                key == GLFW.GLFW_KEY_UP
                        || key == GLFW.GLFW_KEY_DOWN
                        || key == GLFW.GLFW_KEY_LEFT
                        || key == GLFW.GLFW_KEY_RIGHT;
        // Once Tab reaches a toolbar or tab control, arrows move between controls and jump
        // (Space) presses the control.
        if ((isArrow || minecraft.options.keyJump.matches(event)) && arrowsNavigate())
            return super.keyPressed(event);
        if (minecraft.options.keyJump.matches(event)) {
            // Rises in 3D; never presses a button that only has focus because it was clicked.
            setFocused(null);
            if (mode3D) glideX = glideZ = 0;
            return true;
        }
        if (isArrow || isMoveKey(event)) {
            glideX = 0;
            glideZ = 0;
            return true;
        }
        switch (key) {
            case GLFW.GLFW_KEY_HOME, GLFW.GLFW_KEY_C -> {
                centerOnPlayer();
                return true;
            }
            case GLFW.GLFW_KEY_R -> {
                if (mode3D) {
                    // Back to north up and the default tilt.
                    targetOrbitYaw = Math.rint(orbitYaw / (Math.PI * 2.0)) * (Math.PI * 2.0);
                    targetOrbitPitch = DEFAULT_PITCH;
                    followTerrain = true;
                    updateFocusYForCenter(false);
                    return true;
                }
                return super.keyPressed(event);
            }
            default -> {
                return super.keyPressed(event);
            }
        }
    }

    /**
     * Whether arrows move between controls rather than the map: only while a control has focus that
     * the keyboard gave it. A clicked button (or the dimension dropdown after a choice) keeps focus
     * too, but arrows should still move the map then.
     */
    private boolean arrowsNavigate() {
        return getFocused() != null && keyboardFocus;
    }

    @Override
    public void setFocused(GuiEventListener focused) {
        super.setFocused(focused);
        // Arrow and Tab presses set the input type before the screen handles them.
        keyboardFocus = focused != null && minecraft.getLastInputType().isKeyboard();
    }

    @Override
    protected void setInitialFocus() {
        // The map has the keys when it opens, even after keyboard use elsewhere; Tab reaches the
        // controls.
    }

    private boolean held(int key) {
        return InputConstants.isKeyDown(minecraft.getWindow(), key);
    }

    /** Whether a key mapping's keyboard key is held; screens get key events, not mapping state. */
    private boolean held(KeyMapping mapping) {
        InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(mapping);
        return key.getType() == InputConstants.Type.KEYSYM
                && key.getValue() != InputConstants.UNKNOWN.getValue()
                && held(key.getValue());
    }

    /** Smooth movement from held keys, scaled by frame time. */
    private void applyHeldKeys(double dt) {
        if (minecraft == null || contextMenu != null || minecraft.gui.screen() != this) return;
        if (typingGoTo()) return;
        boolean arrows = !arrowsNavigate();
        var options = minecraft.options;
        double forward = 0, right = 0, rise = 0, zoom = 0;
        if (held(options.keyUp) || arrows && held(GLFW.GLFW_KEY_UP)) forward += 1;
        if (held(options.keyDown) || arrows && held(GLFW.GLFW_KEY_DOWN)) forward -= 1;
        if (held(options.keyRight) || arrows && held(GLFW.GLFW_KEY_RIGHT)) right += 1;
        if (held(options.keyLeft) || arrows && held(GLFW.GLFW_KEY_LEFT)) right -= 1;
        // Jump only rises while it is not pressing a control the keyboard focused.
        if (arrows && held(options.keyJump) || held(GLFW.GLFW_KEY_PAGE_UP)) rise += 1;
        if (held(options.keyShift)
                || held(GLFW.GLFW_KEY_RIGHT_SHIFT)
                || held(GLFW.GLFW_KEY_PAGE_DOWN)) rise -= 1;
        if (held(GLFW.GLFW_KEY_EQUAL) || held(GLFW.GLFW_KEY_KP_ADD)) zoom += 1;
        if (held(GLFW.GLFW_KEY_MINUS) || held(GLFW.GLFW_KEY_KP_SUBTRACT)) zoom -= 1;
        // Diagonals move as fast as straight lines.
        double length = Math.hypot(forward, right);
        if (length > 1.0) {
            forward /= length;
            right /= length;
        }
        // Ease into and out of key movement instead of starting and stopping dead.
        double[] wanted = {forward, right, rise, zoom};
        double ramp = 1.0 - Math.exp(-KEY_RAMP_RATE * dt);
        boolean any = false;
        for (int i = 0; i < wanted.length; i++) {
            keyMotion[i] += (wanted[i] - keyMotion[i]) * ramp;
            if (Math.abs(keyMotion[i]) < 0.01 && wanted[i] == 0) keyMotion[i] = 0;
            any |= keyMotion[i] != 0;
        }
        if (!any) return;
        forward = keyMotion[0];
        right = keyMotion[1];
        rise = keyMotion[2];
        zoom = keyMotion[3];
        if (mode3D) {
            // The eased speed moves the view itself, so it glides at a steady pace with no lag.
            double speed = Math.max(12.0, orbitDistance * 0.9) * dt;
            double cos = Math.cos(orbitYaw);
            double sin = Math.sin(orbitYaw);
            if (forward != 0 || right != 0) {
                moveCenter(
                        (-sin * forward + cos * right) * speed,
                        (-cos * forward - sin * right) * speed,
                        true);
            }
            if (rise != 0) {
                followTerrain = false;
                double dy = rise * Math.max(8.0, orbitDistance * 0.5) * dt;
                targetFocusY = Math.clamp(targetFocusY + dy, -2048.0, 2048.0);
                focusY = Math.clamp(focusY + dy, -2048.0, 2048.0);
            }
            if (zoom != 0) zoom3D(Math.exp(-zoom * 1.6 * dt));
        } else {
            double ppb = Math.pow(2.0, viewLogZoom);
            double speed = 520.0 / ppb * dt;
            if (forward != 0 || right != 0) moveCenter(right * speed, -forward * speed, false);
            if (zoom != 0) {
                targetLogZoom =
                        Math.clamp(targetLogZoom + zoom * 2.4 * dt, minLogZoom(), maxLogZoom());
                hasZoomAnchor = false;
            }
        }
        lastViewMoveNanos = System.nanoTime();
    }

    /*
     * The switch between 2D and 3D is one camera move over one map. It starts looking straight
     * down through a nearly orthographic lens at exactly the flat map's scale, so every block of the
     * 3D view lies on its own pixel of the 2D map whatever its height, and the 3D view fades in over
     * the flat map there. Then the lens widens while the camera keeps the same scale at the focus
     * height (a dolly zoom), so the terrain rises out of the map, and the camera tilts and turns
     * into its orbit while the flat map around the 3D area fades away. Leaving runs the same in
     * reverse. Every curve is a function of tilt3D alone, so switching back midway turns around
     * smoothly.
     */

    private static double smoothstep(double edge0, double edge1, double t) {
        double x = Math.clamp((t - edge0) / (edge1 - edge0), 0.0, 1.0);
        return x * x * (3 - 2 * x);
    }

    /**
     * How far the camera has risen from the flat map into its orbit: 0 looking straight down with
     * no depth, 1 in the orbit. Eased at both ends.
     */
    private double rise() {
        double t = Math.clamp((tilt3D - RISE_START) / (1.0 - RISE_START), 0.0, 1.0);
        return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
    }

    /** Tangent of half the camera's vertical field of view as shown. */
    private double camTanHalfFov() {
        double flat = Math.tan(Math.toRadians(FLAT_FOV_DEGREES) * 0.5);
        return flat + (halfFovTan() - flat) * rise();
    }

    private float camFovDegrees() {
        return (float) Math.toDegrees(2.0 * Math.atan(camTanHalfFov()));
    }

    /** Camera pitch as shown: straight down on the flat map, the orbit's in 3D. */
    private double camPitch() {
        double r = rise();
        return r >= 1.0 ? orbitPitch : Math.PI * 0.5 + (orbitPitch - Math.PI * 0.5) * r;
    }

    /** Camera yaw as shown: north up on the flat map, the orbit's in 3D. */
    private double camYaw() {
        double r = rise();
        if (r >= 1.0) return orbitYaw;
        double north = Math.rint(orbitYaw / (Math.PI * 2.0)) * (Math.PI * 2.0);
        return north + (orbitYaw - north) * r;
    }

    /**
     * Half the height of the view in blocks at the focus height: the flat map's at the start of a
     * switch, the orbit's at the end (they differ only where zoom limits keep them apart).
     */
    private double camFocusHalfHeight() {
        double orbit = orbitDistance * halfFovTan();
        double r = rise();
        if (r >= 1.0) return orbit;
        double flat = Math.max(1, height - mapTop()) * 0.5 / Math.pow(2.0, viewLogZoom);
        return Math.exp(Math.log(flat) + (Math.log(orbit) - Math.log(flat)) * r);
    }

    /** Camera distance as shown: whatever keeps the focus height at its scale with this lens. */
    private double camDistance() {
        if (rise() >= 1.0) return orbitDistance;
        return camFocusHalfHeight() / camTanHalfFov();
    }

    /** How much the 3D view covers the flat map (1 = fully). */
    private float view3DAlpha() {
        return (float) smoothstep(0.0, FADE_3D_END, tilt3D);
    }

    /** How much of the flat map shows around the 3D view (1 = fully). */
    private float flatMapAlpha() {
        return (float) (1.0 - smoothstep(FADE_3D_END, FLAT_FADE_END, tilt3D));
    }

    private void updateAnimation() {
        long now = System.nanoTime();
        double dt =
                lastFrameNanos == 0 ? 0.016 : Math.clamp((now - lastFrameNanos) * 1e-9, 0.0, 0.1);
        lastFrameNanos = now;
        double alpha = 1.0 - Math.exp(-SMOOTH_RATE * dt);
        applyHeldKeys(dt);
        // The zoom range may have been changed in the settings since.
        targetLogZoom = Math.clamp(targetLogZoom, minLogZoom(), maxLogZoom());
        updateDarkness(dt);

        // A flicked map keeps moving and slows down.
        if (drag == Drag.NONE && (glideX != 0 || glideZ != 0)) {
            moveCenter(glideX * dt, glideZ * dt, true);
            double decay = Math.exp(-5.0 * dt);
            glideX *= decay;
            glideZ *= decay;
            double screenSpeed =
                    Math.hypot(glideX, glideZ)
                            * (mode3D
                                    ? Math.max(1, height) / Math.max(1.0, orbitDistance)
                                    : Math.pow(2.0, viewLogZoom));
            if (screenSpeed < 6.0) {
                glideX = 0;
                glideZ = 0;
            }
        }

        boolean moved = false;
        double zoomDiff = targetLogZoom - viewLogZoom;
        if (Math.abs(zoomDiff) > 1e-4) {
            viewLogZoom += zoomDiff * alpha;
            moved = true;
            if (hasZoomAnchor) {
                double ppb = Math.pow(2.0, viewLogZoom);
                viewCenterX = clampCoord(anchorWorldX - (anchorScreenX - mapCenterScreenX()) / ppb);
                viewCenterZ = clampCoord(anchorWorldZ - (anchorScreenY - mapCenterScreenY()) / ppb);
            }
        } else {
            viewLogZoom = targetLogZoom;
            hasZoomAnchor = false;
        }

        if (!hasZoomAnchor) {
            double dx = targetCenterX - viewCenterX;
            double dz = targetCenterZ - viewCenterZ;
            if (Math.abs(dx) > 1e-3 || Math.abs(dz) > 1e-3) {
                viewCenterX += dx * alpha;
                viewCenterZ += dz * alpha;
                moved = true;
            } else {
                viewCenterX = targetCenterX;
                viewCenterZ = targetCenterZ;
            }
        }

        if (!dragging) {
            panVelX *= Math.exp(-8.0 * dt);
            panVelZ *= Math.exp(-8.0 * dt);
        }
        // The switch between 2D and 3D runs on a fixed clock, eased at both ends.
        double step = dt / TRANSITION_SECONDS;
        tilt3D = mode3D ? Math.min(1.0, tilt3D + step) : Math.max(0.0, tilt3D - step);
        if (!Double.isNaN(heldTransition)) tilt3D = heldTransition;
        if (mode3D || tilt3D > 0.0) {
            double yawDiff = targetOrbitYaw - orbitYaw;
            if (Math.abs(yawDiff) > 1e-4) orbitYaw += yawDiff * alpha;
            else orbitYaw = targetOrbitYaw;
            double pitchDiff = targetOrbitPitch - orbitPitch;
            if (Math.abs(pitchDiff) > 1e-4) orbitPitch += pitchDiff * alpha;
            else orbitPitch = targetOrbitPitch;
            double distDiff = targetOrbitDistance - orbitDistance;
            if (Math.abs(distDiff) > 1e-3) orbitDistance += distDiff * alpha;
            else orbitDistance = targetOrbitDistance;
            // Following the ground eases more slowly, so hills roll by instead of jolting.
            double focusAlpha = followTerrain ? 1.0 - Math.exp(-TERRAIN_FOLLOW_RATE * dt) : alpha;
            double yDiff = targetFocusY - focusY;
            if (Math.abs(yDiff) > 1e-3) focusY += yDiff * focusAlpha;
            else focusY = targetFocusY;
        }
        if (moved) lastViewMoveNanos = now;
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        updateAnimation();
        updateModeButton();

        continueSelection();
        announceRefresh();
        if (focusGoTo) {
            focusGoTo = false;
            if (goToField != null) {
                setFocused(goToField);
                goToField.moveCursorToEnd(false);
                goToField.setHighlightPos(0);
            }
        }
        int top = mapTop();
        graphics.fill(0, 0, width, height, CANVAS_BG);
        // Once per frame: the waypoints shown and the one under the cursor.
        List<Waypoint> here = waypointsHere();
        Waypoint hovered = contextMenu == null ? waypointAt(here, mouseX, mouseY) : null;

        // Switching views, the 3D view starts as an exact overlay of the flat map under it and
        // rises out of it (see rise()); the flat map around it fades once the camera moves.
        float flat = flatMapAlpha();
        if (flat > 0.004F) {
            mapAlpha = flat;
            graphics.enableScissor(0, top, width, height);
            render2DMap(graphics, top, viewLogZoom);
            renderScanAreas(graphics, top);
            renderChunkSelection(graphics, top);
            renderChunkHover(graphics, top, mouseX, mouseY, hovered);
            // Markers stay while the camera still looks straight down, under the 3D view fading in.
            if (tilt3D <= RISE_START) {
                // Pins, then the player over them, then the named pin's tag over everything.
                Waypoint named = renderWaypoints2D(graphics, top, here, hovered, mouseX, mouseY);
                renderPlayerMarker(graphics, top);
                if (named != null) {
                    drawWaypoint2D(graphics, top, named, namedAlpha, named == hovered);
                }
            }
            graphics.disableScissor();
            mapAlpha = 1.0F;
        } else {
            detail.release();
        }
        // Drawn (and its chunks requested) from the first frame of a switch, faded in over the map.
        if (tilt3D > 0.0) render3DMap(graphics, top);
        if (drag == Drag.PAN && pressDragged) {
            graphics.requestCursor(CursorTypes.RESIZE_ALL);
        } else if (drag == Drag.SELECT && pressDragged) {
            graphics.requestCursor(CursorTypes.CROSSHAIR);
        } else if (hovered != null) {
            graphics.requestCursor(CursorTypes.POINTING_HAND);
        }

        AppTabs.extractBar(graphics, width);
        int tools = visibleTools();
        int toolsX = width - 8 - tools * MapToolButton.WIDTH;
        MapToolButton.groupBackground(graphics, toolsX, top + 6, tools);
        // The scan picker sits in the legend, so it goes wherever the legend goes.
        if (heatScanPicker != null) heatScanPicker.visible = legendShown();
        if (legendHasPicker && legendShown()) renderHeatmapLegend(graphics);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        MapToolButton.groupEdges(graphics, toolsX, top + 6, tools);
        renderHudOverlay(graphics, mouseX, mouseY);
        if (mode3D || tilt3D > 0.02) {
            renderWaypointLabels3D(graphics, top, here, hovered);
        }
        if (contextMenu != null) contextMenu.render(graphics, font, mouseX, mouseY);
    }

    /** The heatmap's legend (and its scan picker) shows on the 2D map only. */
    private boolean legendShown() {
        return heatmapOn && !(mode3D || tilt3D > 0.02);
    }

    private void render3DMap(GuiGraphicsExtractor graphics, int top) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null) return;
        MapPayloads.Capabilities caps = map.serverCapabilities();
        int maxArea = caps == null ? 256 : Math.max(1, caps.max3DAreaChunks());
        int maxRadius = max3DRadius(maxArea);
        int radius = Math.min(orbitChunkRadius(orbitDistance, maxArea), maxRadius);

        int focusCx = Math.floorDiv((int) Math.floor(viewCenterX), 16);
        int focusCz = Math.floorDiv((int) Math.floor(viewCenterZ), 16);
        Map3DStream stream = map.voxelStream();
        // The setting can also change in the menu while the map is not shown.
        stream.setRoofCut(roofTop());
        List<Map3DRenderState.ChunkDraw> draws =
                stream.prepareFrame(
                        dimension,
                        focusCx - radius,
                        focusCx + radius,
                        focusCz - radius,
                        focusCz + radius,
                        viewCenterX / 16.0,
                        viewCenterZ / 16.0,
                        mode3D && caps != null && caps.can3D(),
                        map.localSource());

        boolean hasPlayer =
                minecraft != null
                        && minecraft.player != null
                        && minecraft.level != null
                        && Objects.equals(
                                dimension, minecraft.level.dimension().identifier().toString());
        ScreenRectangle scissor = new ScreenRectangle(0, top, width, Math.max(1, height - top));
        ((GuiGraphicsExtractorAccessor) graphics)
                .pocket$guiRenderState()
                .addPicturesInPictureState(
                        new Map3DRenderState(
                                draws,
                                viewCenterX,
                                focusY,
                                viewCenterZ,
                                (float) camYaw(),
                                (float) camPitch(),
                                (float) camDistance(),
                                camFovDegrees(),
                                view3DAlpha(),
                                hasPlayer,
                                0,
                                top,
                                width,
                                height,
                                scissor));
    }

    /**
     * Draws the flat map around the view center at {@code logZoom}: the view's own zoom, except
     * while it pushes in or out during a switch to or from 3D.
     */
    private void render2DMap(GuiGraphicsExtractor graphics, int top, double logZoom) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null) return;
        MapTileStore store = map.store();
        if (store == null) return;
        // New use epoch first: everything this frame touches is pinned against eviction.
        store.advanceEpoch();
        store.drainCompleted();

        MapTileTextures textures = map.textures();
        textures.beginFrame();

        double ppb = Math.pow(2.0, logZoom);
        // Pick the level by real screen pixels, not GUI pixels: zoomed in, level 0 is drawn crisp
        // (nearest pixel); zoomed out, each level until its pixels are about 0.7 screen pixels
        // (see MapLevels), smoothed. The next level is that level's pixels averaged by twos, so
        // switching levels is barely visible.
        double guiScale = minecraft == null ? 1.0 : minecraft.getWindow().getGuiScale();
        double blocksPerScreenPixel = 1.0 / (ppb * Math.max(1.0, guiScale));
        boolean shrinking = blocksPerScreenPixel > 1.0;
        int desiredLod = MapLevels.level(blocksPerScreenPixel, shownLevel);
        shownLevel = desiredLod;

        double halfW = width * 0.5 / ppb;
        double halfH = (height - top) * 0.5 / ppb;
        // Where the zoom is heading: the view it settles at, and its level. Zooming far, the
        // levels swept past on the way are only drawn from what is at hand, never read: the
        // level the zoom ends at is read instead, for the area it ends on.
        double targetPpb = Math.pow(2.0, targetLogZoom);
        double targetHalfW = width * 0.5 / targetPpb;
        double targetHalfH = (height - top) * 0.5 / targetPpb;
        double targetX =
                hasZoomAnchor
                        ? anchorWorldX - (anchorScreenX - mapCenterScreenX()) / targetPpb
                        : targetCenterX;
        double targetZ =
                hasZoomAnchor
                        ? anchorWorldZ - (anchorScreenY - mapCenterScreenY()) / targetPpb
                        : targetCenterZ;
        int targetLod = MapLevels.level(1.0 / (targetPpb * Math.max(1.0, guiScale)), desiredLod);
        boolean sweeping =
                Math.abs(targetLogZoom - logZoom) > SWEEP_ZOOM && targetLod != desiredLod;
        zoomSweeping = sweeping;
        store.setViewport(
                new MapTileStore.Viewport(
                        surfaceKey(),
                        viewCenterX,
                        viewCenterZ,
                        halfW,
                        halfH,
                        targetX,
                        targetZ,
                        targetHalfW,
                        targetHalfH,
                        sweeping ? targetLod : desiredLod));
        double minWorldX = viewCenterX - halfW;
        double maxWorldX = viewCenterX + halfW;
        double minWorldZ = viewCenterZ - halfH;
        double maxWorldZ = viewCenterZ + halfH;

        int tileBlocks = MapTile.TILE_PIXELS << desiredLod;
        int minTx = Math.floorDiv((int) Math.floor(minWorldX), tileBlocks);
        int maxTx = Math.floorDiv((int) Math.floor(maxWorldX), tileBlocks);
        int minTz = Math.floorDiv((int) Math.floor(minWorldZ), tileBlocks);
        int maxTz = Math.floorDiv((int) Math.floor(maxWorldZ), tileBlocks);

        GpuSampler sampler =
                RenderSystem.getSamplerCache()
                        .getClampToEdge(shrinking ? FilterMode.LINEAR : FilterMode.NEAREST);
        GpuSampler linearSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

        // Zoomed out, the downsampled levels are on screen: bring recent changes (areas just
        // explored or filled in) into them now rather than after the usual delay.
        long nowNanos = System.nanoTime();
        if (desiredLod > 0
                && nowNanos - lastLodNudgeNanos >= LOD_NUDGE_NANOS
                && store.hasPendingLodWork()) {
            lastLodNudgeNanos = nowNanos;
            store.rebuildLodsSoon(LOD_NUDGE_TILES);
        }

        double cxScreen = mapCenterScreenX();
        double cyScreen = mapCenterScreenY();

        for (int tz = minTz; tz <= maxTz; tz++) {
            for (int tx = minTx; tx <= maxTx; tx++) {
                double wx0 = (double) tx * tileBlocks;
                double wz0 = (double) tz * tileBlocks;
                double wx1 = wx0 + tileBlocks;
                double wz1 = wz0 + tileBlocks;

                // Exact, unrounded edges: rounding them to GUI pixels (several screen pixels each)
                // made the map jump in steps while zooming. Neighbors share edges exactly.
                float sx0 = (float) (cxScreen + (wx0 - viewCenterX) * ppb);
                float sy0 = (float) (cyScreen + (wz0 - viewCenterZ) * ppb);
                float sx1 = (float) (cxScreen + (wx1 - viewCenterX) * ppb);
                float sy1 = (float) (cyScreen + (wz1 - viewCenterZ) * ppb);
                if (sx1 <= 0 || sx0 >= width || sy1 <= top || sy0 >= height) continue;

                GpuTextureView view =
                        resolveTileTexture(
                                store,
                                textures,
                                desiredLod,
                                tx,
                                tz,
                                logZoom >= MapDetailLayer.DETAIL_FADE_START,
                                !sweeping);
                if (view != null) {
                    blitMap(graphics, view, sampler, sx0, sy0, sx1, sy1, 0.0F, 1.0F, 0.0F, 1.0F);
                    // A level built before recent changes: the changed tiles, drawn over it.
                    if (desiredLod > 0 && desiredLod <= MAX_STALE_OVERLAY_LEVEL) {
                        drawStaleOverlay(
                                graphics, store, textures, linearSampler, desiredLod, tx, tz);
                    }
                } else if (!(desiredLod == 0 && store.isKnownMissing(surfaceKey(), 0, tx, tz))) {
                    // Still loading: a coarser level (if any is at hand) as a backdrop, then the
                    // finer tiles already at hand over it. Zooming out, those are the tiles just
                    // shown, exact and up to date, so nothing flashes empty or out of date.
                    drawCoarseFallback(
                            graphics,
                            store,
                            textures,
                            linearSampler,
                            desiredLod,
                            tx,
                            tz,
                            sx0,
                            sy0,
                            sx1,
                            sy1,
                            !sweeping);
                    if (desiredLod > 0) {
                        drawFinerFallback(
                                graphics, store, textures, linearSampler, desiredLod, tx, tz, 0);
                    }
                }
            }
        }

        detail.render(
                graphics,
                minecraft,
                store,
                surfaceKey(),
                loadedTiles(store),
                width,
                height,
                top,
                viewCenterX,
                viewCenterZ,
                cxScreen,
                cyScreen,
                logZoom,
                targetLogZoom,
                mapAlpha,
                darkness());
        renderHeatmap(graphics, top, ppb);

        if (sweeping) {
            // The level the zoom ends at, over the area it ends on, nearest its center first.
            int targetBlocks = MapTile.TILE_PIXELS << targetLod;
            int fromTx = Math.floorDiv((int) Math.floor(targetX - targetHalfW), targetBlocks);
            int toTx = Math.floorDiv((int) Math.floor(targetX + targetHalfW), targetBlocks);
            int fromTz = Math.floorDiv((int) Math.floor(targetZ - targetHalfH), targetBlocks);
            int toTz = Math.floorDiv((int) Math.floor(targetZ + targetHalfH), targetBlocks);
            for (int tz = fromTz; tz <= toTz; tz++) {
                for (int tx = fromTx; tx <= toTx; tx++) {
                    MapTileStore.TileKey key =
                            new MapTileStore.TileKey(surfaceKey(), targetLod, tx, tz);
                    if (textures.cleanView(store, key) == null) {
                        store.requestViewTileAsync(surfaceKey(), targetLod, tx, tz);
                    }
                }
            }
            return;
        }
        // Prefetch 1 tile ring ahead in the direction of panning.
        int leadX = Math.abs(panVelX) > 2.0 ? (panVelX > 0 ? 1 : -1) : 0;
        int leadZ = Math.abs(panVelZ) > 2.0 ? (panVelZ > 0 ? 1 : -1) : 0;
        if (leadX != 0) {
            int aheadTx = leadX > 0 ? maxTx + 1 : minTx - 1;
            for (int tz = minTz; tz <= maxTz; tz++) {
                store.requestViewTileAsync(surfaceKey(), desiredLod, aheadTx, tz);
            }
        }
        if (leadZ != 0) {
            int aheadTz = leadZ > 0 ? maxTz + 1 : minTz - 1;
            for (int tx = minTx; tx <= maxTx; tx++) {
                store.requestViewTileAsync(surfaceKey(), desiredLod, tx, aheadTz);
            }
        }
    }

    /**
     * Draws a map image over an exact (unrounded) screen rectangle, lit by the light it keeps (see
     * {@link MapLighting}) by day or at night.
     */
    private void blitMap(
            GuiGraphicsExtractor graphics,
            GpuTextureView view,
            GpuSampler sampler,
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float u1,
            float v0,
            float v1) {
        blitImage(
                graphics,
                MapLighting.PIPELINE,
                MapLighting.vertexColor(mapAlpha, darkness()),
                view,
                sampler,
                x0,
                y0,
                x1,
                y1,
                u0,
                u1,
                v0,
                v1);
    }

    /**
     * Draws an image over an exact (unrounded) screen rectangle of the map with a vertex {@code
     * color}: for a plain image, white faded by {@link #mapAlpha} while switching to or from 3D.
     * The rectangle is placed through the pose, since the GUI's own rectangles snap to whole GUI
     * pixels.
     */
    private void blitImage(
            GuiGraphicsExtractor graphics,
            RenderPipeline pipeline,
            int color,
            GpuTextureView view,
            GpuSampler sampler,
            float x0,
            float y0,
            float x1,
            float y1,
            float u0,
            float u1,
            float v0,
            float v1) {
        int top = mapTop();
        Matrix3x2f pose = new Matrix3x2f(graphics.pose()).translate(x0, y0).scale(x1 - x0, y1 - y0);
        ((GuiGraphicsExtractorAccessor) graphics)
                .pocket$guiRenderState()
                .addGuiElement(
                        new BlitRenderState(
                                pipeline,
                                TextureSetup.singleTexture(view, sampler),
                                pose,
                                0,
                                0,
                                1,
                                1,
                                u0,
                                u1,
                                v0,
                                v1,
                                color,
                                new ScreenRectangle(0, top, width, Math.max(1, height - top))));
    }

    /** Draws a map image over the world square at ({@code wx0}, {@code wz0}) of {@code blocks}. */
    private void blitWorld(
            GuiGraphicsExtractor graphics,
            GpuTextureView view,
            GpuSampler sampler,
            double wx0,
            double wz0,
            double blocks) {
        double ppb = Math.pow(2.0, viewLogZoom);
        double cx = mapCenterScreenX() - viewCenterX * ppb;
        double cy = mapCenterScreenY() - viewCenterZ * ppb;
        blitMap(
                graphics,
                view,
                sampler,
                (float) (cx + wx0 * ppb),
                (float) (cy + wz0 * ppb),
                (float) (cx + (wx0 + blocks) * ppb),
                (float) (cy + (wz0 + blocks) * ppb),
                0.0F,
                1.0F,
                0.0F,
                1.0F);
    }

    /** A color with its alpha scaled by {@link #mapAlpha}. */
    private int fade(int argb) {
        if (mapAlpha >= 0.999F) return argb;
        int a = Math.round((argb >>> 24) * mapAlpha);
        return (a << 24) | (argb & 0xFFFFFF);
    }

    private GpuTextureView resolveTileTexture(
            MapTileStore store,
            MapTileTextures textures,
            int lod,
            int tx,
            int tz,
            boolean closeUp,
            boolean read) {
        MapTileStore.TileKey key = new MapTileStore.TileKey(surfaceKey(), lod, tx, tz);
        // Already drawn from what the tile holds: drawn as it is, the tile neither read nor drawn
        // again. Up close, the block textures drawn over it need the tile itself.
        GpuTextureView clean = textures.cleanView(store, key);
        if (clean != null) {
            if (closeUp && read && store.getLoadedTile(surfaceKey(), tx, tz) == null) {
                store.requestViewTileAsync(surfaceKey(), 0, tx, tz);
            }
            return clean;
        }
        if (lod == 0) {
            MapTile tile = store.getLoadedTile(surfaceKey(), tx, tz);
            if (tile == null) {
                // Tile is reloading from disk: its last uploaded image is still correct.
                if (read) store.requestViewTileAsync(surfaceKey(), 0, tx, tz);
                return textures.peekTextureView(key);
            }
            GpuTextureView view = textures.textureForLevel0(store, key, tile);
            return view != null ? view : textures.peekTextureView(key);
        }
        MapTileStore.LodTile lodTile = store.getLoadedLod(surfaceKey(), lod, tx, tz);
        if (lodTile == null) {
            if (read) store.requestViewTileAsync(surfaceKey(), lod, tx, tz);
            return textures.peekTextureView(key);
        }
        GpuTextureView view = textures.textureForLod(store, key, lodTile);
        return view != null ? view : textures.peekTextureView(key);
    }

    /** Finds the tiles of this dimension that are already in RAM, without loading any. */
    private MapTile.Tiles loadedTiles(MapTileStore store) {
        String dim = surfaceKey();
        return (tx, tz) -> store.peekLoadedTile(dim, tx, tz);
    }

    /**
     * Draws an already-resident or GPU-cached coarser LOD tile as a placeholder while the target
     * tile loads from disk. Never triggers extra disk loads for coarser levels when viewing LOD 0.
     */
    private void drawCoarseFallback(
            GuiGraphicsExtractor graphics,
            MapTileStore store,
            MapTileTextures textures,
            GpuSampler sampler,
            int targetLod,
            int tx,
            int tz,
            float sx0,
            float sy0,
            float sx1,
            float sy1,
            boolean read) {
        for (int coarse = targetLod + 1; coarse <= MapTileStore.MAX_LOD; coarse++) {
            int shift = coarse - targetLod;
            int ctx = tx >> shift;
            int ctz = tz >> shift;
            MapTileStore.TileKey cKey = new MapTileStore.TileKey(surfaceKey(), coarse, ctx, ctz);
            GpuTextureView view = textures.peekTextureView(cKey);
            if (view == null) {
                MapTileStore.LodTile lodTile = store.getLoadedLod(surfaceKey(), coarse, ctx, ctz);
                if (lodTile != null) {
                    view = textures.textureForLod(store, cKey, lodTile);
                } else if (read && targetLod > 0 && coarse == targetLod + 1) {
                    store.requestViewTileAsync(surfaceKey(), coarse, ctx, ctz);
                }
            }
            if (view != null) {
                int span = 1 << shift;
                int subX = tx - (ctx << shift);
                int subZ = tz - (ctz << shift);
                float u0 = subX / (float) span;
                float u1 = (subX + 1) / (float) span;
                float v0 = subZ / (float) span;
                float v1 = (subZ + 1) / (float) span;
                blitMap(graphics, view, sampler, sx0, sy0, sx1, sy1, u0, u1, v0, v1);
                return;
            }
        }
    }

    /**
     * Over a downsampled tile built before recent changes, draws the changed level-0 tiles that are
     * in RAM, so areas just explored or filled in show at once instead of after the rebuild.
     */
    private void drawStaleOverlay(
            GuiGraphicsExtractor graphics,
            MapTileStore store,
            MapTileTextures textures,
            GpuSampler sampler,
            int level,
            int tx,
            int tz) {
        int blocks = MapTile.TILE_PIXELS;
        for (MapTileStore.TileKey key : store.staleUnder(surfaceKey(), level, tx, tz)) {
            GpuTextureView view = residentView(store, textures, 0, key.tx(), key.tz());
            if (view != null) {
                blitWorld(graphics, view, sampler, key.tx() * blocks, key.tz() * blocks, blocks);
            }
        }
    }

    /**
     * Draws the four children of a missing tile from the next finer level (recursing at most two
     * levels down) using textures already on the GPU or tiles already in RAM.
     */
    private void drawFinerFallback(
            GuiGraphicsExtractor graphics,
            MapTileStore store,
            MapTileTextures textures,
            GpuSampler sampler,
            int level,
            int tx,
            int tz,
            int depth) {
        int childLevel = level - 1;
        int childBlocks = MapTile.TILE_PIXELS << childLevel;
        for (int dz = 0; dz < 2; dz++) {
            for (int dx = 0; dx < 2; dx++) {
                int ctx = (tx << 1) + dx;
                int ctz = (tz << 1) + dz;
                GpuTextureView view = residentView(store, textures, childLevel, ctx, ctz);
                if (view != null) {
                    blitWorld(
                            graphics,
                            view,
                            sampler,
                            (double) ctx * childBlocks,
                            (double) ctz * childBlocks,
                            childBlocks);
                } else if (depth < 1 && childLevel > 0) {
                    drawFinerFallback(
                            graphics, store, textures, sampler, childLevel, ctx, ctz, depth + 1);
                }
            }
        }
    }

    /** A texture for a tile that needs no disk read: resident in RAM, or already uploaded. */
    private GpuTextureView residentView(
            MapTileStore store, MapTileTextures textures, int level, int tx, int tz) {
        MapTileStore.TileKey key = new MapTileStore.TileKey(surfaceKey(), level, tx, tz);
        // From the tile in RAM when it is there: its uploaded image may predate recent changes,
        // and is brought up to date on the way. Else the last uploaded image, as it is.
        GpuTextureView view = null;
        if (level == 0) {
            MapTile tile = store.peekLoadedTile(surfaceKey(), tx, tz);
            if (tile != null) {
                store.getLoadedTile(surfaceKey(), tx, tz); // pin: it is drawn this frame
                view = textures.textureForLevel0(store, key, tile);
            }
        } else {
            MapTileStore.LodTile lod = store.getLoadedLod(surfaceKey(), level, tx, tz);
            if (lod != null) view = textures.textureForLod(store, key, lod);
        }
        return view != null ? view : textures.peekTextureView(key);
    }

    /**
     * The chunks selected in this dimension over the flat map: a wash over each, and a line along
     * the edges where a selected area ends.
     */
    private void renderChunkSelection(GuiGraphicsExtractor graphics, int top) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null) return;
        MapChunkSelection selection = map.selection();
        int count = selection.count(dimension);
        if (count == 0) return;
        double ppb = Math.pow(2.0, viewLogZoom);
        int color = PocketClient.settings().mapSelectionColor.get();
        int wash = fadeColor(washOf(color), mapAlpha);
        // Lines only where a chunk is big enough on screen to show them.
        int edge = ppb * 16.0 >= 4.0 ? fadeColor(color, mapAlpha) : 0;
        MapChunkSelection.Extent extent = selection.extent(dimension);
        // On whole screen pixels, as the map under it is drawn: whole GUI pixels (several screen
        // pixels each) made it step against the map while zooming.
        int line = beginScreenPixels(graphics);
        if (extent.filled()) {
            // An area, however many chunks: drawn whole, as its chunks would be together.
            drawSelectedArea(graphics, extent, wash, edge, line);
            graphics.pose().popMatrix();
            return;
        }
        int minCx =
                Math.floorDiv((int) Math.floor(screenToWorldX(0, viewLogZoom, viewCenterX)), 16);
        int maxCx =
                Math.floorDiv(
                        (int) Math.floor(screenToWorldX(width, viewLogZoom, viewCenterX)), 16);
        int minCz =
                Math.floorDiv((int) Math.floor(screenToWorldZ(top, viewLogZoom, viewCenterZ)), 16);
        int maxCz =
                Math.floorDiv(
                        (int) Math.floor(screenToWorldZ(height, viewLogZoom, viewCenterZ)), 16);
        selectionPixels.clear();
        long visible = (long) (maxCx - minCx + 1) * (maxCz - minCz + 1);
        if (visible <= count) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                for (int cx = minCx; cx <= maxCx; cx++) {
                    if (selection.contains(dimension, cx, cz)) {
                        drawSelectedChunk(graphics, selection, cx, cz, wash, edge, line);
                    }
                }
            }
        } else {
            LongIterator it = selection.chunks(dimension).iterator();
            while (it.hasNext()) {
                long chunk = it.nextLong();
                int cx = ChunkPos.getX(chunk);
                int cz = ChunkPos.getZ(chunk);
                if (cx < minCx || cx > maxCx || cz < minCz || cz > maxCz) continue;
                drawSelectedChunk(graphics, selection, cx, cz, wash, edge, line);
            }
        }
        graphics.pose().popMatrix();
    }

    /**
     * The areas of the saved scans shown (see the Scans tab's Show area), in each scan's area
     * color: a wash and a line around each, and diagonal stripes over the chunks a scan has yet to
     * check. Over the map and the heatmap, under the chunk selection.
     */
    private void renderScanAreas(GuiGraphicsExtractor graphics, int top) {
        if (!PocketClient.settings().mapScanAreas.get()) return;
        BlockScanner scans = PocketClient.scans();
        if (scans == null || minecraft == null || dimension == null) return;
        if (!scans.available(minecraft)) return;
        List<BlockScanner.MapArea> areas = scans.mapAreas(dimension);
        if (areas.isEmpty()) return;
        // On whole screen pixels, like the selection (see renderChunkSelection).
        int line = beginScreenPixels(graphics);
        for (BlockScanner.MapArea area : areas) {
            BlockScanner.Bounds b = area.bounds();
            // At least a pixel across, however far out.
            int x0 = screenPixelX(b.minX());
            int x1 = Math.max(x0 + 1, screenPixelX(b.maxX() + 1.0));
            int z0 = screenPixelZ(b.minZ());
            int z1 = Math.max(z0 + 1, screenPixelZ(b.maxZ() + 1.0));
            int edge = fadeColor(area.color(), mapAlpha);
            // Light enough that the terrain under it keeps its colors.
            graphics.fill(x0, z0, x1, z1, fadeColor(washOf(area.color()), mapAlpha * 0.5F));
            if (area.pending() != null) drawPendingChunks(graphics, top, area, x0, z0, x1, z1);
            graphics.fill(x0, z0, x1, z0 + line, edge);
            graphics.fill(x0, z1 - line, x1, z1, edge);
            graphics.fill(x0, z0, x0 + line, z1, edge);
            graphics.fill(x1 - line, z0, x1, z1, edge);
        }
        graphics.pose().popMatrix();
    }

    /**
     * Stripes the chunks of a scan area that its scan has yet to check, within the area's box
     * ({@code minX} to {@code maxX}, {@code minZ} to {@code maxZ}, in screen pixels): chunks reach
     * past an area that does not start or end on their edges. Runs that meet on screen are drawn as
     * one, and so are rows whose runs cover the same pixels, so a large area takes few draws. Far
     * out, where a chunk row spans less than a screen pixel, one row stands for each pixel.
     */
    private void drawPendingChunks(
            GuiGraphicsExtractor graphics,
            int top,
            BlockScanner.MapArea area,
            int minX,
            int minZ,
            int maxX,
            int maxZ) {
        PendingRuns runs = area.pending();
        int minCx =
                Math.floorDiv((int) Math.floor(screenToWorldX(0, viewLogZoom, viewCenterX)), 16);
        int maxCx =
                Math.floorDiv(
                        (int) Math.floor(screenToWorldX(width, viewLogZoom, viewCenterX)), 16);
        int minCz =
                Math.max(
                        runs.minCz(),
                        Math.floorDiv(
                                (int) Math.floor(screenToWorldZ(top, viewLogZoom, viewCenterZ)),
                                16));
        int maxCz =
                Math.min(
                        runs.maxCz(),
                        Math.floorDiv(
                                (int) Math.floor(screenToWorldZ(height, viewLogZoom, viewCenterZ)),
                                16));
        if (minCx > maxCx || minCz > maxCz) return;
        double chunkPixels = Math.pow(2.0, viewLogZoom) * 16.0 * guiScale();
        int step = chunkPixels >= 1.0 ? 1 : (int) Math.ceil(1.0 / chunkPixels);
        Stripes stripes = new Stripes(graphics, fadeColor(area.color(), mapAlpha * 0.5F));
        IntArrayList pixels = new IntArrayList();
        IntArrayList above = new IntArrayList();
        int aboveZ0 = 0, aboveZ1 = 0;
        for (int cz = minCz; cz <= maxCz; cz += step) {
            int z0 = Math.max(minZ, screenPixelZ(cz * 16.0));
            int z1 =
                    Math.min(
                            maxZ,
                            Math.max(z0 + 1, screenPixelZ(Math.min(cz + step, maxCz + 1) * 16.0)));
            // The row's runs on screen, those that meet joined: pairs of first and end pixel.
            pixels.clear();
            int[] row = runs.row(cz);
            for (int i = 0; i < row.length; i += 2) {
                if (row[i + 1] < minCx || row[i] > maxCx) continue;
                int x0 = Math.max(minX, screenPixelX(Math.max(row[i], minCx) * 16.0));
                int x1 =
                        Math.min(
                                maxX,
                                Math.max(
                                        x0 + 1,
                                        screenPixelX((Math.min(row[i + 1], maxCx) + 1) * 16.0)));
                if (x1 <= x0) continue;
                int last = pixels.size() - 1;
                if (last > 0 && x0 <= pixels.getInt(last)) {
                    pixels.set(last, Math.max(pixels.getInt(last), x1));
                } else {
                    pixels.add(x0);
                    pixels.add(x1);
                }
            }
            if (z0 == aboveZ1 && pixels.equals(above)) {
                aboveZ1 = z1;
                continue;
            }
            stripes.draw(above, aboveZ0, aboveZ1);
            IntArrayList swap = above;
            above = pixels;
            pixels = swap;
            aboveZ0 = z0;
            aboveZ1 = z1;
        }
        stripes.draw(above, aboveZ0, aboveZ1);
    }

    /**
     * Draws stripes in one color over runs of screen pixels. They stay on the world as the map
     * pans: each run starts its pattern where a tile from the world's origin would.
     */
    private final class Stripes {
        private final GuiGraphicsExtractor graphics;
        private final int color;
        private final GpuTextureView pattern = hatch.view();
        private final GpuSampler repeat =
                RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST);
        private final float originX = Math.floorMod(screenPixelX(0.0), MapHatch.PERIOD);
        private final float originZ = Math.floorMod(screenPixelZ(0.0), MapHatch.PERIOD);

        Stripes(GuiGraphicsExtractor graphics, int color) {
            this.graphics = graphics;
            this.color = color;
        }

        /**
         * Each run in {@code runs} (pairs of first and end pixel), from {@code z0} to {@code z1}.
         */
        void draw(IntArrayList runs, int z0, int z1) {
            if (z1 <= z0) return;
            for (int i = 0; i < runs.size(); i += 2) {
                int x0 = runs.getInt(i), x1 = runs.getInt(i + 1);
                blitImage(
                        graphics,
                        RenderPipelines.GUI_TEXTURED,
                        color,
                        pattern,
                        repeat,
                        x0,
                        z0,
                        x1,
                        z1,
                        (x0 - originX) / MapHatch.PERIOD,
                        (x1 - originX) / MapHatch.PERIOD,
                        (z0 - originZ) / MapHatch.PERIOD,
                        (z1 - originZ) / MapHatch.PERIOD);
            }
        }
    }

    /**
     * A faint outline of the chunk under the cursor on the flat map, where a right drag would start
     * (or end) a selection: only once chunks are big enough on screen to point at, and not while
     * the map is moved or a menu, a waypoint or a button is under the cursor. While a right drag
     * selects, it marks the area's far corner instead, which stops where an area can span no
     * further.
     */
    private void renderChunkHover(
            GuiGraphicsExtractor graphics, int top, int mouseX, int mouseY, Waypoint hovered) {
        outlineShown = false;
        if (contextMenu != null || tilt3D > 0.02) return;
        if ((drag == Drag.PAN || drag == Drag.ROTATE) && pressDragged) return;
        if (Math.pow(2.0, viewLogZoom) * 16.0 < 6.0) return;
        int cx;
        int cz;
        if (drag == Drag.SELECT && pressDragged && selectStarted) {
            cx = selectChunkX;
            cz = selectChunkZ;
        } else {
            if (mouseY < top || hovered != null) return;
            for (GuiEventListener child : children()) {
                if (child.isMouseOver(mouseX, mouseY)) return;
            }
            cx = chunkXAt(mouseX);
            cz = chunkZAt(mouseY);
        }
        outlineShown = true;
        outlinedChunkX = cx;
        outlinedChunkZ = cz;
        // On whole screen pixels, like the selection (see renderChunkSelection).
        int line = beginScreenPixels(graphics);
        int x0 = screenPixelX(cx * 16.0);
        int x1 = screenPixelX(cx * 16.0 + 16.0);
        int z0 = screenPixelZ(cz * 16.0);
        int z1 = screenPixelZ(cz * 16.0 + 16.0);
        int color = PocketClient.settings().mapHoverColor.get();
        int edge = fadeColor(color, mapAlpha);
        graphics.fill(x0, z0, x1, z1, fadeColor(washOf(color), mapAlpha));
        graphics.fill(x0, z0, x1, z0 + line, edge);
        graphics.fill(x0, z1 - line, x1, z1, edge);
        graphics.fill(x0, z0 + line, x0 + line, z1 - line, edge);
        graphics.fill(x1 - line, z0 + line, x1, z1 - line, edge);
        graphics.pose().popMatrix();
    }

    /**
     * A selection that fills its box, as one wash and a line around it: the same pixels as its
     * chunks drawn one by one (see drawSelectedChunk), the last at least a pixel past its start.
     */
    private void drawSelectedArea(
            GuiGraphicsExtractor graphics,
            MapChunkSelection.Extent extent,
            int wash,
            int edge,
            int line) {
        int x0 = screenPixelX(extent.minX());
        int x1 = Math.max(screenPixelX(extent.maxX() - 15) + 1, screenPixelX(extent.maxX() + 1));
        int z0 = screenPixelZ(extent.minZ());
        int z1 = Math.max(screenPixelZ(extent.maxZ() - 15) + 1, screenPixelZ(extent.maxZ() + 1));
        graphics.fill(x0, z0, x1, z1, wash);
        if (edge == 0) return;
        graphics.fill(x0, z0, x1, z0 + line, edge);
        graphics.fill(x0, z1 - line, x1, z1, edge);
        graphics.fill(x0, z0, x0 + line, z1, edge);
        graphics.fill(x1 - line, z0, x1, z1, edge);
    }

    private void drawSelectedChunk(
            GuiGraphicsExtractor graphics,
            MapChunkSelection selection,
            int cx,
            int cz,
            int wash,
            int edge,
            int line) {
        // Rounded from block coordinates, so neighboring chunks meet with no gap or overlap; at
        // least a pixel each, as far out a chunk spans less (or it would show as stripes).
        int x0 = screenPixelX(cx * 16.0);
        int x1 = Math.max(x0 + 1, screenPixelX(cx * 16.0 + 16.0));
        int z0 = screenPixelZ(cz * 16.0);
        int z1 = Math.max(z0 + 1, screenPixelZ(cz * 16.0 + 16.0));
        // Far out several chunks share a pixel: washed once, like the rest of the selection.
        if (x1 - x0 == 1 && z1 - z0 == 1 && !selectionPixels.add(ChunkPos.pack(x0, z0))) return;
        graphics.fill(x0, z0, x1, z1, wash);
        if (edge == 0) return;
        if (!selection.contains(dimension, cx, cz - 1)) graphics.fill(x0, z0, x1, z0 + line, edge);
        if (!selection.contains(dimension, cx, cz + 1)) graphics.fill(x0, z1 - line, x1, z1, edge);
        if (!selection.contains(dimension, cx - 1, cz)) graphics.fill(x0, z0, x0 + line, z1, edge);
        if (!selection.contains(dimension, cx + 1, cz)) graphics.fill(x1 - line, z0, x1, z1, edge);
    }

    /**
     * Pushes a pose in which GUI rectangles land on whole screen pixels rather than whole GUI
     * pixels, for {@link #screenPixelX} and {@link #screenPixelZ}; the caller pops it. Returns a
     * line one GUI pixel wide, in screen pixels.
     */
    private int beginScreenPixels(GuiGraphicsExtractor graphics) {
        float g = (float) guiScale();
        graphics.pose().pushMatrix();
        graphics.pose().scale(1.0F / g, 1.0F / g);
        return Math.max(1, Math.round(g));
    }

    /** The screen pixel column nearest a world x (see beginScreenPixels). */
    private int screenPixelX(double wx) {
        return (int) Math.round(worldToScreenX(wx) * guiScale());
    }

    /** The screen pixel row nearest a world z (see beginScreenPixels). */
    private int screenPixelZ(double wz) {
        return (int) Math.round(worldToScreenZ(wz) * guiScale());
    }

    /** Screen pixels per GUI pixel. */
    private double guiScale() {
        return minecraft == null ? 1.0 : minecraft.getWindow().getGuiScale();
    }

    private double worldToScreenX(double wx) {
        return mapCenterScreenX() + (wx - viewCenterX) * Math.pow(2.0, viewLogZoom);
    }

    private double worldToScreenZ(double wz) {
        return mapCenterScreenY() + (wz - viewCenterZ) * Math.pow(2.0, viewLogZoom);
    }

    /** The wash inside an outline of this color: the same color, a quarter as opaque. */
    private static int washOf(int edge) {
        return ((edge >>> 24) / 4) << 24 | (edge & 0xFFFFFF);
    }

    /** An ARGB color with its alpha scaled by {@code alpha} (0 to 1). */
    private static int fadeColor(int argb, float alpha) {
        int a = Math.round((argb >>> 24) * alpha);
        return a << 24 | (argb & 0xFFFFFF);
    }

    private void renderPlayerMarker(GuiGraphicsExtractor graphics, int top) {
        if (minecraft == null || minecraft.player == null || minecraft.level == null) return;
        if (!Objects.equals(dimension, minecraft.level.dimension().identifier().toString())) return;

        double ppb = Math.pow(2.0, viewLogZoom);
        double exactX = mapCenterScreenX() + (minecraft.player.getX() - viewCenterX) * ppb;
        double exactY = mapCenterScreenY() + (minecraft.player.getZ() - viewCenterZ) * ppb;
        if (exactX < -16 || exactX > width + 16 || exactY < top - 16 || exactY > height + 16) {
            return;
        }
        // On the nearest screen pixel (between GUI pixels too), so it stays put as the map zooms.
        MarkerIcons.drawPlayerArrow(
                graphics,
                (float) onScreenPixel(exactX),
                (float) onScreenPixel(exactY),
                minecraft.player.getYRot(),
                1.0F);
    }

    /** Tools showing in the top-right group (sync joins only where the server offers it). */
    private int visibleTools() {
        return 4 + (syncShown ? 1 : 0);
    }

    /**
     * Lays out the go-to field when it is open: in the bar, left of the tools, or below them when
     * the bar leaves it too little room.
     */
    private void addGoToField(int barY, int barLeft) {
        // Laid out again (a resize, another tool): what was typed stays.
        if (goToField != null) goToDraft = goToField.getValue();
        goToField = null;
        goToBelow = false;
        if (!goToOpen) return;
        int toolsX = width - 8 - visibleTools() * MapToolButton.WIDTH;
        int fieldWidth = Math.min(120, toolsX - 4 - barLeft);
        int fieldX = toolsX - 4 - fieldWidth;
        int fieldY = barY;
        if (fieldWidth < 72) {
            goToBelow = true;
            fieldWidth = Math.min(120, width - 16);
            fieldX = width - 8 - fieldWidth;
            fieldY = rightColumnY(mapTop());
        }
        goToField =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                fieldX,
                                fieldY,
                                fieldWidth,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Go to coordinates")));
        goToField.setMaxLength(64);
        goToField.setHint(UiText.component("X Z"));
        goToField.setValue(goToDraft);
        goToField.setResponder(this::goToChanged);
        goToChanged(goToDraft);
    }

    /** Opens the go-to field with the map's center to edit, or closes it. */
    private void toggleGoTo() {
        if (goToOpen) {
            closeGoTo();
            return;
        }
        goToOpen = true;
        goToDraft = (int) Math.floor(targetCenterX) + " " + (int) Math.floor(targetCenterZ);
        rebuildWidgets();
        // Focused next frame: the click on the tool hands it focus once its press returns.
        focusGoTo = true;
    }

    private void closeGoTo() {
        if (!goToOpen) return;
        if (goToField != null) goToDraft = goToField.getValue();
        goToOpen = false;
        rebuildWidgets();
    }

    /** Typed coordinates turn red while they cannot be read. */
    private void goToChanged(String text) {
        boolean valid = text.isBlank() || MapActions.parseCoordinates(text) != null;
        goToField.setTextColor(valid ? PocketStyle.TEXT : PocketStyle.RED);
        goToField.setTooltip(
                valid
                        ? Tooltip.create(UiText.component("Press Enter to go there."))
                        : Tooltip.create(UiText.component("Type coordinates as X Z or X Y Z.")));
    }

    /** Centers the map on the typed coordinates (and closes the field), if they can be read. */
    private void goToTyped() {
        double[] at = MapActions.parseCoordinates(goToField.getValue());
        if (at == null) return;
        targetCenterX = clampCoord(at[0]);
        targetCenterZ = clampCoord(at[2]);
        if (!Double.isNaN(at[1])) {
            targetFocusY = at[1];
            followTerrain = false;
        }
        hasZoomAnchor = false;
        glideX = 0;
        glideZ = 0;
        lastViewMoveNanos = System.nanoTime();
        closeGoTo();
    }

    private boolean typingGoTo() {
        return goToField != null && goToField.isFocused();
    }

    private static boolean syncAvailable() {
        MapClientService map = PocketClient.map();
        return map != null && map.syncAvailable();
    }

    private boolean syncRunning() {
        MapClientService map = PocketClient.map();
        return map != null && map.sync().running();
    }

    /** Stops a running sync (of whichever map), or starts syncing the map on screen. */
    private void toggleSync() {
        MapClientService map = PocketClient.map();
        if (map == null) return;
        if (map.sync().running()) {
            map.cancelSync();
            showNotice(UiText.component("Map sync stopped"));
        } else if (!map.startSync(surfaceKey())) {
            showNotice(UiText.component("The map cannot sync right now"));
        }
    }

    /** Where the right-hand column continues below the tool group. */
    private int rightColumnY(int top) {
        return top + 6 + PocketStyle.CONTROL_HEIGHT + 4;
    }

    private void renderHudOverlay(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int top = mapTop();
        int bottom = height - 8;
        boolean in3D = mode3D || tilt3D > 0.02;
        int statusY = rightColumnY(top);
        if (goToBelow) statusY += PocketStyle.CONTROL_HEIGHT + 4;
        if (in3D) {
            render3DCompass(graphics, statusY);
            statusY += COMPASS_SIZE + 4;
        }
        renderStatusBadge(graphics, statusY);

        if (in3D) {
            int readout =
                    renderReadout(
                            graphics,
                            8,
                            bottom - READOUT_HEIGHT,
                            width - 16,
                            (int) Math.floor(viewCenterX),
                            (int) Math.floor(focusY),
                            (int) Math.floor(viewCenterZ),
                            null);
            render3DHint(graphics, bottom, 8 + readout + 8);
            return;
        }

        if (legendShown() && !legendHasPicker) renderHeatmapLegend(graphics);

        int scaleBarX = renderScaleBar(graphics, bottom);
        List<String> selected = selectionReadout();
        int x = 8;
        if (mouseY >= top && contextMenu == null) {
            int bx = (int) Math.floor(screenToWorldX(mouseX, viewLogZoom, viewCenterX));
            int bz = (int) Math.floor(screenToWorldZ(mouseY, viewLogZoom, viewCenterZ));
            keepTileAt(bx, bz);
            short surfaceY = lookupSurfaceHeight(bx, bz);
            // The biome name shortens first, so the selection's count keeps its place.
            int keep = selected.isEmpty() ? 0 : selectionReadoutWidth(selected.subList(0, 1)) + 4;
            x +=
                    renderReadout(
                                    graphics,
                                    8,
                                    bottom - READOUT_HEIGHT,
                                    scaleBarX - 8 - 8 - keep,
                                    bx,
                                    surfaceY == SurfaceData.NO_HEIGHT ? null : (int) surfaceY,
                                    bz,
                                    lookupBiomeName(bx, bz))
                            + 4;
        }
        renderSelectionReadout(graphics, selected, x, bottom - READOUT_HEIGHT, scaleBarX - 8 - x);
    }

    private static final int READOUT_HEIGHT = 16;

    /**
     * The chunks selected in this dimension, on the coordinates' row at {@code x}: a swatch in the
     * selection's color, how many, then quietly the box they span, which goes first when {@code
     * room} is short (and the whole readout after it).
     */
    private void renderSelectionReadout(
            GuiGraphicsExtractor graphics, List<String> parts, int x, int y, int room) {
        if (parts.isEmpty()) return;
        if (selectionReadoutWidth(parts) > room) parts = parts.subList(0, 1);
        int w = selectionReadoutWidth(parts);
        if (w > room) return;
        PocketStyle.glass(graphics, x, y, w, READOUT_HEIGHT);
        int swatch = 0xFF000000 | PocketClient.settings().mapSelectionColor.get();
        graphics.fill(x + 6, y + 5, x + 11, y + 10, swatch);
        int tx = x + 15;
        for (int i = 0; i < parts.size(); i++) {
            graphics.text(
                    font,
                    parts.get(i),
                    tx,
                    y + 4,
                    i == 0 ? PocketStyle.TEXT : PocketStyle.MUTED,
                    false);
            tx += font.width(parts.get(i)) + 8;
        }
    }

    /** How wide the selection readout is with these of its parts. */
    private int selectionReadoutWidth(List<String> parts) {
        int w = 15 + 6 - 8;
        for (String part : parts) w += font.width(part) + 8;
        return w;
    }

    /**
     * The selection readout's parts: the chunks selected in this dimension, then the box they span
     * in blocks (east-west by north-south); none without a selection.
     */
    private List<String> selectionReadout() {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null) return List.of();
        MapChunkSelection.Extent extent = map.selection().extent(dimension);
        if (extent == null) return List.of();
        return List.of(
                extent.chunks() == 1
                        ? UiText.text("1 chunk")
                        : UiText.format("%s chunks", extent.chunks()),
                UiText.format(
                        "%s × %s blocks",
                        extent.maxX() - extent.minX() + 1, extent.maxZ() - extent.minZ() + 1));
    }

    /**
     * The lowest and highest block of a dimension: the world's own where the player is, else as the
     * server mod reports it, else that of the dimension type of the same name, else the player's
     * world's.
     */
    private int[] worldHeight(String dim) {
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null) return new int[] {-64, 319};
        if (dim.equals(level.dimension().identifier().toString())) {
            return new int[] {level.getMinY(), level.getMinY() + level.getHeight() - 1};
        }
        // The client is not told which dimension type another dimension has. Without the server
        // mod, only vanilla's dimensions share their type's name.
        int[] reported = PocketClient.map().serverDimensionHeight(dim);
        if (reported != null) return reported;
        Identifier id = Identifier.tryParse(dim);
        var type =
                id == null
                        ? null
                        : level.registryAccess()
                                .lookupOrThrow(Registries.DIMENSION_TYPE)
                                .getValue(id);
        return type == null
                ? new int[] {level.getMinY(), level.getMinY() + level.getHeight() - 1}
                : new int[] {type.minY(), type.minY() + type.height() - 1};
    }

    private static final int COMPASS_SIZE = 30;

    /**
     * The coordinates under the cursor (or the 3D focus): axis letters quiet, numbers bright, and
     * the biome after a divider when it is known and fits in {@code maxWidth}.
     */
    private int renderReadout(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int maxWidth,
            int bx,
            Integer by,
            int bz,
            String biome) {
        List<String> parts = new ArrayList<>();
        parts.add("X");
        parts.add(Integer.toString(bx));
        if (by != null) {
            parts.add("Y");
            parts.add(Integer.toString(by));
        }
        parts.add("Z");
        parts.add(Integer.toString(bz));
        int w = 6;
        for (int i = 0; i < parts.size(); i++) {
            w += font.width(parts.get(i)) + (i % 2 == 0 ? 3 : 8);
        }
        w -= 8;
        if (biome != null) {
            // A long biome name shortens, or goes, rather than run into the scale bar.
            int room = maxWidth - w - 13 - 6;
            biome = room >= 24 ? PocketStyle.fit(font, biome, room) : null;
        }
        if (biome != null) w += 13 + font.width(biome);
        w += 6;
        PocketStyle.glass(graphics, x, y, w, READOUT_HEIGHT);
        int tx = x + 6;
        int ty = y + 4;
        for (int i = 0; i < parts.size(); i++) {
            boolean axis = i % 2 == 0;
            graphics.text(
                    font, parts.get(i), tx, ty, axis ? PocketStyle.MUTED : PocketStyle.TEXT, false);
            tx += font.width(parts.get(i)) + (axis ? 3 : 8);
        }
        if (biome != null) {
            tx -= 2;
            graphics.fill(tx, y + 4, tx + 1, y + READOUT_HEIGHT - 4, PocketStyle.LINE_STRONG);
            graphics.text(font, biome, tx + 6, ty, PocketStyle.MUTED, false);
        }
        return w;
    }

    /**
     * A small surveyor's scale bar on one line: alternating light and dark segments, then the
     * distance they span. Returns its left edge.
     */
    private int renderScaleBar(GuiGraphicsExtractor graphics, int bottom) {
        double ppb = Math.pow(2.0, viewLogZoom);
        int blocks = chooseScaleBarBlocks(ppb);
        int barPx = Math.max(16, (int) Math.round(blocks * ppb));
        int segments = barPx >= 40 ? 4 : 2;
        barPx -= barPx % segments;
        String label = UiText.format("%s m", blocks);
        int labelW = font.width(label);
        int boxH = 13;
        int boxW = 5 + barPx + 5 + labelW + 5;
        int boxX = width - 8 - boxW;
        int boxY = bottom - boxH;
        PocketStyle.glass(graphics, boxX, boxY, boxW, boxH);
        int bx = boxX + 5;
        int by = boxY + 5;
        graphics.fill(bx - 1, by - 1, bx + barPx + 1, by + 4, 0xFF0C0C0E);
        int segment = barPx / segments;
        for (int i = 0; i < segments; i++) {
            graphics.fill(
                    bx + i * segment,
                    by,
                    bx + (i + 1) * segment,
                    by + 3,
                    i % 2 == 0 ? PocketStyle.SIGNAL : 0xFF3A3A3E);
        }
        graphics.text(font, label, bx + barPx + 5, boxY + 3, PocketStyle.TEXT, false);
        return boxX;
    }

    /** Confirms a quick action (such as a copy) in the status chip for a moment, and aloud. */
    private void showNotice(Component text) {
        notice = text.getString();
        noticeUntilNanos = System.nanoTime() + NOTICE_NANOS;
        minecraft.getNarrator().saySystemNow(text);
    }

    /** Says when a refresh of the selection has got every answer. */
    private void announceRefresh() {
        MapClientService map = PocketClient.map();
        if (map == null || map.refreshesFinished() == refreshesSeen) return;
        refreshesSeen = map.refreshesFinished();
        showNotice(UiText.component("Selection refreshed"));
    }

    /** Background work in progress, as a quiet chip with a slowly pulsing dot. */
    private void renderStatusBadge(GuiGraphicsExtractor graphics, int y) {
        MapClientService map = PocketClient.map();
        if (map == null) return;
        String status = null;
        double progress = -1.0;
        boolean showingNotice = notice != null && System.nanoTime() < noticeUntilNanos;
        if (showingNotice) {
            status = notice;
        } else if (mode3D
                && !map.voxelStream().isSettled()
                && map.voxelStream().pendingVisibleCount() > 0) {
            status = UiText.text("Loading 3D chunks");
        } else if (mode3D && map.voxelStream().leftOut()) {
            status = UiText.text("3D map cache full: some chunks show the 2D map");
        } else if (map.sync().running()) {
            status = MapSyncHud.status(map.sync(), map.syncingFast(), map.syncNanos());
            progress = map.sync().progress();
        } else if (map.refreshing()) {
            progress = map.refreshProgress();
            status =
                    UiText.format("Refreshing selection: %s%%", (int) Math.floor(progress * 100.0));
        } else if (!mode3D && map.filling()) {
            // The 2D map's own requests only run in 2D.
            status = UiText.text("Filling in the map");
        } else if (!mode3D && map.updating()) {
            status = UiText.text("Updating changed areas");
        }
        if (status == null) return;
        int w = font.width(status) + 20;
        int h = 16;
        int x = width - 8 - w;
        if (x < 8) return;
        PocketStyle.glass(graphics, x, y, w, h);
        if (showingNotice) {
            graphics.text(font, status, x + 10, y + 4, PocketStyle.TEXT, false);
            return;
        }
        double phase = (System.nanoTime() % 1_600_000_000L) / 1_600_000_000.0;
        int alpha =
                (int) Math.round(255 * (0.35 + 0.65 * (0.5 + 0.5 * Math.cos(phase * Math.PI * 2))));
        graphics.fill(
                x + 6, y + 6, x + 10, y + 10, (alpha << 24) | (PocketStyle.SIGNAL & 0xFFFFFF));
        graphics.text(font, status, x + 14, y + 4, PocketStyle.MUTED, false);
        if (progress >= 0.0) {
            // How far a sync is, along the chip's bottom edge.
            int barW = w - 4;
            graphics.fill(x + 2, y + h - 2, x + 2 + barW, y + h - 1, PocketStyle.LINE_STRONG);
            graphics.fill(
                    x + 2,
                    y + h - 2,
                    x + 2 + (int) Math.round(barW * progress),
                    y + h - 1,
                    PocketStyle.SIGNAL);
        }
    }

    /** Which way north is in the 3D view, under the tools. */
    private void render3DCompass(GuiGraphicsExtractor graphics, int y) {
        int size = COMPASS_SIZE;
        int x = width - size - 8;
        PocketStyle.glass(graphics, x, y, size, size);
        int cx = x + size / 2;
        int cy = y + size / 2;
        // At orbitYaw = 0 camera looks North (-Z), so North is straight up (-Y on screen).
        // Rotating camera clockwise (+orbitYaw moves camera toward +X) turns North rightward (+X).
        double nx = Math.sin(camYaw());
        double ny = -Math.cos(camYaw());
        for (int step = -4; step <= 4; step++) {
            int px = cx + (int) Math.round(nx * step);
            int py = cy + (int) Math.round(ny * step);
            int color = step >= 1 ? PocketStyle.AMBER : PocketStyle.MUTED;
            graphics.fill(px, py, px + 1, py + 1, color);
        }
        String north = UiText.text("N");
        int labelX = cx + (int) Math.round(nx * 10.0) - font.width(north) / 2;
        int labelY = cy + (int) Math.round(ny * 10.0) - 4;
        graphics.text(
                font,
                north,
                Math.clamp(labelX, x + 2, x + size - font.width(north) - 2),
                Math.clamp(labelY, y + 2, y + size - 9),
                PocketStyle.TEXT,
                false);
    }

    /**
     * The 3D controls, shown for a few seconds after switching to 3D (and on the 3D button's
     * tooltip after that); a warning instead when zooming out further would leave 3D.
     */
    private void render3DHint(GuiGraphicsExtractor graphics, int bottom, int left) {
        double maxDist = maxOrbitDistanceForArea(currentMax3DArea());
        boolean nearLimit = mode3D && targetOrbitDistance >= maxDist * 0.90;
        long shown = System.nanoTime() - entered3DNanos;
        float alpha = nearLimit ? 1.0F : (float) Math.clamp((HINT_NANOS - shown) / 1.0e9, 0.0, 1.0);
        if (alpha <= 0.05F) return;
        String hint =
                nearLimit
                        ? UiText.text("Zoom out further to return to 2D")
                        : UiText.text("Drag to orbit, right-drag to pan, scroll to zoom");
        String fitted = PocketStyle.fit(font, hint, Math.max(40, width - left - 20));
        int w = font.width(fitted) + 12;
        int x = width - 8 - w;
        if (x < left) return;
        int y = bottom - READOUT_HEIGHT;
        int a = Math.round(alpha * 255);
        int backing = (Math.round(alpha * 0xB8) << 24) | 0x141416;
        graphics.fill(x + 1, y, x + w - 1, y + READOUT_HEIGHT, backing);
        graphics.fill(x, y + 1, x + 1, y + READOUT_HEIGHT - 1, backing);
        graphics.fill(x + w - 1, y + 1, x + w, y + READOUT_HEIGHT - 1, backing);
        int color = nearLimit ? PocketStyle.AMBER : PocketStyle.MUTED;
        graphics.text(font, fitted, x + 6, y + 4, (a << 24) | (color & 0xFFFFFF), false);
    }

    /** The biome's name at a mapped column, or {@code null}. */
    private String lookupBiomeName(int bx, int bz) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null || minecraft == null || minecraft.level == null) {
            return null;
        }
        MapTileStore store = map.store();
        if (store == null) return null;
        int cx = bx >> 4;
        int cz = bz >> 4;
        MapTile tile =
                store.peekLoadedTile(surfaceKey(), MapTile.tileCoord(cx), MapTile.tileCoord(cz));
        if (tile == null) return null;
        int word = tile.blockAt(MapTile.localIndex(cx, cz), bx & 15, bz & 15);
        if (word == 0) return null;
        int biome = SurfaceData.blockBiome(word);
        if (biome < 0) return null;
        var registry = minecraft.level.registryAccess().lookupOrThrow(Registries.BIOME);
        var key = registry.byId(biome);
        if (key == null) return null;
        var id = registry.getKey(key);
        if (id == null) return null;
        return Component.translatable(Util.makeDescriptionId("biome", id)).getString();
    }

    // ---------------------------------------------------------------------------------------
    // Waypoints
    // ---------------------------------------------------------------------------------------

    private List<Waypoint> waypointsHere() {
        WaypointStore store = PocketClient.waypoints();
        if (store == null || dimension == null) return List.of();
        return store.inDimension(dimension);
    }

    /** Screen position of a world point in the current view, or {@code null} when off-view. */
    private double[] screenPos(double wx, double wy, double wz) {
        if (mode3D || tilt3D > 0.02) return project3D(wx, wy, wz);
        double ppb = Math.pow(2.0, viewLogZoom);
        return new double[] {
            mapCenterScreenX() + (wx - viewCenterX) * ppb,
            mapCenterScreenY() + (wz - viewCenterZ) * ppb
        };
    }

    private double[] waypointScreenPos(Waypoint waypoint) {
        if (mode3D || tilt3D > 0.02) {
            return project3D(waypoint.x() + 0.5, waypoint.y(), waypoint.z() + 0.5);
        }
        return screenPos(waypoint.x() + 0.5, 0, waypoint.z() + 0.5);
    }

    /** The waypoint whose marker is under the cursor, nearest first. */
    private Waypoint waypointAt(double mx, double my) {
        return waypointAt(waypointsHere(), mx, my);
    }

    private Waypoint waypointAt(List<Waypoint> here, double mx, double my) {
        if (my < mapTop()) return null;
        Waypoint best = null;
        double bestDist = Double.MAX_VALUE;
        for (Waypoint waypoint : here) {
            double[] pos = waypointScreenPos(waypoint);
            if (pos == null) continue;
            // Its tile, on the spot (2D) or just above it (3D), or the spot itself.
            float[] badge = MarkerIcons.badgeBounds(font, waypoint.symbol(), markersLifted());
            double dx = mx - pos[0];
            double dy = my - (pos[1] - badge[0]);
            boolean onBadge = Math.abs(dx) <= badge[1] + 1 && Math.abs(dy) <= badge[2] + 1;
            boolean onSpot = Math.hypot(mx - pos[0], my - pos[1]) <= 3;
            double d = dx * dx + dy * dy;
            if ((onBadge || onSpot) && d < bestDist) {
                bestDist = d;
                best = waypoint;
            }
        }
        return best;
    }

    /** Whether waypoint tiles float above their spots (the 3D view) or sit on them (2D). */
    private boolean markersLifted() {
        return mode3D || tilt3D > 0.02;
    }

    /** A GUI coordinate on the nearest whole screen pixel, where markers are drawn sharpest. */
    private double onScreenPixel(double coordinate) {
        double g = guiScale();
        return Math.round(coordinate * g) / g;
    }

    /**
     * How far the cursor is from a waypoint's badge, in GUI pixels (0 on it), or infinity when the
     * waypoint is off view.
     */
    private double cursorDistance(Waypoint waypoint, double[] pos, int mouseX, int mouseY) {
        if (pos == null) return Double.POSITIVE_INFINITY;
        float[] badge = MarkerIcons.badgeBounds(font, waypoint.symbol(), markersLifted());
        double dx = Math.max(0.0, Math.abs(mouseX - pos[0]) - badge[1]);
        double dy = Math.max(0.0, Math.abs(mouseY - (pos[1] - badge[0])) - badge[2]);
        return Math.hypot(dx, dy);
    }

    /** Whether the waypoint named on the 2D map this frame shows its tag (1) or not (0). */
    private float namedAlpha;

    /**
     * Waypoints on the flat map: a pin on each spot. Returns the one to name, nearest the cursor,
     * whose tag shows while the cursor is near it ({@link #namedAlpha}); it is drawn last, over the
     * player's arrow too.
     */
    private Waypoint renderWaypoints2D(
            GuiGraphicsExtractor graphics,
            int top,
            List<Waypoint> here,
            Waypoint hovered,
            int mouseX,
            int mouseY) {
        if (here.isEmpty()) return null;
        boolean cursorOnMap = contextMenu == null && mouseY >= top;
        Waypoint named = hovered;
        double namedDistance = 0.0;
        if (named == null && cursorOnMap) {
            namedDistance = NAME_RANGE;
            for (Waypoint waypoint : here) {
                double d = cursorDistance(waypoint, waypointScreenPos(waypoint), mouseX, mouseY);
                if (d < namedDistance) {
                    namedDistance = d;
                    named = waypoint;
                }
            }
        }
        namedAlpha = named != null ? 1.0F : 0.0F;
        for (Waypoint waypoint : here) {
            if (waypoint != named) drawWaypoint2D(graphics, top, waypoint, 0.0F, false);
        }
        return named;
    }

    private void drawWaypoint2D(
            GuiGraphicsExtractor graphics,
            int top,
            Waypoint waypoint,
            float nameAlpha,
            boolean hover) {
        // Early in a 2D↔3D transition the camera already tilts, so points behind it have no
        // screen position.
        double[] pos = waypointScreenPos(waypoint);
        if (pos == null) return;
        if (pos[0] < -64 || pos[0] > width + 64 || pos[1] < top - 16 || pos[1] > height + 48) {
            return;
        }
        // A little see-through at rest, solid with its tag near the cursor. Hidden in game:
        // fainter on the map.
        float alpha = (nameAlpha > 0.0F ? 1.0F : 0.85F) * (waypoint.visible() ? 1.0F : 0.55F);
        float x = (float) onScreenPixel(pos[0]);
        // Hovered, the tag tells how far it is and where.
        WaypointRenderer.drawWaypoint(
                graphics,
                font,
                waypoint,
                new WaypointRenderer.Tag(
                        PocketStyle.fit(font, waypoint.name(), 120),
                        hover ? distanceTo(waypoint) : null,
                        hover,
                        nameAlpha * (waypoint.visible() ? 1.0F : 0.7F)),
                x,
                (float) onScreenPixel(pos[1]),
                1.0F,
                alpha,
                false,
                hover,
                width - x);
        // Each marker over the ones before it, its symbol included.
        graphics.nextStratum();
    }

    /** How far the player is from a waypoint, or null in another dimension. */
    private String distanceTo(Waypoint waypoint) {
        if (minecraft == null
                || minecraft.player == null
                || minecraft.level == null
                || !waypoint.dimension()
                        .equals(minecraft.level.dimension().identifier().toString())) {
            return null;
        }
        double blocks =
                Math.sqrt(
                        waypoint.distanceSq(
                                minecraft.player.getX(),
                                minecraft.player.getY(),
                                minecraft.player.getZ()));
        return WaypointRenderer.distanceText(blocks);
    }

    /** Waypoints in the 3D view: a marker standing on each spot, its tag always shown. */
    private void renderWaypointLabels3D(
            GuiGraphicsExtractor graphics, int top, List<Waypoint> here, Waypoint hovered) {
        if (here.isEmpty()) return;
        graphics.enableScissor(0, top, width, height);
        // Tags appear once the camera has nearly settled into the 3D view.
        float appear = (float) smoothstep(0.8, 1.0, rise());
        for (Waypoint waypoint : here) {
            double[] pos = waypointScreenPos(waypoint);
            if (pos == null) continue;
            if (pos[0] < -64 || pos[0] > width + 64 || pos[1] < top - 16 || pos[1] > height + 48) {
                continue;
            }
            float alpha = appear * (waypoint.visible() ? 1.0F : 0.7F);
            boolean hover = waypoint == hovered;
            float x = (float) onScreenPixel(pos[0]);
            WaypointRenderer.drawWaypoint(
                    graphics,
                    font,
                    waypoint,
                    new WaypointRenderer.Tag(
                            PocketStyle.fit(font, waypoint.name(), 120),
                            hover ? distanceTo(waypoint) : null,
                            hover,
                            alpha),
                    x,
                    (float) onScreenPixel(pos[1]),
                    1.0F,
                    alpha,
                    true,
                    hover,
                    width - x);
            graphics.nextStratum();
        }
        graphics.disableScissor();
    }

    private void openWaypointMenu(Waypoint waypoint, double mx, double my) {
        WaypointStore store = PocketClient.waypoints();
        if (store == null || minecraft == null) return;
        List<MapContextMenu.Item> items = new ArrayList<>();
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.EDIT,
                        UiText.component("Edit waypoint"),
                        () ->
                                minecraft.gui.setScreen(
                                        new WaypointEditScreen(this, waypoint, false))));
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.SHARE,
                        UiText.component("Share in chat"),
                        () -> WaypointShare.openChat(minecraft, waypoint)));
        items.add(
                MapContextMenu.Item.of(
                        waypoint.visible() ? MapContextMenu.HIDE : MapContextMenu.SHOW,
                        waypoint.visible()
                                ? UiText.component("Hide in game")
                                : UiText.component("Show in game"),
                        () ->
                                store.byId(waypoint.id())
                                        .ifPresent(
                                                current ->
                                                        store.update(
                                                                current.withVisible(
                                                                        !waypoint.visible())))));
        Component problem = MapActions.teleportProblem(minecraft, waypoint.dimension());
        items.add(
                problem == null
                        ? MapContextMenu.Item.of(
                                MapContextMenu.TELEPORT,
                                UiText.component("Teleport to waypoint"),
                                () -> {
                                    MapActions.teleport(
                                            minecraft,
                                            waypoint.dimension(),
                                            waypoint.x() + 0.5,
                                            waypoint.y(),
                                            waypoint.z() + 0.5);
                                    minecraft.gui.setScreen(null);
                                })
                        : MapContextMenu.Item.disabled(
                                MapContextMenu.TELEPORT,
                                UiText.component("Teleport to waypoint"),
                                problem));
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.COPY,
                        UiText.component("Copy coordinates"),
                        () -> {
                            MapActions.copy(
                                    minecraft,
                                    MapActions.coordinates(
                                            waypoint.x(), waypoint.y(), waypoint.z()));
                            showNotice(UiText.component("Copied to clipboard"));
                        }));
        boolean isShared = store.isShared(waypoint.id());
        WaypointClientService sync = PocketClient.waypointSync();
        boolean canModify = !isShared || (sync != null && sync.canModify(waypoint.id()));
        items.add(
                canModify
                        ? MapContextMenu.Item.danger(
                                MapContextMenu.DELETE,
                                UiText.component("Delete waypoint"),
                                UiText.component("Click again to delete"),
                                isShared
                                        ? () -> sync.delete(waypoint.id())
                                        : () -> store.remove(waypoint.id()))
                        : MapContextMenu.Item.disabled(
                                MapContextMenu.DELETE,
                                UiText.component("Delete waypoint"),
                                UiText.component(
                                        "Only the owner or an operator can delete this shared waypoint.")));
        contextMenu =
                new MapContextMenu(
                        font,
                        Component.literal(waypoint.name()),
                        items,
                        (int) mx,
                        (int) my,
                        width,
                        height,
                        mapTop());
    }

    /** A clicked map position: block column and the height to stand at (or null). */
    private record Target(int x, Integer y, int z) {}

    private void openContextMenu(double mx, double my) {
        if (minecraft == null || dimension == null) return;
        Waypoint hit = waypointAt(mx, my);
        if (hit != null) {
            openWaypointMenu(hit, mx, my);
            return;
        }
        // Early in a switch the camera still looks straight down from afar, where the flat map's
        // pick is exact.
        Target target = rise() >= 0.5 ? pick3D(mx, my) : pick2D(mx, my);
        if (target == null) return;
        WaypointStore store = PocketClient.waypoints();
        List<MapContextMenu.Item> items = new ArrayList<>();
        int waypointY = newWaypointY(target);
        if (store != null && store.ready()) {
            items.add(
                    MapContextMenu.Item.of(
                            MapContextMenu.ADD_WAYPOINT,
                            UiText.component("Create waypoint here"),
                            () ->
                                    minecraft.gui.setScreen(
                                            new WaypointEditScreen(
                                                    this,
                                                    Waypoint.create(
                                                            store.nextName(),
                                                            dimension,
                                                            target.x,
                                                            waypointY,
                                                            target.z,
                                                            store.nextColor()),
                                                    true))));
        }
        Component problem = MapActions.teleportProblem(minecraft, dimension);
        if (problem == null && target.y == null) {
            problem =
                    UiText.component("The ground height here is unknown until the area is mapped.");
        }
        items.add(
                problem == null
                        ? MapContextMenu.Item.of(
                                MapContextMenu.TELEPORT,
                                UiText.component("Teleport here"),
                                () -> {
                                    MapActions.teleport(
                                            minecraft,
                                            dimension,
                                            target.x + 0.5,
                                            target.y,
                                            target.z + 0.5);
                                    minecraft.gui.setScreen(null);
                                })
                        : MapContextMenu.Item.disabled(
                                MapContextMenu.TELEPORT,
                                UiText.component("Teleport here"),
                                problem));
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.CENTER,
                        UiText.component("Center map here"),
                        () -> {
                            targetCenterX = clampCoord(target.x + 0.5);
                            targetCenterZ = clampCoord(target.z + 0.5);
                            if (target.y != null) targetFocusY = target.y;
                            hasZoomAnchor = false;
                            lastViewMoveNanos = System.nanoTime();
                        }));
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.COPY,
                        UiText.component("Copy coordinates"),
                        // Like the title, no made-up height: "~" keeps the player's own.
                        () -> {
                            MapActions.copy(
                                    minecraft,
                                    MapActions.coordinates(target.x, target.y, target.z));
                            showNotice(UiText.component("Copied to clipboard"));
                        }));
        MapClientService map = PocketClient.map();
        if (map != null && rise() < 0.5) addSelectionItems(items, map.selection(), target);
        Component title =
                target.y == null
                        ? UiText.component("X: %s  Z: %s", target.x, target.z)
                        : UiText.component("X: %s  Y: %s  Z: %s", target.x, target.y, target.z);
        contextMenu =
                new MapContextMenu(font, title, items, (int) mx, (int) my, width, height, mapTop());
    }

    /** The flat map's chunk selection actions: for the chunk clicked, and for all of them. */
    private void addSelectionItems(
            List<MapContextMenu.Item> items, MapChunkSelection selection, Target target) {
        String dim = dimension;
        int cx = target.x >> 4;
        int cz = target.z >> 4;
        boolean selected = selection.contains(dim, cx, cz);
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.SELECT_CHUNK,
                        selected
                                ? UiText.component("Deselect chunk")
                                : UiText.component("Select chunk"),
                        () -> {
                            selection.set(dim, cx, cz, !selected);
                            if (!selected) {
                                showNotice(
                                        UiText.component("Right-click and drag to select an area"));
                            }
                        }));
        MapChunkSelection.Extent extent = selection.extent(dim);
        if (extent == null) return;
        // What can be done with every selected chunk of this dimension.
        items.add(MapContextMenu.Item.header(UiText.component("Selection")));
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.COPY,
                        UiText.component("Copy bounds"),
                        () -> {
                            int[] height = worldHeight(dim);
                            MapActions.copy(minecraft, extent.box(height[0], height[1]));
                            showNotice(UiText.component("Copied to clipboard"));
                        }));
        MapClientService map = PocketClient.map();
        Component refreshProblem = map.refreshProblem();
        Component refreshLabel = UiText.component("Refresh from server");
        String key = surfaceKey();
        items.add(
                refreshProblem != null
                        ? MapContextMenu.Item.disabled(
                                MapContextMenu.REFRESH, refreshLabel, refreshProblem)
                        : MapContextMenu.Item.of(
                                MapContextMenu.REFRESH,
                                refreshLabel,
                                () -> {
                                    map.refreshChunks(key, selection.chunks(dim));
                                    refreshesSeen = map.refreshesFinished();
                                }));
        addScanItem(items, selection, dim, extent);
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.DELETE,
                        UiText.component("Forget chunks"),
                        () -> confirmForget(selection, dim, extent.chunks())));
        items.add(
                MapContextMenu.Item.of(
                        MapContextMenu.CLEAR_SELECTION,
                        extent.chunks() == 1
                                ? UiText.component("Clear selection (1 chunk)")
                                : UiText.component("Clear selection (%s chunks)", extent.chunks()),
                        () -> {
                            selection.clear(dim);
                            showNotice(UiText.component("Selection cleared"));
                        }));
    }

    /**
     * Opens the scan setup on the box around the selected chunks, over the world's full height,
     * searching only the selected chunks in it. Scans read the world around the player, so it only
     * works in the player's dimension.
     */
    private void addScanItem(
            List<MapContextMenu.Item> items,
            MapChunkSelection selection,
            String dim,
            MapChunkSelection.Extent extent) {
        int[] height = worldHeight(dim);
        BlockScanner.Bounds box =
                new BlockScanner.Bounds(
                        extent.minX(),
                        height[0],
                        extent.minZ(),
                        extent.maxX(),
                        height[1],
                        extent.maxZ());
        Component label = UiText.component("Scan for blocks");
        Component problem =
                minecraft.level == null
                                || !dim.equals(minecraft.level.dimension().identifier().toString())
                        ? UiText.component("Scans search the dimension you are in.")
                        : BlockScanner.areaTooLarge(box)
                                ? BlockScanner.startError(BlockScanner.StartStatus.AREA_TOO_LARGE)
                                : null;
        items.add(
                problem != null
                        ? MapContextMenu.Item.disabled(MapContextMenu.SCAN, label, problem)
                        : MapContextMenu.Item.of(
                                MapContextMenu.SCAN,
                                label,
                                () -> {
                                    LongSet chunks = new LongOpenHashSet(selection.chunks(dim));
                                    minecraft.gui.setScreen(
                                            CreateScanScreen.forChunks(
                                                    this, box, chunks::contains));
                                }));
    }

    /**
     * Asks before deleting the selected chunks of this dimension from the saved map (its top and
     * its caverns), then forgets them and the selection.
     */
    private void confirmForget(MapChunkSelection selection, String dim, int chunks) {
        minecraft.gui.setScreen(
                new ConfirmPopupScreen(
                        this,
                        chunks == 1
                                ? UiText.component("Forget 1 chunk?")
                                : UiText.component("Forget %s chunks?", chunks),
                        UiText.component(
                                "The selected chunks are deleted from your saved map. This can't be undone: they come back only as you explore them again, or from the server with a fill or a map sync."),
                        UiText.component("Forget"),
                        () -> {
                            MapClientService map = PocketClient.map();
                            if (map == null || !map.forgetChunks(dim, selection.chunks(dim))) {
                                return;
                            }
                            selection.clear(dim);
                            showNotice(
                                    chunks == 1
                                            ? UiText.component("Forgot 1 chunk")
                                            : UiText.component("Forgot %s chunks", chunks));
                        }));
    }

    /**
     * The height for a new waypoint at a target: its ground, or while that is unknown the player's
     * height when they are in the viewed dimension, else 64, for the editor to adjust.
     */
    private int newWaypointY(Target target) {
        if (target.y != null) return target.y;
        if (minecraft.player != null
                && minecraft.level != null
                && dimension.equals(minecraft.level.dimension().identifier().toString())) {
            return minecraft.player.getBlockY();
        }
        return 64;
    }

    private Target pick2D(double mx, double my) {
        int bx = (int) Math.floor(screenToWorldX(mx, viewLogZoom, viewCenterX));
        int bz = (int) Math.floor(screenToWorldZ(my, viewLogZoom, viewCenterZ));
        keepTileAt(bx, bz);
        short surface = lookupSurfaceHeight(bx, bz);
        Integer y = surface == SurfaceData.NO_HEIGHT ? null : surface + 1;
        if (y == null
                && minecraft != null
                && minecraft.player != null
                && minecraft.level != null
                && dimension.equals(minecraft.level.dimension().identifier().toString())
                && minecraft.level.hasChunk(bx >> 4, bz >> 4)) {
            y = minecraft.level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        }
        return new Target(bx, y, bz);
    }

    /**
     * View-projection of the 3D camera, relative to the focus point (matches the renderer). Shared
     * and only rebuilt when the camera moves, since every waypoint is projected with it each frame:
     * callers must not change it.
     */
    private Matrix4f viewProjection3D() {
        int top = mapTop();
        float w = Math.max(1, width);
        float h = Math.max(1, height - top);
        float dist = (float) camDistance();
        float pitch = (float) camPitch();
        float yaw = (float) camYaw();
        float fov = camFovDegrees();
        if (w == projectedW
                && h == projectedH
                && dist == projectedDist
                && pitch == projectedPitch
                && yaw == projectedYaw
                && fov == projectedFov) {
            return viewProjection;
        }
        projectedW = w;
        projectedH = h;
        projectedDist = dist;
        projectedPitch = pitch;
        projectedYaw = yaw;
        projectedFov = fov;
        Matrix4f view = Map3DRenderer.viewMatrix(yaw, pitch, dist, new Matrix4f());
        return viewProjection
                .setPerspective(
                        (float) Math.toRadians(fov),
                        w / h,
                        Map3DRenderer.nearPlane(dist),
                        Map3DRenderer.farPlane(dist))
                .mul(view);
    }

    private double[] project3D(double wx, double wy, double wz) {
        Vector4f clip =
                projectScratch
                        .set(
                                (float) (wx - viewCenterX),
                                (float) (wy - focusY),
                                (float) (wz - viewCenterZ),
                                1.0F)
                        .mul(viewProjection3D());
        if (clip.w <= 0.05F) return null;
        double nx = clip.x / clip.w;
        double ny = clip.y / clip.w;
        int top = mapTop();
        return new double[] {(nx + 1.0) * 0.5 * width, top + (1.0 - ny) * 0.5 * (height - top)};
    }

    /** Casts a ray from the 3D camera through the cursor onto loaded voxels or the map surface. */
    private Target pick3D(double mx, double my) {
        MapClientService map = PocketClient.map();
        if (map == null) return null;
        int top = mapTop();
        float nx = (float) (mx / Math.max(1, width) * 2.0 - 1.0);
        float ny = (float) (1.0 - (my - top) / Math.max(1, height - top) * 2.0);
        Matrix4f inverse = viewProjection3D().invert(new Matrix4f());
        Vector3f near = inverse.transformProject(new Vector3f(nx, ny, -1.0F));
        Vector3f far = inverse.transformProject(new Vector3f(nx, ny, 1.0F));
        double ox = near.x + viewCenterX;
        double oy = near.y + focusY;
        double oz = near.z + viewCenterZ;
        double dx = far.x - near.x;
        double dy = far.y - near.y;
        double dz = far.z - near.z;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return null;
        dx /= len;
        dy /= len;
        dz /= len;
        // The stream answers what is drawn: above a cut roof, nothing.
        Map3DStream stream = map.voxelStream();
        // Voxel traversal (Amanatides & Woo).
        int bx = (int) Math.floor(ox), by = (int) Math.floor(oy), bz = (int) Math.floor(oz);
        int stepX = dx > 0 ? 1 : -1, stepY = dy > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
        double tDeltaX = dx == 0 ? Double.MAX_VALUE : Math.abs(1.0 / dx);
        double tDeltaY = dy == 0 ? Double.MAX_VALUE : Math.abs(1.0 / dy);
        double tDeltaZ = dz == 0 ? Double.MAX_VALUE : Math.abs(1.0 / dz);
        double tMaxX = dx == 0 ? Double.MAX_VALUE : ((dx > 0 ? bx + 1 - ox : ox - bx) * tDeltaX);
        double tMaxY = dy == 0 ? Double.MAX_VALUE : ((dy > 0 ? by + 1 - oy : oy - by) * tDeltaY);
        double tMaxZ = dz == 0 ? Double.MAX_VALUE : ((dz > 0 ? bz + 1 - oz : oz - bz) * tDeltaZ);
        double maxT = Math.max(256.0, orbitDistance * 6.0);
        double t = 0;
        while (t <= maxT) {
            int state = stream.stateAt(dimension, bx, by, bz);
            if (state > 0) return standOn(stream, bx, by, bz);
            if (state < 0) {
                short surface = lookupSurfaceHeight(bx, bz);
                if (surface != SurfaceData.NO_HEIGHT && by <= surface) {
                    return new Target(bx, surface + 1, bz);
                }
            }
            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                bx += stepX;
                t = tMaxX;
                tMaxX += tDeltaX;
            } else if (tMaxY < tMaxZ) {
                by += stepY;
                t = tMaxY;
                tMaxY += tDeltaY;
            } else {
                bz += stepZ;
                t = tMaxZ;
                tMaxZ += tDeltaZ;
            }
        }
        return null;
    }

    /** The first open block above a hit block, where a player could stand. */
    private Target standOn(Map3DStream stream, int bx, int by, int bz) {
        int y = by + 1;
        for (int i = 0; i < 64 && stream.stateAt(dimension, bx, y, bz) > 0; i++) y++;
        return new Target(bx, y, bz);
    }

    // ---------------------------------------------------------------------------------------
    // Scan heatmap
    // ---------------------------------------------------------------------------------------

    private void renderHeatmap(GuiGraphicsExtractor graphics, int top, double ppb) {
        if (!heatmapOn) return;
        BlockScanner scans = PocketClient.scans();
        if (scans == null || minecraft == null || !scans.available(minecraft)) return;
        String chosen = heatmapScan;
        boolean known =
                chosen != null && heatScans.stream().anyMatch(scan -> scan.id().equals(chosen));
        // Built only while the map is the screen shown: under a screen drawn over it, the map keeps
        // what it has, so one that is never returned to cannot build a GPU image again.
        double cxScreen = mapCenterScreenX();
        double cyScreen = mapCenterScreenY();
        heatmap.colors(
                PocketSettings.MAP_HEAT_SPECTRUM.equals(
                        PocketClient.settings().mapHeatColors.get()));
        if (minecraft.gui.screen() == this) {
            heatmap.update(
                    scans,
                    dimension,
                    known ? chosen : null,
                    new MapHeatmap.View(
                            viewCenterX - cxScreen / ppb,
                            viewCenterZ + (top - cyScreen) / ppb,
                            viewCenterX + (width - cxScreen) / ppb,
                            viewCenterZ + (height - cyScreen) / ppb));
        }
        if (heatmap.total() == 0) return;
        // The map steps back so the scan results read clearly over any terrain.
        graphics.fill(0, top, width, height, fade(HEAT_DIM));
        // No image where the part shown holds none of the blocks.
        GpuTextureView view = heatmap.view();
        if (view == null) return;
        float sx0 = (float) (cxScreen + (heatmap.minWorldX() - viewCenterX) * ppb);
        float sy0 = (float) (cyScreen + (heatmap.minWorldZ() - viewCenterZ) * ppb);
        float sx1 = (float) (cxScreen + (heatmap.maxWorldX() - viewCenterX) * ppb);
        float sy1 = (float) (cyScreen + (heatmap.maxWorldZ() - viewCenterZ) * ppb);
        if (sx1 <= 0 || sx0 >= width || sy1 <= top || sy0 >= height) return;
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        blitImage(
                graphics,
                RenderPipelines.GUI_TEXTURED,
                ARGB.white(mapAlpha),
                view,
                linear,
                sx0,
                sy0,
                sx1,
                sy1,
                0.0F,
                1.0F,
                0.0F,
                1.0F);
    }

    /** The legend's box: x, y, width, height (bottom left, above the coordinates). */
    private int[] legendBounds() {
        boolean empty = heatmap.total() == 0 && !legendHasPicker;
        int w = Math.min(LEGEND_WIDTH, width - 16);
        // Empty, it grows to fit its message however many lines it wraps to.
        int h =
                empty
                        ? 18 + emptyLegendLines(w).size() * LEGEND_LINE + 4
                        : (legendHasPicker ? LEGEND_PICKER_Y + 22 : 18) + 20;
        int y = height - 8 - READOUT_HEIGHT - 4 - h;
        return new int[] {8, y, w, h};
    }

    /** The empty legend's message, wrapped to a legend this wide. */
    private List<FormattedCharSequence> emptyLegendLines(int legendWidth) {
        return font.split(
                UiText.component(
                        "No scan results in this dimension. Run a scan from the Scans tab."),
                legendWidth - LEGEND_PAD * 2);
    }

    /**
     * The heatmap's legend: what it counts and how many blocks, the scan picker when there are
     * several, and the ramp from fewer to more as it looks over the dimmed map.
     */
    private void renderHeatmapLegend(GuiGraphicsExtractor graphics) {
        int[] b = legendBounds();
        int x = b[0], y = b[1], w = b[2], h = b[3];
        PocketStyle.glass(graphics, x, y, w, h);
        graphics.text(
                font, UiText.text("Scan heatmap"), x + LEGEND_PAD, y + 5, PocketStyle.TEXT, false);
        if (heatmap.total() == 0 && !legendHasPicker) {
            int lineY = y + 18;
            for (var line : emptyLegendLines(w)) {
                graphics.text(font, line, x + LEGEND_PAD, lineY, PocketStyle.MUTED, false);
                lineY += LEGEND_LINE;
            }
            return;
        }
        String count = UiText.format("%s blocks", heatmap.total());
        graphics.text(
                font,
                count,
                x + w - LEGEND_PAD - font.width(count),
                y + 5,
                PocketStyle.MUTED,
                false);
        int ry = y + (legendHasPicker ? LEGEND_PICKER_Y + 22 : 18);
        int rx = x + LEGEND_PAD;
        int rw = w - LEGEND_PAD * 2;
        // Over the same dimmed dark the map gets, so the ramp matches what the map shows.
        graphics.fill(rx, ry, rx + rw, ry + 5, HEAT_DIM | 0xFF000000);
        for (int i = 0; i < rw; i++) {
            graphics.fill(rx + i, ry, rx + i + 1, ry + 5, heatmap.displayColor(i / (rw - 1.0)));
        }
        graphics.text(font, UiText.text("Fewer"), rx, ry + 8, PocketStyle.MUTED, false);
        String more = UiText.text("More");
        graphics.text(font, more, rx + rw - font.width(more), ry + 8, PocketStyle.MUTED, false);
    }

    /**
     * Keeps the tile of a block the 2D map points at in RAM, reading it when it is not there: the
     * map is drawn from the tiles' images alone, but heights and biomes are in the tiles. Only at
     * the closest level, the one drawn from them.
     */
    private void keepTileAt(int bx, int bz) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null || shownLevel != 0 || zoomSweeping) return;
        MapTileStore store = map.store();
        if (store == null) return;
        int tx = MapTile.tileCoord(bx >> 4);
        int tz = MapTile.tileCoord(bz >> 4);
        if (store.getLoadedTile(surfaceKey(), tx, tz) == null) {
            store.requestViewTileAsync(surfaceKey(), 0, tx, tz);
        }
    }

    private short lookupSurfaceHeight(int bx, int bz) {
        MapClientService map = PocketClient.map();
        if (map == null || dimension == null) return SurfaceData.NO_HEIGHT;
        MapTileStore store = map.store();
        if (store == null) return SurfaceData.NO_HEIGHT;
        int cx = bx >> 4;
        int cz = bz >> 4;
        MapTile tile =
                store.peekLoadedTile(surfaceKey(), MapTile.tileCoord(cx), MapTile.tileCoord(cz));
        if (tile == null) return SurfaceData.NO_HEIGHT;
        return tile.heightAt(MapTile.localIndex(cx, cz), bx & 15, bz & 15);
    }

    private static int chooseScaleBarBlocks(double pixelsPerBlock) {
        int[] steps = {1, 2, 4, 8, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096};
        for (int step : steps) {
            if (step * pixelsPerBlock >= 32.0) return step;
        }
        return steps[steps.length - 1];
    }
}
