package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.Locale;

/** The index schema also supplies the labels and explanations used by the screens. */
public enum BlockMetric implements EncyclopediaProperty<BlockReport> {
    LIGHT("Light level", "Light", false, "Light emitted by this state, from 0 to 15."),
    PISTON_REACTION(
            "Piston reaction",
            "Physics",
            "How a piston treats it. Hardness, block entities and piston rules also decide whether it moves.",
            List.of(
                    UiText.mark("Normal"),
                    UiText.mark("Breaks"),
                    UiText.mark("Blocks pistons"),
                    UiText.mark("Ignored"),
                    UiText.mark("Push only"))),
    SPAWNABLE(
            "Spawnable on",
            "Physics",
            true,
            "Passes the zombie spawn-surface check. Light, biome, space, and other rules still apply."),
    CONDUCTIVE("Conductive", "Redstone", true, "Conducts redstone power through the block."),
    EMITS_POWER(
            "Power source",
            "Redstone",
            true,
            "Can power redstone by itself, like a lever, a redstone torch or a daylight detector."),
    MOVABLE(
            "Movable",
            "Physics",
            true,
            "A piston can push this state without breaking it (ignoring world limits). Includes push-only states."),
    STICKY(
            "Sticky",
            "Physics",
            true,
            "Slime or honey blocks moved by a piston pull it along. Excludes immovable, break-on-push and push-only states; slime and honey don't stick to each other."),
    WATERLOGGABLE(
            "Waterloggable",
            "Physics",
            true,
            "Has a waterlogged property or accepts water as a liquid container."),
    REPLACEABLE(
            "Replaceable",
            "Physics",
            true,
            "Placing a block into its space replaces it, like short grass or water."),
    REDIRECTS_REDSTONE(
            "Redirects redstone",
            "Redstone",
            true,
            "Can connect to redstone wire in at least one horizontal direction, regardless of current power."),
    COMPARATOR(
            "Comparator output",
            "Redstone",
            true,
            "Can provide comparator output. Actual strength depends on state, inventory, or other world data."),
    BLOCK_UPDATER(
            "Neighbor update handler",
            "Updates",
            true,
            "Handles neighbor changes, including inherited behavior. Does not guarantee update propagation."),
    SHAPE_UPDATER(
            "Shape update handler",
            "Updates",
            true,
            "Handles neighbor shape updates, including inherited behavior. Does not guarantee update propagation."),
    BLOCK_ENTITY(
            "Block entity",
            "Updates",
            true,
            "Stores extra data in a block entity, like a chest's items or a sign's text. Pistons cannot move it."),
    FRICTION(
            "Friction",
            "Physics",
            false,
            "Slipperiness when walked on: 0.6 for most blocks, higher is more slippery, such as 0.98 for ice."),
    SPEED_FACTOR(
            "Speed factor",
            "Physics",
            false,
            "Multiplies the speed of entities on it: 1 for most blocks, 0.4 for soul sand and honey."),
    JUMP_FACTOR(
            "Jump factor",
            "Physics",
            false,
            "Multiplies the jump height of entities on it: 1 for most blocks, 0.5 for honey."),
    BOUNCE(
            "Bounce",
            "Physics",
            false,
            "How much of a landing's speed it returns upward: 0 for most blocks, more for slime and beds."),
    MOVEMENT(
            "Affects movement speed",
            "Physics",
            true,
            "Changes speed, jump, friction, or bounce; includes fluid, climbing, Soul Speed, and contact effects. May depend on the entity or conditions."),
    SUFFOCATES("Suffocates mobs", "Physics", true, "Passes vanilla's suffocating-state check."),
    OBSTRUCTS_CACTUS(
            "Obstructs cactus",
            "Physics",
            true,
            "A cactus next to it breaks: this state is solid or holds lava."),
    RANDOM_TICKABLE(
            "Random tickable",
            "Updates",
            true,
            "This state receives random block ticks. Mature or inactive states may differ."),
    PATHFINDABLE(
            "Mobs path through",
            "Physics",
            true,
            "Land mobs plan paths through it as open space. Full blocks count as walls; mobs judge doors, fences and the like by their own rules."),
    FALLING(
            "Falling block",
            "Physics",
            true,
            "Falls like sand when nothing holds it up. Scaffolding falls when too far from support, and pointed dripstone only when it hangs down."),
    TOP_SUPPORT(
            "Top support",
            "Support",
            "What its top face holds up. Full holds anything, such as doors and redstone dust; Center holds torches, candles and lanterns; Rim holds rails, repeaters and comparators. Pressure plates need Rim or Center.",
            support()),
    BOTTOM_SUPPORT(
            "Bottom support",
            "Support",
            "What can hang from its bottom face. Center holds hanging lanterns, hanging signs and spore blossoms; Full also holds bells, buttons and levers. Hanging lanterns also refuse blocks in #unstable_bottom_center.",
            support()),
    SIDE_SUPPORT(
            "Side support",
            "Support",
            "What every side holds, so the weakest of the four. Full holds wall torches, ladders, buttons, levers and wall signs on any side.",
            support()),
    SUPPORTS_DUST(
            "Holds redstone dust",
            "Support",
            true,
            "Redstone dust can sit on top: a full top face, or a hopper."),
    COLLISION("Has collision", "Shape", true, "Has a collision shape, checked without an entity."),
    FULL_CUBE("Full cube", "Shape", true, "Collision fills one complete block."),
    FULL_TOP(
            "Full top face",
            "Shape",
            true,
            "Collision fills the block's entire top boundary face."),
    FULL_SIDE(
            "Full side face",
            "Shape",
            true,
            "At least one side face is fully solid. The Shape section shows each side."),
    OPAQUE("Opaque", "Light", true, "Occlusion shape fills a complete block."),
    OPACITY(
            "Opacity",
            "Light",
            false,
            "Light dampening from 0 to 15; separate from shape occlusion."),
    BLAST_RESISTANCE(
            "Blast resistance",
            "Material",
            false,
            "Base explosion resistance. Fluids and explosion rules can change the effective value."),
    HARDNESS("Hardness", "Material", false, "Breaking hardness; -1 means unbreakable."),
    TOOL(
            "Fastest tool",
            "Material",
            "The tool that mines it fastest. Any means no tool speeds it up.",
            List.of(
                    UiText.mark("Any"),
                    UiText.mark("Pickaxe"),
                    UiText.mark("Axe"),
                    UiText.mark("Shovel"),
                    UiText.mark("Hoe"),
                    UiText.mark("Sword"),
                    UiText.mark("Shears"))),
    TIER(
            "Tool needed for drops",
            "Material",
            "The weakest tool that makes it drop items. Gold tools count as wooden and copper as stone. Some blocks, like glass, still need Silk Touch.",
            List.of(
                    UiText.mark("None"),
                    UiText.mark("Wooden"),
                    UiText.mark("Stone"),
                    UiText.mark("Iron"),
                    UiText.mark("Diamond"),
                    UiText.mark("Netherite"),
                    UiText.mark("No tool works"))),
    FLAMMABLE(
            "Flammable",
            "Material",
            true,
            "Fire can spread to it or burn it away. Waterlogged states have zero fire odds. Lava can also start fires next to some blocks fire cannot burn, such as wooden doors."),
    IGNITE_ODDS(
            "Fire spread odds",
            "Material",
            false,
            "How readily fire next to it keeps spreading; higher spreads faster. Planks are 5, leaves 30."),
    BURN_ODDS(
            "Burn-away odds",
            "Material",
            false,
            "How readily fire destroys it; higher burns faster. Planks are 20, leaves 60."),
    IGNITED_BY_LAVA(
            "Lava sets it alight",
            "Material",
            true,
            "Lava nearby can set it on fire, even where fire could not spread to it, like wooden doors."),
    HAS_ITEM(
            "Has an item",
            "Material",
            true,
            "Exists as an item, so it can be held, given or kept in an inventory."),
    WITHER_IMMUNE("Wither-proof", "Material", true, "The wither cannot break it."),
    DRAGON_IMMUNE(
            "Dragon-proof",
            "Material",
            true,
            "The ender dragon cannot break it by flying through it."),
    INSTRUMENT(
            "Note block sound",
            "Material",
            "What a note block plays when standing on it. Mob heads instead set the sound of the note block below them.",
            List.of(
                    UiText.mark("Harp"),
                    UiText.mark("Bass drum"),
                    UiText.mark("Snare drum"),
                    UiText.mark("Clicks"),
                    UiText.mark("Bass"),
                    UiText.mark("Flute"),
                    UiText.mark("Bell"),
                    UiText.mark("Guitar"),
                    UiText.mark("Chime"),
                    UiText.mark("Xylophone"),
                    UiText.mark("Iron xylophone"),
                    UiText.mark("Cow bell"),
                    UiText.mark("Didgeridoo"),
                    UiText.mark("Bit"),
                    UiText.mark("Banjo"),
                    UiText.mark("Pling"),
                    UiText.mark("Trumpet"),
                    UiText.mark("Exposed trumpet"),
                    UiText.mark("Oxidized trumpet"),
                    UiText.mark("Weathered trumpet"),
                    UiText.mark("Zombie"),
                    UiText.mark("Skeleton"),
                    UiText.mark("Creeper"),
                    UiText.mark("Ender dragon"),
                    UiText.mark("Wither skeleton"),
                    UiText.mark("Piglin"),
                    UiText.mark("Custom head"))),
    MAP_COLOR(
            "Map color",
            "Material",
            "The color it has on maps. None means maps show nothing there.",
            List.of(
                    UiText.mark("None"),
                    UiText.mark("Grass"),
                    UiText.mark("Sand"),
                    UiText.mark("Wool"),
                    UiText.mark("Fire"),
                    UiText.mark("Ice"),
                    UiText.mark("Metal"),
                    UiText.mark("Plant"),
                    UiText.mark("Snow"),
                    UiText.mark("Clay"),
                    UiText.mark("Dirt"),
                    UiText.mark("Stone"),
                    UiText.mark("Water"),
                    UiText.mark("Wood"),
                    UiText.mark("Quartz"),
                    UiText.mark("Orange"),
                    UiText.mark("Magenta"),
                    UiText.mark("Light blue"),
                    UiText.mark("Yellow"),
                    UiText.mark("Lime"),
                    UiText.mark("Pink"),
                    UiText.mark("Gray"),
                    UiText.mark("Light gray"),
                    UiText.mark("Cyan"),
                    UiText.mark("Purple"),
                    UiText.mark("Blue"),
                    UiText.mark("Brown"),
                    UiText.mark("Green"),
                    UiText.mark("Red"),
                    UiText.mark("Black"),
                    UiText.mark("Gold"),
                    UiText.mark("Diamond"),
                    UiText.mark("Lapis"),
                    UiText.mark("Emerald"),
                    UiText.mark("Podzol"),
                    UiText.mark("Nether"),
                    UiText.mark("White terracotta"),
                    UiText.mark("Orange terracotta"),
                    UiText.mark("Magenta terracotta"),
                    UiText.mark("Light blue terracotta"),
                    UiText.mark("Yellow terracotta"),
                    UiText.mark("Lime terracotta"),
                    UiText.mark("Pink terracotta"),
                    UiText.mark("Gray terracotta"),
                    UiText.mark("Light gray terracotta"),
                    UiText.mark("Cyan terracotta"),
                    UiText.mark("Purple terracotta"),
                    UiText.mark("Blue terracotta"),
                    UiText.mark("Brown terracotta"),
                    UiText.mark("Green terracotta"),
                    UiText.mark("Red terracotta"),
                    UiText.mark("Black terracotta"),
                    UiText.mark("Crimson nylium"),
                    UiText.mark("Crimson stem"),
                    UiText.mark("Crimson hyphae"),
                    UiText.mark("Warped nylium"),
                    UiText.mark("Warped stem"),
                    UiText.mark("Warped hyphae"),
                    UiText.mark("Warped wart block"),
                    UiText.mark("Deepslate"),
                    UiText.mark("Raw iron"),
                    UiText.mark("Glow lichen"))),
    FLUSHED(
            "Gets flushed",
            "Physics",
            true,
            "Flowing water washes it away when it can enter from a side or from above. Neighboring blocks can still keep water from reaching it."),
    BLOCKS_MOTION(
            "Legacy blocks motion",
            "Physics",
            true,
            "Deprecated motion-blocking flag; separate from collision shape."),
    WIDTH(
            "Width",
            "Shape",
            false,
            "Outer collision span on X, in pixels. One block = 16 px; empty = 0."),
    HEIGHT("Height", "Shape", false, "Outer collision span on Y, in pixels; may exceed 16 px."),
    DEPTH("Depth", "Shape", false, "Outer collision span on Z, in pixels."),
    TOP_GAP(
            "Top gap",
            "Shape",
            false,
            "Pixels from the top boundary to exposed upper collision surfaces, including cavities. Negative values extend outside the block."),
    BOTTOM_GAP(
            "Bottom gap",
            "Shape",
            false,
            "Pixels from the bottom boundary to exposed lower collision surfaces, including cavities."),
    SIDE_GAP(
            "Side gap",
            "Shape",
            false,
            "Pixels from the sides to exposed collision surfaces. The Shape section shows each face and its open area.");

    private final String label;
    private final String group;
    private final boolean binary;
    private final String description;
    private final List<String> options;

    BlockMetric(String label, String group, boolean binary, String description) {
        this.label = label;
        this.group = group;
        this.binary = binary;
        this.description = description;
        this.options = List.of();
    }

    BlockMetric(String label, String group, String description, List<String> options) {
        this.label = label;
        this.group = group;
        this.binary = false;
        this.description = description;
        this.options = options;
    }

    @Override
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    @Override
    public String label() {
        return UiText.text(label);
    }

    @Override
    public String group() {
        return group;
    }

    @Override
    public String pickerGroup() {
        return switch (this) {
            case HARDNESS, BLAST_RESISTANCE, TOOL, TIER, WITHER_IMMUNE, DRAGON_IMMUNE ->
                    UiText.mark("Mining");
            case COLLISION,
                    FULL_CUBE,
                    FULL_TOP,
                    FULL_SIDE,
                    WIDTH,
                    HEIGHT,
                    DEPTH,
                    TOP_GAP,
                    BOTTOM_GAP,
                    SIDE_GAP ->
                    UiText.mark("Shape");
            case TOP_SUPPORT, BOTTOM_SUPPORT, SIDE_SUPPORT, SUPPORTS_DUST -> UiText.mark("Support");
            case PISTON_REACTION,
                    MOVABLE,
                    STICKY,
                    BLOCK_UPDATER,
                    SHAPE_UPDATER,
                    BLOCK_ENTITY,
                    RANDOM_TICKABLE ->
                    UiText.mark("Pistons & updates");
            case FRICTION,
                    SPEED_FACTOR,
                    JUMP_FACTOR,
                    BOUNCE,
                    MOVEMENT,
                    PATHFINDABLE,
                    WATERLOGGABLE,
                    FLUSHED,
                    REPLACEABLE,
                    FALLING ->
                    UiText.mark("Movement & fluids");
            case FLAMMABLE, IGNITE_ODDS, BURN_ODDS, IGNITED_BY_LAVA -> UiText.mark("Fire");
            case CONDUCTIVE, EMITS_POWER, REDIRECTS_REDSTONE, COMPARATOR -> UiText.mark("Redstone");
            case LIGHT, OPAQUE, OPACITY -> UiText.mark("Light");
            case SPAWNABLE,
                    SUFFOCATES,
                    OBSTRUCTS_CACTUS,
                    BLOCKS_MOTION,
                    HAS_ITEM,
                    INSTRUMENT,
                    MAP_COLOR ->
                    UiText.mark("Mobs & misc");
        };
    }

    public boolean binary() {
        return binary;
    }

    @Override
    public String description() {
        return UiText.text(description);
    }

    @Override
    public Kind kind() {
        return !options.isEmpty() ? Kind.CHOICE : binary ? Kind.FLAG : Kind.NUMBER;
    }

    @Override
    public List<String> options() {
        return options;
    }

    @Override
    public boolean ordered() {
        return this == TIER
                || this == TOP_SUPPORT
                || this == BOTTOM_SUPPORT
                || this == SIDE_SUPPORT;
    }

    /** What a face can hold, weakest first; Full holds everything the others do. */
    private static List<String> support() {
        return List.of(
                UiText.mark("None"),
                UiText.mark("Center"),
                UiText.mark("Rim"),
                UiText.mark("Rim and center"),
                UiText.mark("Full"));
    }

    @Override
    public Unit unit() {
        return switch (this) {
            case WIDTH, HEIGHT, DEPTH, TOP_GAP, BOTTOM_GAP, SIDE_GAP -> Unit.PIXELS;
            default -> Unit.NONE;
        };
    }

    /**
     * Only how it looks on maps, sounds under a note block, or whether it has an item. Families
     * group blocks that differ in nothing else, such as wool colors, copper as it weathers, or a
     * flower pot and the potted plants without items of their own.
     */
    public boolean cosmetic() {
        return this == MAP_COLOR || this == INSTRUMENT || this == HAS_ITEM;
    }

    /** Read from tags, which only a joined world has; outside one these show no value. */
    public boolean needsWorld() {
        return switch (this) {
            case TOOL, TIER, WITHER_IMMUNE, DRAGON_IMMUNE -> true;
            default -> false;
        };
    }

    @Override
    public MetricValue value(BlockReport report) {
        return report.value(this);
    }
}
