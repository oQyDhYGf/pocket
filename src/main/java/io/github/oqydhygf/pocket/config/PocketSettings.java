package io.github.oqydhygf.pocket.config;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;

public final class PocketSettings {
    public static final List<String> CATEGORY_ORDER =
            List.of(
                    UiText.mark("Projectiles"),
                    UiText.mark("Explosions"),
                    UiText.mark("Ranges"),
                    UiText.mark("Entity data"),
                    UiText.mark("Entity tracker"),
                    UiText.mark("Block hitboxes"),
                    UiText.mark("Portals"),
                    UiText.mark("Scan rendering"),
                    UiText.mark("Map"),
                    UiText.mark("Encyclopedias"),
                    UiText.mark("Rendering"));
    public static final int ITEM_GROUPS = 4;

    // Choice values: saved in the config as written here and compared by the code that reads them.
    public static final String RADIUS_ENTITY_EFFECT = UiText.mark("Entity effect");
    public static final String RADIUS_EXPLOSION_POWER = UiText.mark("Explosion power");
    public static final String UNIT_PIXELS = UiText.mark("Pixels");
    public static final String UNIT_BLOCKS = UiText.mark("Blocks");
    public static final String HITBOXES_TARGETED = UiText.mark("Targeted block");
    public static final String HITBOXES_NEARBY = UiText.mark("Nearby blocks");
    public static final String CONTEXT_INSPECTION = UiText.mark("Inspection");
    public static final String CONTEXT_PLAYER = UiText.mark("Player");
    public static final String MAP_DETAILED_TEXTURES = UiText.mark("Detailed textures");
    public static final String MAP_TEXTURE_COLORS = UiText.mark("Texture colors");
    public static final String MAP_CLASSIC_COLORS = UiText.mark("Classic colors");
    public static final String MAP_TIME_WORLD = UiText.mark("World time");
    public static final String MAP_TIME_DAY = UiText.mark("Day");
    public static final String MAP_TIME_NIGHT = UiText.mark("Night");
    public static final String MAP_HEAT_GLOW = UiText.mark("Heat");
    public static final String MAP_HEAT_SPECTRUM = UiText.mark("Blue to red");
    public static final String MINIMAP_TOP_LEFT = UiText.mark("Top left");
    public static final String MINIMAP_TOP_RIGHT = UiText.mark("Top right");
    public static final String MINIMAP_BOTTOM_LEFT = UiText.mark("Bottom left");
    public static final String MINIMAP_BOTTOM_RIGHT = UiText.mark("Bottom right");
    public static final String MINIMAP_NORTH_UP = UiText.mark("North up");
    public static final String MINIMAP_PLAYER_UP = UiText.mark("Player up");
    public static final String MINIMAP_SQUARE = UiText.mark("Square");
    public static final String MINIMAP_CIRCLE = UiText.mark("Circle");

    public final ConfigStore store;
    public final Setting<Boolean> overlays;
    public final Setting<Boolean> explosionOverlays;
    public final Setting<Boolean> explosionThroughWalls;
    public final Setting<Boolean> explosionSourceHitboxThroughWalls;
    public final Setting<Boolean> explosionLabels;
    public final Setting<Double> explosionDistance;
    public final Setting<Boolean> rangeOverlays;
    public final Setting<Boolean> rangeThroughWalls;
    public final Setting<Boolean> trackerItemGroups;
    public final List<Setting<Integer>> trackerItemGroupColors;
    public final Setting<Boolean> scans;
    public final Setting<Boolean> scanThroughWalls;
    public final Setting<Boolean> scanAreaOutlines;
    public final Setting<Integer> scanAreaColor;
    public final Setting<Boolean> scanAreaThroughWalls;
    public final Setting<Double> scanAreaLineThickness;
    public final Setting<Double> scanPendingChunkLimit;
    public final Setting<Boolean> blockHitboxes;
    public final Setting<String> blockHitboxMode;
    public final Setting<String> blockHitboxContext;
    public final Setting<Integer> blockHitboxColor;
    public final Setting<Double> blockHitboxLineThickness;
    public final Setting<Boolean> blockHitboxThroughWalls;
    public final Setting<Double> blockHitboxRadius;
    public final Setting<Double> blockHitboxLimit;
    public final Setting<Boolean> netherChunks;
    public final Setting<Integer> netherChunkColor;
    public final Setting<Double> netherChunkLineThickness;
    public final Setting<Boolean> netherChunkThroughWalls;
    public final Setting<Boolean> portalLinking;
    public final Setting<Boolean> portalAutoSelect;
    public final Setting<Integer> portalTargetColor;
    public final Setting<Integer> portalSearchColor;
    public final Setting<Integer> portalLinkColor;
    public final Setting<Double> portalLineThickness;
    public final Setting<Boolean> portalLabels;
    public final Setting<Boolean> portalThroughWalls;
    public final Setting<Double> scanLineThickness;
    public final Setting<Boolean> projectileLimitEnabled;
    public final Setting<Double> projectileRange;
    public final Setting<Boolean> explosions;
    public final Setting<Integer> explosionColor;
    public final Setting<Double> explosionLineThickness;
    public final Setting<Double> explosionHold;
    public final Setting<Double> explosionFade;
    public final Setting<String> explosionRadius;
    public final Setting<Boolean> explosionSourceHitbox;
    public final Setting<Integer> explosionSourceHitboxColor;
    public final Setting<Double> explosionSourceHitboxLineThickness;
    public final Setting<Boolean> explosionExposure;
    public final Setting<String> exposureTypes;
    public final Setting<Integer> exposurePointColor;
    public final Setting<Double> exposurePointSize;
    public final Setting<Boolean> exposureRays;
    public final Setting<Integer> exposureExposedColor;
    public final Setting<Integer> exposureBlockedColor;
    public final Setting<Double> exposureLineThickness;
    public final Setting<Boolean> exposureLabels;
    public final Setting<Integer> exposureLabelColor;
    public final Setting<Double> exposureLabelScale;
    public final Setting<Boolean> exposureThroughWalls;
    public final Setting<Double> exposureDistance;
    public final Setting<Double> exposureEntityLimit;
    public final Setting<Boolean> entityData;
    public final Setting<Boolean> entityThroughWalls;
    public final Setting<Integer> entityLabelColor;
    public final Setting<Integer> entityTrueColor;
    public final Setting<Integer> entityFalseColor;
    public final Setting<Boolean> shortUuid;
    public final Setting<String> entityTypes;
    public final Setting<Double> entityDistance;
    public final Setting<Double> entityLimit;
    public final Setting<Double> textScale;
    public final Setting<Boolean> entityTracker;
    public final Setting<String> trackerTypes;
    public final Setting<Double> trackerHistoryTicks;
    public final Setting<Boolean> trackerCurrentTick;
    public final Setting<Integer> trackerColor;
    public final Setting<Double> trackerLineThickness;
    public final Setting<Boolean> trackerThroughWalls;
    public final Setting<Double> trackerDistance;
    public final Setting<Double> trackerLimit;
    public final Setting<Boolean> trackerBlockIntersections;
    public final Setting<Integer> trackerIntersectionColor;
    public final Setting<Double> trackerIntersectionLineThickness;
    public final Setting<Boolean> trackerIntersectionThroughWalls;
    public final Setting<Boolean> itemMerging;
    public final Setting<Integer> itemMergeColor;
    public final Setting<Double> rangeLineThickness;
    public final Setting<Integer> blockMarkerColor;
    public final Setting<Integer> scanColor;
    public final Setting<Double> rangeDistance;
    public final Setting<Double> blockLimit;
    public final Setting<Double> itemLimit;
    public final Setting<Double> explosionLimit;
    public final Setting<Boolean> rangeLabels;
    public final Setting<Double> sphereSegments;
    public final Setting<Double> sphereLineDensity;
    public final Setting<String> blockLengthUnit;
    public final Setting<String> entityLengthUnit;
    public final Setting<Boolean> expandedSearch;
    public final Setting<Double> mapSurfaceCacheMb;
    public final Setting<Double> mapVoxelCacheMb;
    public final Setting<Double> mapRefreshIntervalMinutes;
    public final Setting<Boolean> mapRecord;
    public final Setting<Boolean> mapFillUnseen;
    public final Setting<Boolean> mapRefreshSaved;
    public final Setting<Boolean> mapFastSync;
    public final Setting<String> map2dStyle;
    public final Setting<String> mapTime;
    public final Setting<String> mapHeatColors;
    public final Setting<Boolean> map3dTextures;
    public final Setting<Boolean> mapCaverns;
    public final Setting<Double> mapMinZoom;
    public final Setting<Double> mapMaxZoom;
    public final Setting<Boolean> mapLive3DUpdates;
    public final Setting<Integer> mapSelectionColor;
    public final Setting<Integer> mapHoverColor;
    public final Setting<Boolean> mapScanAreas;
    public final Setting<Boolean> waypointsInGame;
    public final Setting<Boolean> waypointBeams;
    public final Setting<Boolean> waypointLabels;
    public final Setting<Boolean> waypointChatLinks;
    public final Setting<Boolean> minimap;
    public final Setting<Double> minimapSize;
    public final Setting<Double> minimapZoom;
    public final Setting<String> minimapCorner;
    public final Setting<String> minimapRotation;
    public final Setting<String> minimapShape;
    public final Setting<Boolean> minimapWaypoints;

    public PocketSettings(ConfigStore store) {
        this.store = store;
        // Page switches come first so each is the first row of its tab.
        overlays =
                toggle(
                                "render.enabled",
                                "Rendering",
                                "All overlays",
                                "Projectile reach limits still apply while overlays are hidden.",
                                true)
                        .inSection("General", -10);
        explosionOverlays =
                toggle(
                                "explosions.overlays",
                                "Explosions",
                                "Explosion overlays",
                                "Controls explosion spheres, source hints and exposure sampling.",
                                true)
                        .inSection("General", -10)
                        .requires(overlays);
        rangeOverlays =
                toggle(
                                "ranges.enabled",
                                "Ranges",
                                "Range overlays",
                                "Controls block, item and mob ranges.",
                                true)
                        .inSection("General", -10)
                        .requires(overlays);
        projectileLimitEnabled =
                toggle(
                                "projectiles.limitEnabled",
                                "Projectiles",
                                "Limit projectile interactions",
                                "",
                                false)
                        .inSection("Interaction control")
                        .summarizedAs("Cap how far you can hit fireballs and wind charges.");
        projectileRange =
                number(
                                "projectiles.range",
                                "Projectiles",
                                "Projectile interaction range",
                                "How far from your eyes your crosshair can target projectiles. At 0 it passes through them. Cannot exceed your normal reach.",
                                3,
                                0,
                                64,
                                false)
                        .inSection("Interaction control")
                        .withUnit("blocks")
                        .requires(projectileLimitEnabled);
        explosions =
                toggle(
                                "explosions.enabled",
                                "Explosions",
                                "Explosion spheres",
                                "Only explosions and wind-charge bursts received while enabled are recorded.",
                                false)
                        .inSection("Visualization")
                        .requires(explosionOverlays);
        explosionColor =
                color(
                        "explosions.color",
                        "Explosions",
                        "Explosion color",
                        "Applies to spheres, center markers and radius labels.",
                        0xFFFFAA52);
        faceOpacity(explosionColor);
        explosions.withOption(explosionColor);
        explosionLineThickness =
                lineThickness("explosions.lineThickness", "Explosions", "Sphere line thickness", 2)
                        .inSection("Visualization")
                        .requires(explosions);
        explosionSourceHitbox =
                toggle(
                                "explosions.sourceHitbox",
                                "Explosions",
                                "Source hitbox hint",
                                "Uses server data when available, otherwise estimates the source.",
                                false)
                        .inSection("Source hitbox", 10)
                        .summarizedAs("Outline the likely explosion source.")
                        .requires(explosions);
        explosionSourceHitboxColor =
                color(
                        "explosions.sourceHitboxColor",
                        "Explosions",
                        "Source hitbox color",
                        "Fades with the explosion.",
                        0xFFFFAA52);
        faceOpacity(explosionSourceHitboxColor);
        explosionSourceHitbox.withOption(explosionSourceHitboxColor);
        explosionSourceHitboxLineThickness =
                lineThickness(
                                "explosions.sourceHitboxLineThickness",
                                "Explosions",
                                "Source hitbox line thickness",
                                2)
                        .inSection("Source hitbox", 10)
                        .requires(explosions, explosionSourceHitbox);
        explosionHold =
                number(
                                "explosions.holdSeconds",
                                "Explosions",
                                "Delay before fading",
                                "How long explosion spheres and exposure rays stay fully visible. Pauses while singleplayer is paused.",
                                2,
                                0,
                                120,
                                false)
                        .inSection("General", -10)
                        .withUnit("s")
                        .requires(explosionOverlays);
        explosionFade =
                number(
                                "explosions.fadeSeconds",
                                "Explosions",
                                "Fade duration",
                                "How long explosion spheres and exposure rays take to fade out. 0 removes them when the delay ends.",
                                1,
                                0,
                                30,
                                false)
                        .inSection("General", -10)
                        .withUnit("s")
                        .requires(explosionOverlays);
        explosionRadius =
                store.register(
                                Setting.choice(
                                        "explosions.radius",
                                        "Explosions",
                                        "Explosion radius",
                                        "Entity effect: how far entities are hit, twice the power. Explosion power: the power itself. Damage also depends on exposure and resistance.",
                                        RADIUS_ENTITY_EFFECT,
                                        List.of(RADIUS_ENTITY_EFFECT, RADIUS_EXPLOSION_POWER)))
                        .inSection("Visualization")
                        .summarizedAs("Entity effect is twice the explosion power.")
                        .requires(explosions);
        explosionExposure =
                toggle(
                                "explosions.exposure.enabled",
                                "Explosions",
                                "Exposure sampling points",
                                "Works without explosion spheres.",
                                false)
                        .inSection("Exposure sampling", 30)
                        .summarizedAs("Points explosions test for cover.")
                        .requires(explosionOverlays);
        exposurePointColor =
                color(
                        "explosions.exposure.pointColor",
                        "Explosions",
                        "Exposure point color",
                        "Sampling points shown before an explosion.",
                        0xFF55FFFF);
        explosionExposure.withOption(exposurePointColor);
        exposureTypes =
                store.register(
                                Setting.text(
                                        "explosions.exposure.types",
                                        "Explosions",
                                        "Exposure entity types",
                                        "Comma-separated entity IDs, e.g. creeper,item,player. Empty includes all types, including yourself. minecraft: is optional.",
                                        ""))
                        .inSection("Exposure sampling", 30)
                        .summarizedAs("All entities, e.g. creeper,item,player")
                        .requires(explosionExposure);
        exposurePointSize =
                lineThickness(
                                "explosions.exposure.pointSize",
                                "Explosions",
                                "Exposure point size",
                                3)
                        .inSection("Exposure sampling", 30)
                        .requires(explosionExposure);
        exposureRays =
                toggle(
                                "explosions.exposure.rays",
                                "Explosions",
                                "Exposure rays",
                                "When an explosion happens, draw rays to its sample points, colored by whether each is exposed or blocked. Uses server data when available.",
                                true)
                        .inSection("Exposure sampling", 30)
                        .summarizedAs("Rays from the explosion to each sample point.")
                        .requires(explosionExposure);
        exposureExposedColor =
                color(
                        "explosions.exposure.exposedColor",
                        "Explosions",
                        "Exposed sample color",
                        "Applies to exposed sample points and rays.",
                        0xFF55FF55);
        exposureBlockedColor =
                color(
                        "explosions.exposure.blockedColor",
                        "Explosions",
                        "Blocked sample color",
                        "Applies to blocked sample points and rays.",
                        0xFFFF5555);
        exposureRays.withOption(exposureExposedColor).withOption(exposureBlockedColor);
        exposureLineThickness =
                lineThickness(
                                "explosions.exposure.lineThickness",
                                "Explosions",
                                "Exposure ray thickness",
                                1)
                        .inSection("Exposure sampling", 30)
                        .requires(explosionExposure, exposureRays);
        exposureLabels =
                toggle(
                                "explosions.exposure.labels",
                                "Explosions",
                                "Exposure labels",
                                "Exposed sample count, total and percentage above each captured hitbox.",
                                false)
                        .inSection("Exposure sampling", 30)
                        .summarizedAs("Exposed points and percentage per entity.")
                        .requires(explosionExposure, exposureRays);
        exposureLabelColor =
                color(
                        "explosions.exposure.labelColor",
                        "Explosions",
                        "Exposure label color",
                        "Fades with the exposure rays.",
                        0xFFFFFFFF);
        exposureLabels.withOption(exposureLabelColor);
        exposureLabelScale =
                number(
                                "explosions.exposure.labelScale",
                                "Explosions",
                                "Exposure label scale",
                                "",
                                0.32,
                                0.1,
                                1,
                                false)
                        .inSection("Exposure sampling", 30)
                        .requires(explosionExposure, exposureRays, exposureLabels);
        exposureThroughWalls =
                toggle(
                                "explosions.exposure.throughWalls",
                                "Explosions",
                                "Exposure through walls",
                                "Draw sampling points, rays and labels through blocks without changing exposure results.",
                                true)
                        .inSection("Exposure sampling", 30)
                        .requires(explosionExposure);
        exposureDistance =
                number(
                                "explosions.exposure.distance",
                                "Explosions",
                                "Exposure display distance",
                                "Measured from the camera. Only loaded entities are sampled.",
                                32,
                                1,
                                128,
                                false)
                        .inSection("Exposure sampling", 30)
                        .withUnit("blocks")
                        .requires(explosionExposure);
        exposureEntityLimit =
                number(
                                "explosions.exposure.entityLimit",
                                "Explosions",
                                "Maximum exposure entities",
                                "Nearest in-range entities are sampled first. Shared sample limits can reduce this count.",
                                32,
                                1,
                                128,
                                true)
                        .inSection("Exposure sampling", 30)
                        .requires(explosionExposure);
        itemMerging =
                toggle(
                                "ranges.itemMerging",
                                "Ranges",
                                "Item merging bounds *",
                                "Item hitbox expanded 0.5 blocks on X/Z. Stack compatibility and capacity still control merging.",
                                false)
                        .inSection("Entities", 20)
                        .requires(rangeOverlays);
        itemMergeColor =
                color("ranges.itemMergeColor", "Ranges", "Item merging color", "", 0xFFFFDB64);
        faceOpacity(itemMergeColor);
        itemMerging.withOption(itemMergeColor);
        rangeLineThickness =
                number(
                                "ranges.lineThickness",
                                "Ranges",
                                "Range line thickness",
                                "Applies to all range outlines, including listeners and expanded searches.",
                                2,
                                1,
                                10,
                                true)
                        .inSection("General", -10)
                        .withUnit("px")
                        .requires(rangeOverlays);
        expandedSearch =
                toggle(
                                "ranges.expandedSearch",
                                "Ranges",
                                "Expanded search",
                                "For ranges marked *, also show the padding the game searches: 2 blocks on X/Z and 4 below. Faint outlines mark the subchunks it covers. The range itself is unchanged.",
                                false)
                        .inSection("Search options", 30)
                        .summarizedAs("Show search padding and subchunks for ranges marked *.")
                        .requires(rangeOverlays);
        entityData =
                toggle(
                                "entities.enabled",
                                "Entity data",
                                "Entity data labels",
                                "Show selected fields above nearby entities. Uses server data when available.",
                                false)
                        .inSection("Labels", 10)
                        .requires(overlays);
        entityLabelColor =
                color(
                        "entities.labelColor",
                        "Entity data",
                        "Label color",
                        "Used for fields other than true/false values.",
                        0xFFFFFFFF);
        entityTrueColor =
                color("entities.trueColor", "Entity data", "True value color", "", 0xFF68D99A);
        entityFalseColor =
                color("entities.falseColor", "Entity data", "False value color", "", 0xFFED7D7D);
        entityData
                .withOption(entityLabelColor)
                .withOption(entityTrueColor)
                .withOption(entityFalseColor);
        shortUuid =
                toggle(
                                "entities.shortUuid",
                                "Entity data",
                                "Short UUID",
                                "Show the first 8 UUID characters for entities and owners.",
                                false)
                        .requires(entityData);
        entityTypes =
                store.register(
                                Setting.text(
                                        "entities.types",
                                        "Entity data",
                                        "Entity type filter",
                                        "Comma-separated IDs, e.g. item,creeper. Empty includes all types.",
                                        ""))
                        .inSection("Labels", 10)
                        .summarizedAs("All entities, e.g. item,creeper")
                        .requires(entityData);
        entityDistance =
                number(
                                "entities.distance",
                                "Entity data",
                                "Entity label distance",
                                "Measured from the camera.",
                                32,
                                1,
                                128,
                                false)
                        .inSection("Limits", 30)
                        .withUnit("blocks")
                        .requires(entityData);
        entityLimit =
                number(
                                "entities.limit",
                                "Entity data",
                                "Maximum labeled entities",
                                "Nearest entities are labeled first.",
                                64,
                                1,
                                256,
                                true)
                        .inSection("Limits", 30)
                        .requires(entityData);
        textScale =
                number(
                                "entities.textScale",
                                "Entity data",
                                "Label text scale",
                                "",
                                0.32,
                                0.1,
                                1,
                                false)
                        .inSection("Labels", 10)
                        .requires(entityData);
        entityTracker =
                toggle(
                                "tracker.enabled",
                                "Entity tracker",
                                "Entity tracker",
                                "Outline entity hitboxes from past game ticks.",
                                false)
                        .inSection("History", 10)
                        .summarizedAs("Outlines past entity positions.")
                        .requires(overlays);
        trackerColor =
                color(
                        "tracker.color",
                        "Entity tracker",
                        "History line color",
                        "Applies to past and current hitboxes.",
                        0xFF55FFFF);
        faceOpacity(trackerColor);
        entityTracker.withOption(trackerColor);
        trackerTypes =
                store.register(
                                Setting.text(
                                        "tracker.types",
                                        "Entity tracker",
                                        "Tracked entity types",
                                        "Comma-separated entity IDs, e.g. item,creeper,player. Empty tracks everything but players; add player to track players, yourself included. minecraft: is optional.",
                                        ""))
                        .inSection("History", 10)
                        .summarizedAs("All but players, e.g. item,creeper,player")
                        .requires(entityTracker);
        trackerHistoryTicks =
                number(
                                "tracker.historyTicks",
                                "Entity tracker",
                                "Past ticks",
                                "Past hitboxes kept per entity; 20 ticks is normally 1 second. 0 hides history. Raising it does not bring back older positions.",
                                20,
                                0,
                                1200,
                                true)
                        .inSection("History", 10)
                        .withUnit("ticks")
                        .requires(entityTracker);
        trackerCurrentTick =
                toggle(
                                "tracker.currentTick",
                                "Entity tracker",
                                "Include current tick",
                                "Also outline the current hitbox, styled like the history. Works with Past ticks at 0.",
                                false)
                        .inSection("History", 10)
                        .requires(entityTracker);
        trackerLineThickness =
                number(
                                "tracker.lineThickness",
                                "Entity tracker",
                                "History line thickness",
                                "Also applies to the current hitbox.",
                                2,
                                1,
                                10,
                                true)
                        .inSection("History", 10)
                        .withUnit("px")
                        .requires(entityTracker);
        trackerThroughWalls =
                toggle("tracker.throughWalls", "Entity tracker", "History through walls", "", true)
                        .inSection("History", 10)
                        .requires(entityTracker);
        trackerItemGroups =
                toggle(
                                "tracker.itemGroups",
                                "Entity tracker",
                                "Color items by ID mod 4",
                                "Color item hitboxes by entity ID modulo 4 (groups 0–3). Items must be in Tracked entity types.",
                                false)
                        .inSection("Item ID groups", 15)
                        .requires(entityTracker);
        int[] groupColors = {0xFFFF5555, 0xFF55FF55, 0xFF5599FF, 0xFFFFFF55};
        var itemGroupColors = new ArrayList<Setting<Integer>>();
        for (int group = 0; group < ITEM_GROUPS; group++) {
            Setting<Integer> color =
                    color(
                                    "tracker.itemGroup" + group + ".color",
                                    "Entity tracker",
                                    "Item group color",
                                    "Items whose entity ID modulo 4 matches this group.",
                                    groupColors[group])
                            .labelledAs(UiText.message("Item group %s color", group));
            faceOpacity(color);
            trackerItemGroups.withOption(UiText.message("Group %s", group), color);
            itemGroupColors.add(color);
        }
        trackerItemGroupColors = List.copyOf(itemGroupColors);
        trackerBlockIntersections =
                toggle(
                                "tracker.intersections",
                                "Entity tracker",
                                "Intersected block cells",
                                "Highlight the block cells the current hitbox overlaps, air included. Large grids may be skipped to keep the game smooth.",
                                false)
                        .inSection("Block intersections", 20)
                        .requires(entityTracker);
        trackerIntersectionColor =
                color(
                        "tracker.intersectionColor",
                        "Entity tracker",
                        "Intersection line color",
                        "",
                        0xFFFFAA00);
        faceOpacity(trackerIntersectionColor);
        trackerBlockIntersections.withOption(trackerIntersectionColor);
        trackerIntersectionLineThickness =
                lineThickness(
                                "tracker.intersectionLineThickness",
                                "Entity tracker",
                                "Intersection line thickness",
                                2)
                        .inSection("Block intersections", 20)
                        .requires(entityTracker, trackerBlockIntersections);
        trackerIntersectionThroughWalls =
                toggle(
                                "tracker.intersectionThroughWalls",
                                "Entity tracker",
                                "Intersections through walls",
                                "Draw intersected cells through blocks; independent of hitbox visibility.",
                                true)
                        .inSection("Block intersections", 20)
                        .requires(entityTracker, trackerBlockIntersections);
        trackerDistance =
                number(
                                "tracker.distance",
                                "Entity tracker",
                                "Tracking distance",
                                "Measured from the camera. Only loaded entities are tracked.",
                                32,
                                1,
                                128,
                                false)
                        .inSection("Limits", 30)
                        .withUnit("blocks")
                        .requires(entityTracker);
        trackerLimit =
                number(
                                "tracker.limit",
                                "Entity tracker",
                                "Maximum tracked entities",
                                "Nearest entities are tracked first. An entity that drops out loses its history.",
                                32,
                                1,
                                128,
                                true)
                        .inSection("Limits", 30)
                        .requires(entityTracker);
        rangeDistance =
                number(
                                "ranges.distance",
                                "Ranges",
                                "Range distance",
                                "Measured to range origins. Only loaded chunks are checked.",
                                32,
                                4,
                                128,
                                false)
                        .inSection("Limits", 40)
                        .withUnit("blocks")
                        .requires(rangeOverlays);
        explosionDistance =
                number(
                                "explosions.distance",
                                "Explosions",
                                "Explosion distance",
                                "Measured from the camera.",
                                32,
                                4,
                                128,
                                false)
                        .inSection("Limits", 40)
                        .withUnit("blocks")
                        .requires(explosions);
        blockLimit =
                number(
                                "ranges.blockLimit",
                                "Ranges",
                                "Maximum block ranges",
                                "Nearest blocks are shown first; refreshes twice per second.",
                                128,
                                1,
                                512,
                                true)
                        .inSection("Limits", 40)
                        .requires(rangeOverlays);
        itemLimit =
                number(
                                "ranges.entityLimit",
                                "Ranges",
                                "Maximum entity ranges",
                                "Items, hopper minecarts and mobs share this limit. Nearest first; each entity counts once.",
                                128,
                                1,
                                512,
                                true)
                        .inSection("Limits", 40)
                        .requires(rangeOverlays);
        explosionLimit =
                number(
                                "explosions.limit",
                                "Explosions",
                                "Maximum retained explosions",
                                "Spheres and exposure rays share this limit; oldest explosions are removed first.",
                                64,
                                1,
                                256,
                                true)
                        .inSection("Limits", 40)
                        .requires(explosionOverlays);
        rangeThroughWalls =
                toggle(
                                "ranges.throughWalls",
                                "Ranges",
                                "Ranges through walls",
                                "Show range shapes, labels, block markers and expanded-search markers behind blocks.",
                                true)
                        .inSection("Visibility", 5)
                        .requires(rangeOverlays);
        explosionThroughWalls =
                toggle(
                                "explosions.throughWalls",
                                "Explosions",
                                "Explosion spheres through walls",
                                "Show explosion spheres, center markers and radius labels behind blocks. Source hints and exposure visuals have separate switches.",
                                true)
                        .inSection("Visualization")
                        .requires(explosions);
        explosionSourceHitboxThroughWalls =
                toggle(
                                "explosions.sourceHitboxThroughWalls",
                                "Explosions",
                                "Source hitboxes through walls",
                                "Draw source hitboxes through blocks; independent of spheres and exposure visuals.",
                                false)
                        .inSection("Source hitbox", 10)
                        .requires(explosions, explosionSourceHitbox);
        entityThroughWalls =
                toggle(
                                "entities.throughWalls",
                                "Entity data",
                                "Entity labels through walls",
                                "",
                                true)
                        .inSection("Labels", 10)
                        .requires(entityData);
        rangeLabels =
                toggle(
                                "ranges.labels",
                                "Ranges",
                                "Range labels",
                                "Show range measurements and block labels. Item merging has no label.",
                                true)
                        .inSection("Visibility", 5)
                        .requires(rangeOverlays);
        explosionLabels =
                toggle(
                                "explosions.labels",
                                "Explosions",
                                "Explosion radius labels",
                                "Show each explosion sphere's radius in blocks above its center.",
                                true)
                        .inSection("Visualization")
                        .requires(explosions);
        blockMarkerColor =
                color(
                                "ranges.blockMarkerColor",
                                "Ranges",
                                "Block marker color",
                                "Outlines marking the origin of each range.",
                                0xFFFFFFFF)
                        .inSection("General", -10)
                        .summarizedAs("Outlines marking the origin of each range.")
                        .requires(rangeOverlays);
        blockHitboxes =
                toggle(
                                "blocks.hitboxes.enabled",
                                "Block hitboxes",
                                "Internal block hitboxes",
                                "Outline every cell of a block's collision shape, including the edges inside it.",
                                false)
                        .inSection("General", -10)
                        .requires(overlays);
        blockHitboxColor =
                color(
                        "blocks.hitboxes.color",
                        "Block hitboxes",
                        "Block hitbox color",
                        "",
                        0xFF55FFFF);
        blockHitboxes.withOption(blockHitboxColor);
        blockHitboxMode =
                store.register(
                                Setting.choice(
                                        "blocks.hitboxes.mode",
                                        "Block hitboxes",
                                        "Hitbox targets",
                                        "Targeted block: the block under your crosshair, even one without an outline or reaching into the next block. Nearby blocks: all loaded blocks around the camera.",
                                        HITBOXES_TARGETED,
                                        List.of(HITBOXES_TARGETED, HITBOXES_NEARBY)))
                        .inSection("Visualization", 10)
                        .requires(blockHitboxes);
        blockHitboxContext =
                store.register(
                                Setting.choice(
                                        "blocks.hitboxes.context",
                                        "Block hitboxes",
                                        "Collision context",
                                        "Inspection: the full shape of blocks like scaffolding and powder snow. Player: only the shape that collides with you right now.",
                                        CONTEXT_INSPECTION,
                                        List.of(CONTEXT_INSPECTION, CONTEXT_PLAYER)))
                        .inSection("Visualization", 10)
                        .requires(blockHitboxes);
        blockHitboxLineThickness =
                lineThickness(
                                "blocks.hitboxes.lineThickness",
                                "Block hitboxes",
                                "Block hitbox line thickness",
                                1)
                        .inSection("Appearance", 20)
                        .requires(blockHitboxes);
        blockHitboxThroughWalls =
                toggle(
                                "blocks.hitboxes.throughWalls",
                                "Block hitboxes",
                                "Hitboxes through walls",
                                "Draw internal hitbox edges through block models and surrounding blocks.",
                                true)
                        .inSection("Appearance", 20)
                        .requires(blockHitboxes);
        blockHitboxRadius =
                number(
                                "blocks.hitboxes.radius",
                                "Block hitboxes",
                                "Nearby hitbox radius",
                                "For Nearby blocks. Measured from the camera to each collision shape.",
                                4,
                                1,
                                8,
                                false)
                        .inSection("Limits", 30)
                        .withUnit("blocks")
                        .requires(blockHitboxes);
        blockHitboxLimit =
                number(
                                "blocks.hitboxes.limit",
                                "Block hitboxes",
                                "Maximum nearby hitbox blocks",
                                "For Nearby blocks. The nearest are drawn first.",
                                32,
                                1,
                                128,
                                true)
                        .inSection("Limits", 30)
                        .requires(blockHitboxes);
        netherChunks =
                toggle(
                                "portals.chunks.enabled",
                                "Portals",
                                "Scaled chunk borders",
                                "The other dimension's chunk borders, scaled like portal coordinates: Nether chunks every 128 blocks in the Overworld, Overworld chunks every 2 blocks in the Nether.",
                                false)
                        .inSection("Chunk borders", 0)
                        .requires(overlays);
        netherChunkColor =
                color(
                        "portals.chunks.color",
                        "Portals",
                        "Scaled chunk border color",
                        "",
                        0xFFFF7A3D);
        netherChunks.withOption(netherChunkColor);
        netherChunkLineThickness =
                lineThickness(
                                "portals.chunks.lineThickness",
                                "Portals",
                                "Chunk border line thickness",
                                2)
                        .inSection("Chunk borders", 0)
                        .requires(netherChunks);
        netherChunkThroughWalls =
                toggle(
                                "portals.chunks.throughWalls",
                                "Portals",
                                "Chunk borders through walls",
                                "",
                                false)
                        .inSection("Chunk borders", 0)
                        .requires(netherChunks);
        portalLinking =
                toggle(
                                "portals.enabled",
                                "Portals",
                                "Portal linking range",
                                "Show where the selected portal looks for its exit in the other dimension, and which loaded portal it links to. Select a portal by going through it, with /pocket portal, or with its key under Controls.",
                                false)
                        .inSection("Portal linking", 10)
                        .requires(overlays);
        portalAutoSelect =
                toggle(
                                "portals.autoSelect",
                                "Portals",
                                "Select portals you travel through",
                                "",
                                true)
                        .inSection("Portal linking", 10)
                        .requires(portalLinking);
        portalTargetColor =
                color(
                        "portals.targetColor",
                        "Portals",
                        "Portal target color",
                        "The selected portal and where it leads.",
                        0xFFFFE04D);
        faceOpacity(portalTargetColor, true);
        portalSearchColor =
                color(
                        "portals.searchColor",
                        "Portals",
                        "Portal search area color",
                        "Where the game looks for an exit portal: 16 blocks around the target in the Nether, 128 in the Overworld. Portals inside are drawn fainter.",
                        0xFFB070FF);
        portalLinkColor =
                color("portals.linkColor", "Portals", "Linked portal color", "", 0xFF55FF7F);
        portalLinking
                .withOption(portalTargetColor)
                .withOption(portalSearchColor)
                .withOption(portalLinkColor);
        portalLineThickness =
                lineThickness("portals.lineThickness", "Portals", "Portal line thickness", 2)
                        .inSection("Portal linking", 10)
                        .requires(portalLinking);
        portalLabels =
                toggle("portals.labels", "Portals", "Portal labels", "", true)
                        .inSection("Portal linking", 10)
                        .requires(portalLinking);
        portalThroughWalls =
                toggle("portals.throughWalls", "Portals", "Portals through walls", "", true)
                        .inSection("Portal linking", 10)
                        .requires(portalLinking);
        scans =
                toggle(
                                "scans.enabled",
                                "Scan rendering",
                                "Block scan outlines",
                                "Hiding block outlines does not stop scanning or saving.",
                                true)
                        .inSection("Visibility", 0)
                        .requires(overlays);
        scanColor =
                color(
                        "scans.color",
                        "Scan rendering",
                        "Block scan color",
                        "Default outline color; each scan can set its own per block type. Faces apply to all scans.",
                        0xFFFF55FF);
        faceOpacity(scanColor);
        scans.withOption(scanColor);
        scanLineThickness =
                lineThickness(
                                "scans.lineThickness",
                                "Scan rendering",
                                "Block scan line thickness",
                                2)
                        .inSection("Appearance", 10)
                        .requires(scans);
        scanThroughWalls =
                toggle("scans.throughWalls", "Scan rendering", "Scans through walls", "", true)
                        .inSection("Visibility", 0)
                        .requires(scans);
        scanAreaOutlines =
                toggle(
                                "scans.area.enabled",
                                "Scan rendering",
                                "Scan area outlines",
                                "Outline the area of each saved scan that has Show area on.",
                                true)
                        .inSection("Area outlines", 20)
                        .requires(overlays);
        scanAreaColor =
                color(
                        "scans.area.color",
                        "Scan rendering",
                        "Scan area color",
                        "Applies to the full-area box, not individual block highlights.",
                        0xAA55FFFF);
        scanAreaOutlines.withOption(scanAreaColor);
        scanAreaLineThickness =
                lineThickness(
                                "scans.area.lineThickness",
                                "Scan rendering",
                                "Scan area line thickness",
                                2)
                        .inSection("Area outlines", 20)
                        .requires(scanAreaOutlines);
        scanAreaThroughWalls =
                toggle(
                                "scans.area.throughWalls",
                                "Scan rendering",
                                "Scan areas through walls",
                                "Draw area boxes through blocks; independent of block highlight visibility.",
                                true)
                        .inSection("Area outlines", 20)
                        .requires(scanAreaOutlines);
        scanPendingChunkLimit =
                number(
                                "scans.pendingChunkLimit",
                                "Scan rendering",
                                "Pending chunk coordinates",
                                "How many pending chunks to list by coordinates under the count. 0 shows only the count.",
                                3,
                                0,
                                10,
                                true)
                        .inSection("Pending chunks", 30)
                        .requires(overlays);
        sphereSegments =
                number(
                                "render.sphereSegments",
                                "Rendering",
                                "Sphere smoothness",
                                "Segments per sphere ring; higher values make smoother circles.",
                                32,
                                12,
                                64,
                                true)
                        .inSection("Sphere visualization", 20);
        sphereLineDensity =
                number(
                                "render.sphereLineDensity",
                                "Rendering",
                                "Sphere line density",
                                "Vertical circles per sphere; changes grid density, not radius.",
                                4,
                                2,
                                16,
                                true)
                        .inSection("Sphere visualization", 20);
        blockLengthUnit =
                store.register(
                                Setting.choice(
                                        "encyclopedia.blockUnit",
                                        "Encyclopedias",
                                        "Block lengths",
                                        "Sizes and gaps in the block encyclopedia. One block is 16 px.",
                                        UNIT_PIXELS,
                                        List.of(UNIT_PIXELS, UNIT_BLOCKS)))
                        .inSection("Units", 0);
        entityLengthUnit =
                store.register(
                                Setting.choice(
                                        "encyclopedia.entityUnit",
                                        "Encyclopedias",
                                        "Entity lengths",
                                        "Hitboxes and heights in the entity encyclopedia. One block is 16 px.",
                                        UNIT_BLOCKS,
                                        List.of(UNIT_PIXELS, UNIT_BLOCKS)))
                        .inSection("Units", 1);
        mapRecord =
                toggle(
                                "map.record",
                                "Map",
                                "Record map",
                                "Save the chunks you see, and those the server sends, to this world's map. Off, the map still shows what it has saved but adds nothing, and asks the server for nothing.",
                                true)
                        .inSection("Recording", -20);
        mapFillUnseen =
                toggle(
                                "map.fillUnseen",
                                "Map",
                                "Fill unseen chunks from server",
                                "On servers with Pocket that allow it, load map data for chunks you have not visited.",
                                true)
                        .inSection("Server sync", -10)
                        .requires(mapRecord);
        mapRefreshSaved =
                toggle(
                                "map.refreshSaved",
                                "Map",
                                "Refresh saved chunks from server",
                                "When the map stops moving, check saved chunks against the server and replace ones that changed while you were away.",
                                true)
                        .inSection("Server sync", -10)
                        .requires(mapRecord);
        mapRefreshIntervalMinutes =
                number(
                                "map.refreshIntervalMinutes",
                                "Map",
                                "Saved chunk recheck interval",
                                "Minimum time before the server is asked about the same chunk again. 0 checks each chunk once per session.",
                                5,
                                0,
                                1440,
                                true)
                        .withUnit("min")
                        .inSection("Server sync", -10)
                        .requires(mapRecord, mapRefreshSaved);
        mapFastSync =
                toggle(
                                "map.fastSync",
                                "Map",
                                "Fast map sync",
                                "Sync the whole map as fast as the server can read it, past its usual rate limit. Needs the server's permission (operators by default), and keeps it busy while syncing, which can also slow other players' map views.",
                                false)
                        .inSection("Server sync", -10)
                        .requires(mapRecord);
        map2dStyle =
                store.register(
                                Setting.choice(
                                        "map.style2d",
                                        "Map",
                                        "2D map style",
                                        "Detailed textures: colors from your resource packs, with block textures up close. Texture colors: the same colors, one per block at every zoom. Classic colors: the flat palette of vanilla maps.",
                                        MAP_DETAILED_TEXTURES,
                                        List.of(
                                                MAP_DETAILED_TEXTURES,
                                                MAP_TEXTURE_COLORS,
                                                MAP_CLASSIC_COLORS)))
                        .inSection("Appearance", -5);
        mapTime =
                store.register(
                                Setting.choice(
                                        "map.time",
                                        "Map",
                                        "2D map time",
                                        "World time follows the time of day and weather where you are. Night makes torches, lava and other lights stand out.",
                                        MAP_TIME_WORLD,
                                        List.of(MAP_TIME_WORLD, MAP_TIME_DAY, MAP_TIME_NIGHT)))
                        .inSection("Appearance", -5);
        mapHeatColors =
                store.register(
                                Setting.choice(
                                        "map.heatColors",
                                        "Map",
                                        "Scan heatmap colors",
                                        "Heat runs from deep red where few blocks were found to pale yellow where the most were, and gets steadily lighter. Blue to red runs through green and yellow.",
                                        MAP_HEAT_GLOW,
                                        List.of(MAP_HEAT_GLOW, MAP_HEAT_SPECTRUM)))
                        .inSection("Appearance", -5);
        map3dTextures =
                toggle(
                                "map.textures3d",
                                "Map",
                                "Textured 3D map",
                                "Draw the 3D map with your resource packs' block models, textures and biome colors. Off uses flat classic map colors.",
                                true)
                        .inSection("Appearance", -5);
        mapCaverns =
                toggle(
                                "map.caverns",
                                "Map",
                                "Show Nether caverns",
                                "Show the caverns under the bedrock roof instead of the roof, in 2D and 3D.",
                                false)
                        .inSection("Appearance", -5);
        mapMaxZoom =
                number(
                                "map.maxZoom",
                                "Map",
                                "Max 2D map zoom",
                                "How far the 2D map zooms in: how many pixels one block covers at the closest zoom.",
                                16,
                                1,
                                128,
                                true)
                        .withUnit("px");
        mapMinZoom =
                number(
                                "map.minZoom",
                                "Map",
                                "2D map zoom",
                                "How far the 2D map zooms out (left handle) and in (right handle), in pixels per block: at 1 every block is one pixel, at 1/128 one pixel covers 128 blocks, and at 128 a block is 128 pixels wide.",
                                1.0 / 128,
                                1.0 / 128,
                                1,
                                false)
                        .withUnit("px")
                        .withFractions()
                        .withRangeEnd(mapMaxZoom)
                        .withPowerOfTwoSlider()
                        .inSection("Appearance", -5);
        mapSelectionColor =
                color(
                                "map.selectionColor",
                                "Map",
                                "Selection color",
                                "Chunks selected on the 2D map: outlined in this color and filled with it a quarter as opaque.",
                                0xFFEBB352)
                        .inSection("Appearance", -5);
        mapHoverColor =
                color(
                                "map.hoverColor",
                                "Map",
                                "Hover outline color",
                                "The chunk under the cursor on the 2D map: outlined in this color and filled with it a quarter as opaque.",
                                0x50FFFFFF)
                        .inSection("Appearance", -5);
        mapScanAreas =
                toggle(
                                "map.scanAreas",
                                "Map",
                                "Scan areas",
                                "Outline the areas of saved scans on the 2D map in each scan's area color, and stripe the chunks a scan has yet to check. Hide a scan from the map with Hide on map on the Scans tab.",
                                true)
                        .inSection("Appearance", -5);
        mapLive3DUpdates =
                toggle(
                                "map.live3DUpdates",
                                "Map",
                                "Live 3D updates",
                                "Update the 3D view as blocks change, at most every few seconds. Off keeps each chunk as it was when it loaded.",
                                true)
                        .inSection("Appearance", -5);
        waypointsInGame =
                toggle(
                                "waypoints.inGame",
                                "Map",
                                "Show waypoints in game",
                                "Draw your current dimension's waypoints in the world. Hide single waypoints in the map's waypoint list.",
                                true)
                        .inSection("Waypoints", -3);
        waypointBeams =
                toggle(
                                "waypoints.beams",
                                "Map",
                                "Waypoint beams",
                                "Also draw a thin colored beam through each waypoint, visible through walls and from far away.",
                                false)
                        .inSection("Waypoints", -3)
                        .requires(waypointsInGame);
        waypointLabels =
                toggle(
                                "waypoints.labels",
                                "Map",
                                "Waypoint labels",
                                "Show a small marker for each waypoint, with its name and distance when you look toward it or stand close.",
                                true)
                        .inSection("Waypoints", -3)
                        .requires(waypointsInGame);
        waypointChatLinks =
                toggle(
                                "waypoints.chatLinks",
                                "Map",
                                "Clickable shared waypoints",
                                "Turn waypoints shared in chat into links that add them to your list.",
                                true)
                        .inSection("Waypoints", -3);
        minimap =
                toggle(
                                "minimap.enabled",
                                "Map",
                                "Minimap",
                                "Show a minimap on the HUD using your saved and live-recorded map tiles. Never requests chunks from the server.",
                                false)
                        .inSection("Minimap", -2);
        minimapSize =
                number(
                                "minimap.size",
                                "Map",
                                "Minimap size",
                                "Width and height of the minimap in GUI pixels.",
                                96,
                                48,
                                240,
                                true)
                        .withUnit("px")
                        .inSection("Minimap", -2)
                        .requires(minimap);
        minimapZoom =
                number(
                                "minimap.zoom",
                                "Map",
                                "Minimap zoom",
                                "Blocks shown per GUI pixel. Smaller values zoom in; larger values zoom out.",
                                1,
                                0.25,
                                16,
                                false)
                        .withFractions()
                        .withUnit("blocks/px")
                        .inSection("Minimap", -2)
                        .requires(minimap);
        minimapCorner =
                store.register(
                                Setting.choice(
                                        "minimap.corner",
                                        "Map",
                                        "Minimap position",
                                        "Which corner of the screen the minimap sits in. In the top right, the minimap sits below status effects and above scan and map sync progress.",
                                        MINIMAP_TOP_LEFT,
                                        List.of(
                                                MINIMAP_TOP_LEFT,
                                                MINIMAP_TOP_RIGHT,
                                                MINIMAP_BOTTOM_LEFT,
                                                MINIMAP_BOTTOM_RIGHT)))
                        .inSection("Minimap", -2)
                        .requires(minimap);
        minimapRotation =
                store.register(
                                Setting.choice(
                                        "minimap.rotation",
                                        "Map",
                                        "Minimap rotation",
                                        "North up keeps north at the top. Player up rotates the map so the direction you face is at the top.",
                                        MINIMAP_NORTH_UP,
                                        List.of(MINIMAP_NORTH_UP, MINIMAP_PLAYER_UP)))
                        .inSection("Minimap", -2)
                        .requires(minimap);
        minimapShape =
                store.register(
                                Setting.choice(
                                        "minimap.shape",
                                        "Map",
                                        "Minimap shape",
                                        "Draw the minimap as a square or a circle.",
                                        MINIMAP_SQUARE,
                                        List.of(MINIMAP_SQUARE, MINIMAP_CIRCLE)))
                        .inSection("Minimap", -2)
                        .requires(minimap);
        minimapWaypoints =
                toggle(
                                "minimap.waypoints",
                                "Map",
                                "Show waypoints on minimap",
                                "Draw your current dimension's waypoints on the minimap. Waypoints outside the frame sit on its edge.",
                                true)
                        .inSection("Minimap", -2)
                        .requires(minimap);
        mapSurfaceCacheMb =
                number(
                                "map.surfaceCacheMb",
                                "Map",
                                "2D map cache",
                                "Memory for 2D map tiles. Tiles on screen always stay loaded, so large views may briefly use more; the rest reload from disk.",
                                64,
                                4,
                                512,
                                true)
                        .withUnit("MiB")
                        .inSection("Memory", 10);
        mapVoxelCacheMb =
                number(
                                "map.voxelCacheMb",
                                "Map",
                                "3D map cache",
                                "Memory for 3D map chunks and their GPU meshes. 3D data is never saved to disk.",
                                96,
                                8,
                                1024,
                                true)
                        .withUnit("MiB")
                        .inSection("Memory", 10);
    }

    /** Page switches combine with the global switch; callers test these, not raw toggles. */
    public boolean explosionsActive() {
        return overlays.get() && explosionOverlays.get();
    }

    public boolean exposureActive() {
        return explosionsActive() && explosionExposure.get();
    }

    public boolean rangesActive() {
        return overlays.get() && rangeOverlays.get();
    }

    public boolean entityDataActive() {
        return overlays.get() && entityData.get();
    }

    public boolean trackerActive() {
        return overlays.get() && entityTracker.get();
    }

    public boolean scansActive() {
        return overlays.get() && scans.get();
    }

    public boolean blockHitboxesActive() {
        return overlays.get() && blockHitboxes.get();
    }

    public boolean netherChunksActive() {
        return overlays.get() && netherChunks.get();
    }

    public boolean portalLinkingActive() {
        return overlays.get() && portalLinking.get();
    }

    /**
     * Gives a color its own "Faces" switch and face opacity, both edited in its color picker. The
     * switch is named after its color, so its own label is only a placeholder.
     */
    public Setting<Double> faceOpacity(Setting<Integer> color) {
        return faceOpacity(color, false);
    }

    /** Face colors use a color's RGB with its own face opacity, edited in the color picker. */
    public Setting<Double> faceOpacity(Setting<Integer> color, boolean defaultOn) {
        Setting<Boolean> fill =
                toggle(color.key() + ".faces", color.category(), "Faces", "", defaultOn);
        Setting<Double> opacity =
                store.register(
                        Setting.number(
                                color.key() + ".faceOpacity",
                                color.category(),
                                "Face opacity",
                                "Filled-face opacity: 0 transparent, 255 opaque. Independent of outline alpha.",
                                48,
                                0,
                                255,
                                true));
        color.withFaceOpacity(opacity).withFaceFill(fill);
        return opacity;
    }

    /** How wide an overlay's lines are drawn, in pixels. */
    private Setting<Double> lineThickness(String key, String category, String label, double value) {
        return number(key, category, label, "", value, 1, 10, true).withUnit("px");
    }

    public Setting<Boolean> toggle(
            String key, String category, String label, String description, boolean value) {
        return store.register(Setting.toggle(key, category, label, description, value));
    }

    public Setting<Integer> color(
            String key, String category, String label, String description, int value) {
        return store.register(Setting.color(key, category, label, description, value));
    }

    private Setting<Double> number(
            String key,
            String category,
            String label,
            String description,
            double value,
            double min,
            double max,
            boolean integral) {
        return store.register(
                Setting.number(key, category, label, description, value, min, max, integral));
    }
}
