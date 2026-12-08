package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.sync.ServerData;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Mob queries, distance filters, and terrain searches have deliberately different geometry. */
public final class MobRangeRegistry {
    private static final String FOLLOW_VALUE =
            UiText.mark(
                    "Uses the server's follow range when available, otherwise the client-known value.");

    /** {@code fill} is the color's face color; renderers draw it only when faces are on. */
    public record Range(
            Vec3 origin,
            int color,
            int fill,
            List<AABB> boxes,
            double radius,
            boolean expandedSearch,
            String offsets,
            boolean blockAligned) {
        static Range box(Vec3 position, Setting<Integer> color, AABB box, boolean expandedSearch) {
            return new Range(
                    position,
                    color.get(),
                    color.faceColor(),
                    List.of(box),
                    0,
                    expandedSearch,
                    null,
                    false);
        }

        static Range blocks(Vec3 position, Setting<Integer> color, AABB box) {
            return new Range(
                    position, color.get(), color.faceColor(), List.of(box), 0, false, null, true);
        }

        static Range sphere(Vec3 position, Setting<Integer> color, double radius) {
            return new Range(
                    position,
                    color.get(),
                    color.faceColor(),
                    List.of(),
                    radius,
                    false,
                    null,
                    false);
        }
    }

    public record Definition(
            Setting<Boolean> enabled,
            Setting<Boolean> mobEnabled,
            Setting<Integer> color,
            Predicate<Entity> matches,
            BiFunction<Entity, Double, Range> range) {
        public boolean active() {
            return enabled.get() && mobEnabled.get();
        }
    }

    private final List<Definition> definitions = new ArrayList<>();
    private final Map<String, Setting<Integer>> colors = new HashMap<>();
    private final Map<String, Setting<Boolean>> mobToggles = new LinkedHashMap<>();
    private final PocketSettings settings;
    private final ServerData server;

    public MobRangeRegistry(PocketSettings settings) {
        this(settings, ServerData.INACTIVE);
    }

    public MobRangeRegistry(PocketSettings settings, ServerData server) {
        this.settings = settings;
        this.server = server;
        register(
                "breeze.nearby",
                "Breeze",
                10,
                "Nearby living entities *",
                UiText.message(
                        "%s %s",
                        UiText.message(
                                "Living-entity query: hitbox expanded by follow range on every axis, normally 24 blocks each way. Player sensing uses a sphere; target rules still apply."),
                        UiText.message(FOLLOW_VALUE)),
                UiText.message("Normally 24 blocks on each side of the hitbox."),
                0xFF67DDCF,
                entity -> entity instanceof Breeze,
                (entity, follow) ->
                        Range.box(
                                server.position(entity),
                                color("breeze.nearby"),
                                server.box(entity).inflate(follow),
                                true));
        register(
                "breeze.attack",
                "Breeze",
                10,
                "Attack initiation",
                "Starts a shot when a player or iron golem is less than 16 blocks away. A shot winding up can continue farther away.",
                "16-block sphere for starting a wind-charge shot.",
                0xFFFFB36B,
                entity -> entity instanceof Breeze,
                (entity, follow) ->
                        Range.sphere(server.position(entity), color("breeze.attack"), 16));
        follow("breeze.follow", "Breeze", 10, 24, 0xFF77B5FF, entity -> entity instanceof Breeze);

        register(
                "piglin.nearby",
                "Piglin",
                20,
                "Nearby living entities *",
                UiText.message(
                        "%s %s",
                        UiText.message(
                                "Living-entity query: hitbox expanded by follow range on every axis, normally 16 blocks each way. Player sensing uses a sphere."),
                        UiText.message(FOLLOW_VALUE)),
                UiText.message("Normally 16 blocks on each side of the hitbox."),
                0xFFEFA768,
                entity -> entity instanceof Piglin,
                (entity, follow) ->
                        Range.box(
                                server.position(entity),
                                color("piglin.nearby"),
                                server.box(entity).inflate(follow),
                                true));
        register(
                "piglin.items",
                "Piglin",
                20,
                "Nearest item sensor *",
                "Item query: hitbox expanded 32 blocks on X/Z and 16 on Y. Wanted, visible items must be less than 32 blocks away; pickup uses a separate box.",
                "Item query: 32 blocks on X/Z, 16 on Y.",
                0xFFF4D570,
                entity -> entity instanceof Piglin,
                (entity, follow) ->
                        Range.box(
                                server.position(entity),
                                color("piglin.items"),
                                server.box(entity).inflate(32, 16, 32),
                                true));
        register(
                "piglin.throw",
                "Piglin",
                20,
                "Item throw destination",
                "Fallback throw destinations: block offsets ±4 on X/Z, ±2 on Y (9×5×9 cells). Terrain and home restrictions can shift the final destination.",
                "Candidate blocks: ±4 on X/Z, ±2 on Y.",
                0xFFAFED89,
                entity -> entity instanceof Piglin,
                (entity, follow) ->
                        Range.blocks(
                                server.position(entity),
                                color("piglin.throw"),
                                blockCandidates(entity, 4, 2)));
        register(
                "piglin.repellent",
                "Piglin",
                20,
                "Repellent search",
                "Repellent block search: offsets ±8 on X/Z, ±4 on Y (17×9×17 cells).",
                "Candidate blocks: ±8 on X/Z, ±4 on Y.",
                0xFFB099F5,
                entity -> entity instanceof Piglin,
                (entity, follow) ->
                        Range.blocks(
                                server.position(entity),
                                color("piglin.repellent"),
                                blockCandidates(entity, 8, 4)));
        register(
                "piglin.social",
                "Piglin",
                20,
                "Idle look and social range",
                "Idle look and same-type interaction within 8 blocks of entities already sensed.",
                "8-block sphere for idle look and social behavior.",
                0xFF7ECEDF,
                entity -> entity instanceof Piglin,
                (entity, follow) ->
                        Range.sphere(server.position(entity), color("piglin.social"), 8));
        register(
                "piglin.pickup",
                "Piglin",
                20,
                "Actual item pickup *",
                "Pickup query: hitbox expanded 1 block on X/Z, none on Y. Item preferences, pickup delay, loot pickup, and mobGriefing still apply.",
                "Collection query: 1 block on X/Z, no extra Y.",
                0xFFFF89B4,
                entity -> entity instanceof Piglin,
                (entity, follow) ->
                        Range.box(
                                server.position(entity),
                                color("piglin.pickup"),
                                server.box(entity).inflate(1, 0, 1),
                                true));
        follow("piglin.follow", "Piglin", 20, 16, 0xFF76B2FF, entity -> entity instanceof Piglin);

        follow(
                "skeleton.follow",
                "Skeleton",
                30,
                16,
                0xFFE2E9FF,
                entity -> entity instanceof AbstractSkeleton);
        follow(
                "villager.follow",
                "Villager",
                40,
                16,
                0xFF8BDC88,
                entity -> entity instanceof Villager);

        register(
                "shulker.retaliation",
                "Shulker",
                50,
                "Nearby-shulker retaliation alert *",
                UiText.message(
                        "%s %s",
                        UiText.message(
                                "Alert query: unit cube starting at the shulker's position, expanded by follow range on X/Z (normally 16) and 10 blocks on Y. Ally/target rules still apply."),
                        UiText.message(FOLLOW_VALUE)),
                UiText.message("Alert query: follow range on X/Z, 10 on Y."),
                0xFFC099FA,
                entity -> entity instanceof Shulker,
                (entity, follow) ->
                        Range.box(
                                server.position(entity),
                                color("shulker.retaliation"),
                                AABB.unitCubeFromLowerCorner(server.position(entity))
                                        .inflate(follow, 10, follow),
                                true));
        register(
                "shulker.duplication",
                "Shulker",
                50,
                "Duplication density search *",
                "Duplication count: hitbox expanded 8 blocks on every axis. Preview uses the current hitbox; vanilla counts before teleporting. Other duplication rules still apply.",
                "Density query: 8 blocks on each side of the hitbox.",
                0xFFEF8ED6,
                entity -> entity instanceof Shulker,
                (entity, follow) ->
                        Range.box(
                                server.position(entity),
                                color("shulker.duplication"),
                                server.box(entity).inflate(8),
                                true));
        register(
                "shulker.attack",
                "Shulker",
                50,
                "Attack range",
                "Shoots at its current target less than 20 blocks away. Targeting rules and difficulty still apply.",
                "20-block sphere for attacking a current target.",
                0xFF8BCEFC,
                entity -> entity instanceof Shulker,
                (entity, follow) ->
                        Range.sphere(server.position(entity), color("shulker.attack"), 20));

        register(
                "zombie.reinforcements",
                "Zombie",
                60,
                "Reinforcement spawn candidates",
                "27 candidate regions: block offsets −40…−7, 0, or 7…40 on each axis. Requires Hard difficulty, a successful chance roll, valid spawn conditions, and no living player within 7 blocks. Zombified piglins normally have zero chance.",
                "27 candidate regions; each axis uses −40…−7, 0, or 7…40.",
                0xFF92DB74,
                entity -> entity instanceof Zombie,
                (entity, follow) ->
                        new Range(
                                server.position(entity),
                                color("zombie.reinforcements").get(),
                                color("zombie.reinforcements").faceColor(),
                                ReinforcementBounds.of(server.position(entity)),
                                0,
                                false,
                                "−40…−7 / 0 / 7…40",
                                true));
    }

    private void follow(
            String key, String group, int order, int base, int color, Predicate<Entity> matches) {
        UiText.Message tooltip =
                group.equals("Skeleton")
                        ? UiText.message(
                                "Sensing and target-distance limit; normally %s blocks. Other targeting rules still apply. Includes strays, bogged, parched, and wither skeletons. %s",
                                base, UiText.message(FOLLOW_VALUE))
                        : UiText.message(
                                "Sensing and target-distance limit; normally %s blocks. Other targeting rules still apply. %s",
                                base, UiText.message(FOLLOW_VALUE));
        register(
                key,
                group,
                order,
                "Follow range",
                tooltip,
                UiText.message("Normally %s blocks.", base),
                color,
                matches,
                (entity, follow) -> Range.sphere(server.position(entity), color(key), follow));
    }

    private void register(
            String key,
            String group,
            int order,
            String label,
            String tooltip,
            String summary,
            int defaultColor,
            Predicate<Entity> matches,
            BiFunction<Entity, Double, Range> range) {
        register(
                key,
                group,
                order,
                label,
                UiText.message(tooltip),
                UiText.message(summary),
                defaultColor,
                matches,
                range);
    }

    private void register(
            String key,
            String group,
            int order,
            String label,
            UiText.Message tooltip,
            UiText.Message summary,
            int defaultColor,
            Predicate<Entity> matches,
            BiFunction<Entity, Double, Range> range) {
        Setting<Boolean> mobEnabled =
                mobToggles.computeIfAbsent(
                        group,
                        ignored ->
                                settings.toggle(
                                                "ranges.entities."
                                                        + key.substring(0, key.indexOf('.'))
                                                        + ".enabled",
                                                "Ranges",
                                                "Render mob ranges",
                                                "",
                                                true)
                                        .labelledAs(
                                                UiText.message(
                                                        "Render %s ranges", UiText.message(group)))
                                        .inSection("Entities", 20)
                                        .inSubsection(group, order)
                                        .asSubsectionToggle()
                                        .requires(settings.rangeOverlays));
        Setting<Integer> color =
                settings.color(
                                "ranges.entities." + key + ".color",
                                "Ranges",
                                "Range color",
                                "Applies to range outlines and measurements. Face opacity is set here.",
                                defaultColor)
                        .labelledAs(
                                UiText.message(
                                        "%s %s color",
                                        UiText.message(group), UiText.message(label)));
        settings.faceOpacity(color);
        colors.put(key, color);
        Setting<Boolean> enabled =
                settings.toggle("ranges.entities." + key, "Ranges", label, "", false)
                        .describedAs(tooltip)
                        .inSection("Entities", 20)
                        .inSubsection(group, order)
                        .summarizedAs(summary)
                        .withOption(color)
                        .requires(mobEnabled);
        definitions.add(new Definition(enabled, mobEnabled, color, matches, range));
    }

    private Setting<Integer> color(String key) {
        return colors.get(key);
    }

    private AABB blockCandidates(Entity entity, int horizontal, int vertical) {
        var position = BlockPos.containing(server.position(entity));
        return new AABB(
                position.getX() - horizontal,
                position.getY() - vertical,
                position.getZ() - horizontal,
                position.getX() + horizontal + 1,
                position.getY() + vertical + 1,
                position.getZ() + horizontal + 1);
    }

    public List<Definition> definitions() {
        return List.copyOf(definitions);
    }

    public List<Setting<Boolean>> mobToggles() {
        return List.copyOf(mobToggles.values());
    }

    public boolean enabledFor(Entity entity) {
        return definitions.stream()
                .anyMatch(definition -> definition.active() && definition.matches().test(entity));
    }

    public List<Range> ranges(Entity entity, double follow) {
        return definitions.stream()
                .filter(definition -> definition.active() && definition.matches().test(entity))
                .map(definition -> definition.range().apply(entity, follow))
                .toList();
    }
}
