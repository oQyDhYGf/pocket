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
    FALLING(
            "Falling block",
            "Physics",
            true,
            "Falls like sand when nothing holds it up. Scaffolding falls when too far from support, and pointed dripstone only when it hangs down."),
    COLLISION(
            "Has collision", "Geometry", true, "Has a collision shape, checked without an entity."),
    FULL_CUBE("Full cube", "Geometry", true, "Collision fills one complete block."),
    FULL_TOP(
            "Full top face",
            "Geometry",
            true,
            "Collision fills the block's entire top boundary face."),
    FULL_SIDE(
            "Full side face",
            "Geometry",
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
    FLAMMABLE(
            "Flammable",
            "Material",
            true,
            "Fire can spread to it or burn it away. Waterlogged states have zero fire odds. Lava can also start fires next to some blocks fire cannot burn, such as wooden doors."),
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
            "Geometry",
            false,
            "Outer collision span on X, in pixels. One block = 16 px; empty = 0."),
    HEIGHT("Height", "Geometry", false, "Outer collision span on Y, in pixels; may exceed 16 px."),
    DEPTH("Depth", "Geometry", false, "Outer collision span on Z, in pixels."),
    TOP_GAP(
            "Top gap",
            "Geometry",
            false,
            "Pixels from the top boundary to exposed upper collision surfaces, including cavities. Negative values extend outside the block."),
    BOTTOM_GAP(
            "Bottom gap",
            "Geometry",
            false,
            "Pixels from the bottom boundary to exposed lower collision surfaces, including cavities."),
    SIDE_GAP(
            "Side gap",
            "Geometry",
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
    public Unit unit() {
        return switch (this) {
            case WIDTH, HEIGHT, DEPTH, TOP_GAP, BOTTOM_GAP, SIDE_GAP -> Unit.PIXELS;
            default -> Unit.NONE;
        };
    }

    @Override
    public MetricValue value(BlockReport report) {
        return report.value(this);
    }
}
