package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.mixin.ButtonBlockAccessor;
import io.github.oqydhygf.pocket.client.mixin.DetectorRailBlockAccessor;
import io.github.oqydhygf.pocket.client.mixin.PressurePlateBlockAccessor;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CalibratedSculkSensorBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.SculkCatalystBlockEntity;
import net.minecraft.world.level.block.entity.SculkSensorBlockEntity;
import net.minecraft.world.level.block.entity.SculkShriekerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEventListener;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Definitions supply a matcher and range; the menu and scanner need no changes for a new block. */
public final class BlockRangeRegistry {
    /**
     * {@code fill} is the color's face color; renderers draw it only when faces are on. A range
     * with {@code blocks} set holds the whole blocks within {@code radius} of the block at {@code
     * origin}, measured between block positions.
     */
    public record Range(
            String label,
            Vec3 origin,
            int color,
            int fill,
            AABB box,
            double radius,
            boolean blocks) {
        public static Range box(String label, Vec3 origin, Setting<Integer> color, AABB box) {
            return new Range(label, origin, color.get(), color.faceColor(), box, 0, false);
        }

        public static Range sphere(
                String label, Vec3 origin, Setting<Integer> color, double radius) {
            return new Range(label, origin, color.get(), color.faceColor(), null, radius, false);
        }

        public static Range blocks(
                String label, BlockPos center, Setting<Integer> color, int radius) {
            return new Range(
                    label,
                    Vec3.atCenterOf(center),
                    color.get(),
                    color.faceColor(),
                    null,
                    radius,
                    true);
        }
    }

    public record Definition(
            Setting<Boolean> enabled,
            Predicate<BlockEntity> matches,
            Function<BlockEntity, Range> range) {}

    public record StateDefinition(
            Setting<Boolean> enabled,
            Predicate<BlockState> matches,
            BiFunction<BlockPos, BlockState, Range> range) {}

    private final List<Definition> definitions = new ArrayList<>();
    private final List<StateDefinition> stateDefinitions = new ArrayList<>();
    private final PocketSettings settings;
    public final Setting<Boolean> hopperMinecarts;
    public final Setting<Integer> hopperColor;
    public final Setting<Integer> minecartSuctionColor;
    public final Setting<Integer> minecartPickupColor;

    public BlockRangeRegistry(PocketSettings settings) {
        this.settings = settings;
        hopperColor = color("hoppers", "Hopper color", 0xFF52DBAF);
        Setting<Integer> sensorColor = color("sculkSensors", "Regular sensor color", 0xFF62C7FF);
        Setting<Integer> calibratedSensorColor =
                color("calibratedSculkSensors", "Calibrated sensor color", 0xFFC18AFF);
        Setting<Integer> pressurePlateColor =
                color("pressurePlates", "Pressure plate color", 0xFFFFD36A);
        Setting<Integer> detectorRailColor =
                color("detectorRails", "Detector rail color", 0xFFFF985C);
        Setting<Integer> tripwireColor = color("tripwire", "Tripwire color", 0xFFFF8FA3);
        Setting<Integer> woodenButtonColor =
                color("woodenButtons", "Wooden button color", 0xFFE8B56B);
        Setting<Integer> shriekerColor =
                color("sculkShriekers", "Sculk shrieker color", 0xFFAF8FFF);
        Setting<Integer> catalystColor =
                color("sculkCatalysts", "Sculk catalyst color", 0xFF4CDAC6);
        minecartSuctionColor =
                color("hopperMinecarts.suction", "Minecart suction color", 0xFF52DBAF);
        minecartPickupColor = color("hopperMinecarts.pickup", "Minecart pickup color", 0xFF9EF5D6);
        register(
                        "hoppers",
                        "Hopper pickup range *",
                        "Item suction box above each hopper. Redstone and inventory space still control pickup.",
                        block -> block instanceof HopperBlockEntity,
                        block -> {
                            HopperBlockEntity hopper = (HopperBlockEntity) block;
                            return Range.box(
                                    "Hopper pickup",
                                    Vec3.atCenterOf(block.getBlockPos()),
                                    hopperColor,
                                    hopper.getSuckAabb()
                                            .move(
                                                    hopper.getLevelX() - 0.5,
                                                    hopper.getLevelY() - 0.5,
                                                    hopper.getLevelZ() - 0.5));
                        })
                .inSection("Blocks", 10)
                .withOption(hopperColor);
        Setting<Boolean> sensors =
                register(
                                "sculkSensors",
                                "Sculk sensor ranges",
                                "Vibration listener radii: normally 8 blocks, or 16 for calibrated sensors. Wool, calibration, event type, and state still control detection.",
                                block -> block instanceof SculkSensorBlockEntity,
                                block ->
                                        block instanceof CalibratedSculkSensorBlockEntity
                                                ? sensorRange(
                                                        (SculkSensorBlockEntity) block,
                                                        "Calibrated sensor",
                                                        calibratedSensorColor)
                                                : sensorRange(
                                                        (SculkSensorBlockEntity) block,
                                                        "Sculk sensor",
                                                        sensorColor))
                        .inSection("Blocks", 10)
                        .summarizedAs("Vibration listeners: regular 8, calibrated 16 blocks.")
                        .withOption(sensorColor)
                        .withOption(calibratedSensorColor);
        register(
                        "sculkShriekers",
                        "Sculk shrieker ranges",
                        "Vibration listener, normally 8 blocks. Event type, wool, and state affect detection; Warden spawning and Darkness use separate rules.",
                        block -> block instanceof SculkShriekerBlockEntity,
                        block ->
                                listenerRange(
                                        block,
                                        ((SculkShriekerBlockEntity) block).getListener(),
                                        "Sculk shrieker",
                                        shriekerColor))
                .summarizedAs("8-block vibration listener.")
                .withOption(shriekerColor);
        register(
                        "sculkCatalysts",
                        "Sculk catalyst ranges",
                        "Mob-death listener, normally 8 blocks. Experience and event rules control spreading; the outline shows the blocks in reach.",
                        block -> block instanceof SculkCatalystBlockEntity,
                        block ->
                                listenerRange(
                                        block,
                                        ((SculkCatalystBlockEntity) block).getListener(),
                                        "Sculk catalyst",
                                        catalystColor))
                .summarizedAs("8-block mob-death listener.")
                .withOption(catalystColor);
        registerBlocks(
                        "pressurePlates",
                        "Pressure plate search ranges *",
                        "Entity detection boxes for all plates, including weighted plates. Sensitivity and entity rules control activation.",
                        state -> state.getBlock() instanceof BasePressurePlateBlock,
                        (position, state) ->
                                Range.box(
                                        "Pressure plate search",
                                        Vec3.atCenterOf(position),
                                        pressurePlateColor,
                                        PressurePlateBlockAccessor.pocket$touchAabb()
                                                .move(position)))
                .inSection("Blocks", 10)
                .withOption(pressurePlateColor);
        registerBlocks(
                        "detectorRails",
                        "Detector rail search ranges *",
                        "Minecart detection boxes for detector rails, including slopes.",
                        state -> state.getBlock() instanceof DetectorRailBlock,
                        (position, state) ->
                                Range.box(
                                        "Detector rail search",
                                        Vec3.atCenterOf(position),
                                        detectorRailColor,
                                        ((DetectorRailBlockAccessor) state.getBlock())
                                                .pocket$searchBox(position)))
                .inSection("Blocks", 10)
                .withOption(detectorRailColor);
        registerBlocks(
                        "tripwire",
                        "Tripwire detection ranges *",
                        "Detection box for each string segment. Height depends on attachment; entity rules control activation.",
                        state -> state.getBlock() instanceof TripWireBlock,
                        (position, state) ->
                                shapeRange(position, state, "Tripwire detection", tripwireColor))
                .withOption(tripwireColor);
        registerBlocks(
                        "woodenButtons",
                        "Wooden button search ranges *",
                        "Arrow detection boxes for wooden buttons. Shape follows mounting face, orientation, and pressed state.",
                        state ->
                                state.getBlock() instanceof ButtonBlock button
                                        && ((ButtonBlockAccessor) button)
                                                .pocket$blockSetType()
                                                .canButtonBeActivatedByArrows(),
                        (position, state) ->
                                shapeRange(
                                        position, state, "Wooden button search", woodenButtonColor))
                .summarizedAs("Where an arrow presses the button.")
                .withOption(woodenButtonColor);
        hopperMinecarts =
                settings.toggle(
                                "blocks.hopperMinecarts",
                                "Ranges",
                                "Hopper minecart pickup ranges *",
                                "Suction box plus the minecart hitbox expanded 0.25 blocks on X/Z.",
                                false)
                        .inSection("Entities", 20)
                        .requires(settings.rangeOverlays)
                        .withOption(minecartSuctionColor)
                        .withOption(minecartPickupColor);
    }

    private Setting<Integer> color(String id, String label, int value) {
        Setting<Integer> color =
                settings.color(
                        "blocks." + id + ".color",
                        "Ranges",
                        label,
                        "Applies to the range and its label. Search padding uses half opacity.",
                        value);
        settings.faceOpacity(color);
        return color;
    }

    private static Range sensorRange(
            SculkSensorBlockEntity sensor, String name, Setting<Integer> color) {
        return listenerRange(sensor, sensor.getListener(), name, color);
    }

    /**
     * Vanilla measures a vibration from the block it happens in to the listener's block, so the
     * range is made of whole blocks rather than a smooth sphere.
     */
    private static Range listenerRange(
            BlockEntity block, GameEventListener listener, String name, Setting<Integer> color) {
        int radius = listener.getListenerRadius();
        return Range.blocks(
                UiText.format("%s (%s blocks)", UiText.text(name), radius),
                block.getBlockPos(),
                color,
                radius);
    }

    private static Range shapeRange(
            BlockPos position, BlockState state, String name, Setting<Integer> color) {
        // Tripwire and button outline shapes depend only on their block state, as in
        // vanilla's entity queries; no neighbor or collision shape is involved.
        return Range.box(
                name,
                Vec3.atCenterOf(position),
                color,
                state.getShape(EmptyBlockGetter.INSTANCE, position).bounds().move(position));
    }

    private Setting<Boolean> register(
            String id,
            String label,
            String description,
            Predicate<BlockEntity> matcher,
            Function<BlockEntity, Range> range) {
        Setting<Boolean> enabled =
                settings.toggle("blocks." + id, "Ranges", label, description, false)
                        .inSection("Blocks", 10)
                        .requires(settings.rangeOverlays);
        definitions.add(new Definition(enabled, matcher, range));
        return enabled;
    }

    public List<Definition> definitions() {
        return List.copyOf(definitions);
    }

    private Setting<Boolean> registerBlocks(
            String id,
            String label,
            String description,
            Predicate<BlockState> matcher,
            BiFunction<BlockPos, BlockState, Range> range) {
        Setting<Boolean> enabled =
                settings.toggle("blocks." + id, "Ranges", label, description, false)
                        .inSection("Blocks", 10)
                        .requires(settings.rangeOverlays);
        stateDefinitions.add(new StateDefinition(enabled, matcher, range));
        return enabled;
    }

    public List<StateDefinition> stateDefinitions() {
        return List.copyOf(stateDefinitions);
    }
}
