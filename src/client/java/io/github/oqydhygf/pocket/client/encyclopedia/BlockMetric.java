package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;

/** The index schema also supplies the labels and explanations used by the screens. */
public enum BlockMetric {
    LIGHT("Light level", "Light", false, "Light emitted by this state, from 0 to 15."),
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
            "A piston can push this state without breaking it, away from world boundaries. Includes push-only states."),
    STICKY(
            "Sticky",
            "Physics",
            true,
            "Can follow slime or honey when moved by a piston. Excludes immovable, break-on-push, and push-only states. Slime and honey do not stick together."),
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
            "Prevents cactus survival beside it: this state is solid or contains lava."),
    RANDOM_TICKABLE(
            "Random tickable",
            "Updates",
            true,
            "This state receives random block ticks. Mature or inactive states may differ."),
    FALLING(
            "Falling block",
            "Physics",
            true,
            "Uses falling-block behavior; support still determines whether it falls."),
    COLLISION(
            "Has collision",
            "Geometry",
            true,
            "Has a nonempty collision shape with no entity context."),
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
            "At least one horizontal boundary face has full collision. Shape shows each direction."),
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
            "Can ignite or burn. Waterlogged states have zero fire odds."),
    FLUSHED(
            "Gets flushed",
            "Physics",
            true,
            "Can be occupied by flowing water, excluding liquid containers. Flow direction and neighboring faces still control access."),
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
            "Pixels from side boundaries to exposed collision surfaces. Shape shows each face and its open area.");

    private final String label;
    private final String group;
    private final boolean binary;
    private final String description;

    BlockMetric(String label, String group, boolean binary, String description) {
        this.label = label;
        this.group = group;
        this.binary = binary;
        this.description = description;
    }

    public String label() {
        return UiText.text(label);
    }

    public String group() {
        return group;
    }

    public boolean binary() {
        return binary;
    }

    public String description() {
        return UiText.text(description);
    }
}
