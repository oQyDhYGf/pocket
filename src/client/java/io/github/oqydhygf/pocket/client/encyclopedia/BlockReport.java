package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.client.mixin.BlockMechanicsAccessor;
import io.github.oqydhygf.pocket.client.mixin.FireBlockAccessor;
import io.github.oqydhygf.pocket.client.mixin.FlowingFluidAccessor;
import io.github.oqydhygf.pocket.client.mixin.PistonStructureResolverAccessor;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Fallable;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SpeleothemBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Measurements of one registry state in a read-only, isolated block view. */
public final class BlockReport {
    private final BlockState state;
    private final EnumMap<BlockMetric, MetricValue> values = new EnumMap<>(BlockMetric.class);
    private final EnumMap<BlockMetric, String> notes = new EnumMap<>(BlockMetric.class);
    private CollisionGeometry geometry;
    private final EnumMap<Direction, Boolean> fullFaces = new EnumMap<>(Direction.class);

    // These predicates intentionally expose vanilla cactus and legacy motion flags.
    @SuppressWarnings("deprecation")
    BlockReport(
            BlockState state,
            BlockCodeInspector inspector,
            Map<VoxelShape, CollisionGeometry> shapes,
            VoxelShape preparedShape) {
        this.state = state;
        Block block = state.getBlock();
        BlockGetter view = new IsolatedBlockView(state);
        BlockCodeInspector.Handlers handlers = inspector.inspect(block.getClass());
        measure(BlockMetric.LIGHT, () -> MetricValue.number(state.getLightEmission()));
        measure(
                BlockMetric.PISTON_REACTION,
                () -> {
                    return choice(
                            BlockMetric.PISTON_REACTION, state.getPistonPushReaction().ordinal());
                });

        flag(
                BlockMetric.SPAWNABLE,
                () -> state.isValidSpawn(view, BlockPos.ZERO, EntityTypes.ZOMBIE));
        flag(BlockMetric.CONDUCTIVE, () -> state.isRedstoneConductor(view, BlockPos.ZERO));
        flag(BlockMetric.MOVABLE, () -> pistonMovable(state, view));
        flag(
                BlockMetric.STICKY,
                () ->
                        sticksTo(state, view, Blocks.SLIME_BLOCK)
                                || sticksTo(state, view, Blocks.HONEY_BLOCK));
        flag(
                BlockMetric.WATERLOGGABLE,
                () ->
                        state.hasProperty(BlockStateProperties.WATERLOGGED)
                                || block instanceof LiquidBlockContainer container
                                        && container.canPlaceLiquid(
                                                null, view, BlockPos.ZERO, state, Fluids.WATER));
        flag(
                BlockMetric.REDIRECTS_REDSTONE,
                () -> {
                    for (Direction direction : Direction.Plane.HORIZONTAL)
                        if (BlockMechanicsAccessor.pocket$connectsToWire(state, direction))
                            return true;
                    return false;
                });
        flag(BlockMetric.COMPARATOR, state::hasAnalogOutputSignal);
        flag(BlockMetric.BLOCK_UPDATER, () -> !handlers.neighbor().isEmpty());
        flag(BlockMetric.SHAPE_UPDATER, () -> !handlers.shape().isEmpty());
        notes.put(
                BlockMetric.BLOCK_UPDATER,
                handlers.neighbor().isEmpty()
                        ? UiText.text("Only the empty base handler.")
                        : handlers.neighbor());
        notes.put(
                BlockMetric.SHAPE_UPDATER,
                handlers.shape().isEmpty()
                        ? UiText.text("Only the empty base handler.")
                        : handlers.shape());
        // Each factor is read once, so the numbers and the movement note always agree.
        double[] sampled = new double[4];
        measure(
                BlockMetric.SPEED_FACTOR,
                () -> MetricValue.number(sampled[0] = round(block.getSpeedFactor())));
        measure(
                BlockMetric.JUMP_FACTOR,
                () -> MetricValue.number(sampled[1] = round(block.getJumpFactor())));
        measure(
                BlockMetric.FRICTION,
                () -> MetricValue.number(sampled[2] = round(block.getFriction())));
        measure(
                BlockMetric.BOUNCE,
                () -> MetricValue.number(sampled[3] = round(block.getBounceRestitution())));
        measure(
                BlockMetric.MOVEMENT,
                () -> {
                    for (BlockMetric factor :
                            List.of(
                                    BlockMetric.SPEED_FACTOR,
                                    BlockMetric.JUMP_FACTOR,
                                    BlockMetric.FRICTION,
                                    BlockMetric.BOUNCE))
                        if (!values.get(factor).available())
                            throw new IllegalStateException(notes.get(factor));
                    double speed = sampled[0];
                    double jump = sampled[1];
                    double friction = sampled[2];
                    double bounce = sampled[3];
                    boolean climbing = BlockMovement.climbable(state);
                    boolean soulSpeed = BlockMovement.soulSpeed(state);
                    // Its block entity lifts entities through water above it, out of sight of
                    // the contact analysis.
                    boolean launches = state.is(Blocks.POTENT_SULFUR);
                    boolean factors =
                            speed != 1
                                    || jump != 1
                                    || friction != round(0.6F)
                                    || bounce != 0
                                    || !state.getFluidState().isEmpty()
                                    || climbing
                                    || soulSpeed
                                    || launches;
                    notes.put(
                            BlockMetric.MOVEMENT,
                            UiText.format(
                                    "Speed %s; jump %s; friction %s; bounce %s%s%s%s%s%s",
                                    MetricValue.format(speed),
                                    MetricValue.format(jump),
                                    MetricValue.format(friction),
                                    MetricValue.format(bounce),
                                    !climbing
                                            ? ""
                                            : block instanceof TrapDoorBlock
                                                    ? UiText.text(
                                                            "; climbable above a ladder facing the same way")
                                                    : UiText.text("; Climbing"),
                                    soulSpeed ? UiText.text("; Soul Speed") : "",
                                    launches
                                            ? UiText.text(
                                                    "; launches entities up through water above")
                                            : "",
                                    handlers.changesMovement()
                                            ? UiText.text("; movement-changing contact handler")
                                            : "",
                                    !handlers.readable()
                                            ? UiText.text("; contact analysis incomplete")
                                            : ""));
                    return factors || handlers.changesMovement()
                            ? MetricValue.flag(true)
                            : handlers.readable()
                                    ? MetricValue.flag(false)
                                    : MetricValue.unavailable();
                });
        flag(BlockMetric.SUFFOCATES, () -> state.isSuffocating(view, BlockPos.ZERO));
        flag(
                BlockMetric.OBSTRUCTS_CACTUS,
                () ->
                        state.isSolid()
                                || (Minecraft.getInstance().level == null
                                        ? state.getFluidState().getType().isSame(Fluids.LAVA)
                                        : state.getFluidState().is(FluidTags.LAVA)));
        flag(BlockMetric.RANDOM_TICKABLE, state::isRandomlyTicking);
        flag(
                BlockMetric.FALLING,
                () ->
                        block instanceof Fallable
                                        && !(block instanceof SpeleothemBlock
                                                && state.getValue(SpeleothemBlock.TIP_DIRECTION)
                                                        == Direction.UP)
                                || block instanceof ScaffoldingBlock);
        try {
            VoxelShape shape =
                    preparedShape == null ? centeredCollision(state, view) : preparedShape;
            geometry = shapes.computeIfAbsent(shape, CollisionGeometry::from);
            values.put(BlockMetric.COLLISION, MetricValue.flag(!shape.isEmpty()));
            values.put(BlockMetric.FULL_CUBE, MetricValue.flag(Block.isShapeFullBlock(shape)));
            for (Direction direction : Direction.values())
                fullFaces.put(direction, Block.isFaceFull(shape, direction));
            values.put(BlockMetric.FULL_TOP, MetricValue.flag(fullFaces.get(Direction.UP)));
            values.put(
                    BlockMetric.FULL_SIDE,
                    MetricValue.flag(Direction.Plane.HORIZONTAL.stream().anyMatch(fullFaces::get)));
            values.put(BlockMetric.WIDTH, MetricValue.number(geometry.width()));
            values.put(BlockMetric.HEIGHT, MetricValue.number(geometry.height()));
            values.put(BlockMetric.DEPTH, MetricValue.number(geometry.depth()));
            values.put(BlockMetric.TOP_GAP, geometry.face(Direction.UP).value());
            values.put(BlockMetric.BOTTOM_GAP, geometry.face(Direction.DOWN).value());
            values.put(BlockMetric.SIDE_GAP, geometry.sideGaps());
        } catch (RuntimeException exception) {
            notes.put(
                    BlockMetric.COLLISION,
                    UiText.format(
                            "Collision query unavailable: %s",
                            exception.getClass().getSimpleName()));
        }
        measure(
                BlockMetric.TOP_SUPPORT,
                () -> choice(BlockMetric.TOP_SUPPORT, support(state, view, List.of(Direction.UP))));
        measure(
                BlockMetric.BOTTOM_SUPPORT,
                () ->
                        choice(
                                BlockMetric.BOTTOM_SUPPORT,
                                support(state, view, List.of(Direction.DOWN))));
        measure(
                BlockMetric.SIDE_SUPPORT,
                () ->
                        choice(
                                BlockMetric.SIDE_SUPPORT,
                                support(
                                        state,
                                        view,
                                        List.copyOf(
                                                Direction.Plane.HORIZONTAL.stream().toList()))));
        // Redstone dust's own survival rule: a sturdy top face, or a hopper.
        flag(
                BlockMetric.SUPPORTS_DUST,
                () ->
                        state.isFaceSturdy(view, BlockPos.ZERO, Direction.UP)
                                || state.is(Blocks.HOPPER));
        // Liquids ask the lava tag, which only a world has; outside one, read the fluid itself.
        flag(
                BlockMetric.PATHFINDABLE,
                () ->
                        Minecraft.getInstance().level == null && block instanceof LiquidBlock
                                ? !state.getFluidState().getType().isSame(Fluids.LAVA)
                                : state.isPathfindable(PathComputationType.LAND));
        flag(BlockMetric.IGNITED_BY_LAVA, state::ignitedByLava);
        flag(BlockMetric.HAS_ITEM, () -> block.asItem() != Items.AIR);
        flag(BlockMetric.OPAQUE, state::isSolidRender);
        measure(BlockMetric.OPACITY, () -> MetricValue.number(state.getLightDampening()));
        measure(
                BlockMetric.BLAST_RESISTANCE,
                () -> MetricValue.number(block.getExplosionResistance()));
        measure(
                BlockMetric.HARDNESS,
                () -> MetricValue.number(state.getDestroySpeed(view, BlockPos.ZERO)));
        flag(
                BlockMetric.FLAMMABLE,
                () ->
                        ((FireBlockAccessor) Blocks.FIRE).pocket$igniteOdds(state) > 0
                                || ((FireBlockAccessor) Blocks.FIRE).pocket$burnOdds(state) > 0);
        flag(
                BlockMetric.FLUSHED,
                () ->
                        !state.isAir()
                                && state.getFluidState().isEmpty()
                                && !(block instanceof LiquidBlockContainer)
                                && FlowingFluidAccessor.pocket$canHoldFluid(
                                        view, BlockPos.ZERO, state, Fluids.WATER)
                                && waterEnters(state.getCollisionShape(view, BlockPos.ZERO)));
        flag(BlockMetric.BLOCKS_MOTION, state::blocksMotion);
        flag(BlockMetric.EMITS_POWER, state::isSignalSource);
        flag(BlockMetric.BLOCK_ENTITY, state::hasBlockEntity);
        flag(BlockMetric.REPLACEABLE, state::canBeReplaced);
        measure(
                BlockMetric.IGNITE_ODDS,
                () ->
                        MetricValue.number(
                                ((FireBlockAccessor) Blocks.FIRE).pocket$igniteOdds(state)));
        measure(
                BlockMetric.BURN_ODDS,
                () -> MetricValue.number(((FireBlockAccessor) Blocks.FIRE).pocket$burnOdds(state)));
        measure(
                BlockMetric.INSTRUMENT,
                () -> choice(BlockMetric.INSTRUMENT, state.instrument().ordinal()));
        measure(
                BlockMetric.MAP_COLOR,
                () -> choice(BlockMetric.MAP_COLOR, state.getMapColor(view, BlockPos.ZERO).id));
        // Tools and immunities are tags, which only a joined world has.
        tagged(BlockMetric.TOOL, () -> choice(BlockMetric.TOOL, fastestTool(state, view)));
        tagged(BlockMetric.TIER, () -> choice(BlockMetric.TIER, toolTier(state)));
        tagged(
                BlockMetric.WITHER_IMMUNE,
                () -> MetricValue.flag(state.is(BlockTags.WITHER_IMMUNE)));
        tagged(
                BlockMetric.DRAGON_IMMUNE,
                () -> MetricValue.flag(state.is(BlockTags.DRAGON_IMMUNE)));
    }

    /** Pickaxe, axe, shovel, hoe and sword, each from wooden to netherite. */
    private static ItemStack[][] tools;

    private static ItemStack shears;

    private static ItemStack[][] tools() {
        if (tools == null) {
            Item[][] items = {
                {
                    Items.WOODEN_PICKAXE,
                    Items.STONE_PICKAXE,
                    Items.IRON_PICKAXE,
                    Items.DIAMOND_PICKAXE,
                    Items.NETHERITE_PICKAXE
                },
                {
                    Items.WOODEN_AXE,
                    Items.STONE_AXE,
                    Items.IRON_AXE,
                    Items.DIAMOND_AXE,
                    Items.NETHERITE_AXE
                },
                {
                    Items.WOODEN_SHOVEL,
                    Items.STONE_SHOVEL,
                    Items.IRON_SHOVEL,
                    Items.DIAMOND_SHOVEL,
                    Items.NETHERITE_SHOVEL
                },
                {
                    Items.WOODEN_HOE,
                    Items.STONE_HOE,
                    Items.IRON_HOE,
                    Items.DIAMOND_HOE,
                    Items.NETHERITE_HOE
                },
                {
                    Items.WOODEN_SWORD,
                    Items.STONE_SWORD,
                    Items.IRON_SWORD,
                    Items.DIAMOND_SWORD,
                    Items.NETHERITE_SWORD
                }
            };
            ItemStack[][] stacks = new ItemStack[items.length][];
            for (int type = 0; type < items.length; type++) {
                stacks[type] = new ItemStack[items[type].length];
                for (int tier = 0; tier < items[type].length; tier++)
                    stacks[type][tier] = new ItemStack(items[type][tier]);
            }
            shears = new ItemStack(Items.SHEARS);
            tools = stacks;
        }
        return tools;
    }

    /**
     * The tool kind that mines a state fastest, compared at the iron tier, as an index into {@link
     * BlockMetric#TOOL}'s options. Blocks that break instantly need no tool.
     */
    private static int fastestTool(BlockState state, BlockGetter view) {
        if (state.getDestroySpeed(view, BlockPos.ZERO) == 0) return 0;
        var stacks = tools();
        int best = 0;
        float bestSpeed = 1;
        for (int type = 0; type < stacks.length; type++) {
            float speed = stacks[type][2].getDestroySpeed(state);
            if (speed > bestSpeed) {
                best = type + 1;
                bestSpeed = speed;
            }
        }
        return shears.getDestroySpeed(state) > bestSpeed ? stacks.length + 1 : best;
    }

    /**
     * The lowest tier of any tool that makes a state drop items, as an index into {@link
     * BlockMetric#TIER}'s options: none when it drops without one, the last when none works.
     */
    private static int toolTier(BlockState state) {
        if (!state.requiresCorrectToolForDrops()) return 0;
        var stacks = tools();
        for (int tier = 0; tier < stacks[0].length; tier++)
            for (ItemStack[] type : stacks)
                if (type[tier].isCorrectToolForDrops(state)) return tier + 1;
        return stacks[0].length + 1;
    }

    /**
     * What every given face supports, as an index into the support options: Full, or Rim (vanilla's
     * rigid support) and Center combined.
     */
    private static int support(BlockState state, BlockGetter view, List<Direction> faces) {
        boolean full = true, rim = true, center = true;
        for (Direction face : faces) {
            full &= state.isFaceSturdy(view, BlockPos.ZERO, face, SupportType.FULL);
            rim &= state.isFaceSturdy(view, BlockPos.ZERO, face, SupportType.RIGID);
            center &= state.isFaceSturdy(view, BlockPos.ZERO, face, SupportType.CENTER);
        }
        if (full) return 4;
        return (rim ? 2 : 0) + (center ? 1 : 0);
    }

    private static MetricValue choice(BlockMetric metric, int index) {
        return new MetricValue(index, index, UiText.text(metric.options().get(index)));
    }

    /** A value read from tags; outside a world, it has none and says why. */
    private void tagged(BlockMetric metric, Supplier<MetricValue> reader) {
        if (Minecraft.getInstance().level == null) {
            values.put(metric, MetricValue.unavailable());
            notes.put(metric, UiText.text("Join a world to see this."));
        } else measure(metric, reader);
    }

    /** Floats such as 0.98F print as 0.98, not 0.9800000190734863. */
    private static double round(float value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    public BlockState state() {
        return state;
    }

    /** The block's tags, vanilla ones without their namespace; null outside a world. */
    public List<String> tags() {
        return EncyclopediaTags.names(BuiltInRegistries.BLOCK.wrapAsHolder(state.getBlock()));
    }

    public CollisionGeometry geometry() {
        return geometry;
    }

    public MetricValue value(BlockMetric metric) {
        return values.getOrDefault(metric, MetricValue.unavailable());
    }

    public String note(BlockMetric metric) {
        return notes.getOrDefault(metric, "");
    }

    public boolean fullFace(Direction direction) {
        return fullFaces.getOrDefault(direction, false);
    }

    private void flag(BlockMetric metric, Supplier<Boolean> reader) {
        measure(metric, () -> MetricValue.flag(reader.get()));
    }

    private void measure(BlockMetric metric, Supplier<MetricValue> reader) {
        try {
            values.put(metric, reader.get());
        } catch (RuntimeException exception) {
            values.put(metric, MetricValue.unavailable());
            notes.put(
                    metric,
                    UiText.format("Query unavailable: %s", exception.getClass().getSimpleName()));
        }
    }

    /**
     * The collision shape without the random offset some plants get from their position, such as
     * bamboo and pointed dripstone, so they measure as if centered.
     */
    static VoxelShape centeredCollision(BlockState state, BlockGetter view) {
        VoxelShape shape = state.getCollisionShape(view, BlockPos.ZERO);
        Vec3 offset = state.getOffset(BlockPos.ZERO);
        return offset.equals(Vec3.ZERO) ? shape : shape.move(offset.reverse());
    }

    /**
     * Whether water can flow in from a side or from above, as FlowingFluid.canPassThroughWall
     * decides for a fluid source, whose own collision is empty. A full cube keeps water out.
     */
    private static boolean waterEnters(VoxelShape shape) {
        if (shape == Shapes.block()) return false;
        for (Direction flow :
                List.of(
                        Direction.DOWN,
                        Direction.NORTH,
                        Direction.SOUTH,
                        Direction.WEST,
                        Direction.EAST))
            if (!Shapes.mergedFaceOccludes(Shapes.empty(), shape, flow)) return true;
        return false;
    }

    private static boolean sticksTo(BlockState state, BlockGetter view, Block adhesive) {
        // Side branches and blocks pulled behind an adhesive must be movable even when the
        // connection direction differs from the push direction. PUSH_ONLY states cannot follow.
        return !state.isAir()
                && pistonMovable(state, view)
                && state.getPistonPushReaction() != PushReaction.PUSH_ONLY
                && PistonStructureResolverAccessor.pocket$canStickToEachOther(
                        state, adhesive.defaultBlockState());
    }

    private static boolean pistonMovable(BlockState state, BlockGetter view) {
        return pistonPushable(state, view, false);
    }

    /** True when a piston is blocked, even if it is allowed to destroy the target. */
    public static boolean blocksPiston(BlockState state) {
        return !pistonPushable(state, new IsolatedBlockView(state), true);
    }

    /**
     * Pure portion of PistonBaseBlock.isPushable; intentionally independent of current
     * world/border. Allowing destruction must precede the block-entity check: shulker boxes break.
     */
    private static boolean pistonPushable(
            BlockState state, BlockGetter view, boolean allowDestroyable) {
        if (state.isAir()) return true;
        if (state.is(Blocks.OBSIDIAN)
                || state.is(Blocks.CRYING_OBSIDIAN)
                || state.is(Blocks.RESPAWN_ANCHOR)
                || state.is(Blocks.REINFORCED_DEEPSLATE)) return false;
        if (state.is(Blocks.PISTON) || state.is(Blocks.STICKY_PISTON)) {
            if (state.getValue(PistonBaseBlock.EXTENDED)) return false;
        } else {
            if (state.getDestroySpeed(view, BlockPos.ZERO) == -1) return false;
            switch (state.getPistonPushReaction()) {
                case BLOCK -> {
                    return false;
                }
                case DESTROY -> {
                    return allowDestroyable;
                }
                default -> {}
            }
        }
        return !state.hasBlockEntity();
    }

    record IsolatedBlockView(BlockState state) implements BlockGetter {
        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return pos.equals(BlockPos.ZERO) ? state : Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }
}
