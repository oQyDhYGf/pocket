package io.github.oqydhygf.pocket.loot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceWithEnchantedBonusCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * What an entity drops when a player kills it, at each looting level.
 *
 * <p>The loot table is read in its data-pack form. Random parts the vanilla tables use (roll
 * counts, item counts, looting bonuses and chance conditions) are combined exactly; every other
 * condition and function runs against a real kill context and must give the same result for any
 * random seed. Tables that break those rules, such as some modded ones, are estimated from
 * simulated kills instead.
 */
public final class LootCalculator {
    private static final GameProfile KILLER =
            new GameProfile(UUID.fromString("6b1f3c55-9a7e-4f0c-bb0e-2d1c8e57a1d4"), "[Pocket]");

    /** Contexts each "non-random" condition and function must agree across. */
    private static final long[] SEEDS = {1, 0x5DEECE66DL, -7046029254386353131L};

    private static final int SAMPLES = 4000;
    private static final int MAX_BRANCHES = 4096;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_ROLLS = 64;

    /** Conditions checked one at a time; more than vanilla's busiest table (sheep, 17) uses. */
    private static final int MAX_CONDITIONS = 64;

    private LootCalculator() {}

    /** One item of a report while it is built: its odds and what it needs. */
    private static final class Row {
        final ItemStack stack;
        final List<SyncPayloads.LootOdds> odds;
        final List<List<SyncPayloads.LootCondition>> requirements = new ArrayList<>();

        Row(ItemStack stack, List<SyncPayloads.LootOdds> odds) {
            this.stack = stack;
            this.odds = odds;
        }

        SyncPayloads.LootDrop drop() {
            return new SyncPayloads.LootDrop(stack, odds, List.copyOf(requirements));
        }
    }

    /** Every item a kill can drop, in table order, at every looting level. */
    private record Kill(Map<Item, Row> rows, boolean estimated) {}

    /**
     * Runs on the server thread. The table runs once for an ordinary player kill, then once for
     * each condition in it with that condition's outcome flipped. Drops that vanish when a passing
     * condition fails need it; drops that appear when a failing one passes are listed with it, at
     * the odds they have when it holds.
     */
    public static SyncPayloads.LootReport report(
            ServerLevel level, Vec3 origin, EntityType<?> type) {
        LivingEntity probe = create(level, origin, type);
        if (probe == null || probe.getLootTable().isEmpty())
            return SyncPayloads.LootReport.none(type);
        var tables =
                new Tables(
                        level,
                        level.getServer()
                                .reloadableRegistries()
                                .getLootTable(probe.getLootTable().get()));
        FakePlayer killer = FakePlayer.get(level, KILLER);
        try {
            Kill base = kill(level, origin, type, tables, Map.of(), killer, true);
            if (base == null) return SyncPayloads.LootReport.none(type);
            if (!base.estimated()) addConditionalDrops(level, origin, type, tables, killer, base);
            return new SyncPayloads.LootReport(
                    type,
                    true,
                    base.estimated(),
                    base.rows().values().stream().map(Row::drop).toList());
        } finally {
            killer.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }
    }

    private static void addConditionalDrops(
            ServerLevel level,
            Vec3 origin,
            EntityType<?> type,
            Tables tables,
            FakePlayer killer,
            Kill base) {
        LivingEntity victim = create(level, origin, type);
        if (victim == null) return;
        var exact = new Exact(tables, params(level, victim, killer, origin, 0), Map.of());
        Conditions conditions;
        try {
            conditions = exact.conditions();
        } catch (Unsupported | CountDistribution.TooLarge unsupported) {
            return;
        }
        // How each condition turns out for an ordinary kill; unreadable ones are left out.
        var outcomes = new LinkedHashMap<JsonObject, Boolean>();
        for (JsonObject condition : conditions.found().values()) {
            try {
                outcomes.put(condition, exact.passes(condition));
            } catch (Unsupported | CountDistribution.TooLarge unsupported) {
                // Not worth a flip: its outcome cannot be read.
            }
        }
        var passing = new ArrayList<JsonObject>();
        // Rows that need a failing condition, by that condition: the way each needs it.
        var added = new LinkedHashMap<Item, Row>();
        var ways = new LinkedHashMap<JsonObject, Map<Item, List<SyncPayloads.LootCondition>>>();
        for (var entry : outcomes.entrySet()) {
            JsonObject condition = entry.getKey();
            boolean passes = entry.getValue();
            var forced = new HashMap<JsonObject, Boolean>();
            if (!passes) forced.putAll(shadows(conditions, outcomes, condition));
            forced.put(condition, !passes);
            Kill flipped = flipped(level, origin, type, tables, killer, forced);
            if (flipped == null) continue;
            var requirement = LootConditions.describe(condition);
            if (passes) {
                passing.add(condition);
                // A drop that vanishes without each of several conditions needs all of them.
                for (var row : base.rows().entrySet())
                    if (!flipped.rows().containsKey(row.getKey())) {
                        var requirements = row.getValue().requirements;
                        if (requirements.isEmpty()) requirements.add(new ArrayList<>());
                        for (var part : requirement)
                            if (!requirements.getFirst().contains(part))
                                requirements.getFirst().add(part);
                    }
                continue;
            }
            for (var row : flipped.rows().entrySet()) {
                if (base.rows().containsKey(row.getKey())) continue;
                var way = new ArrayList<>(requirement);
                added.computeIfAbsent(row.getKey(), ignored -> row.getValue())
                        .requirements
                        .add(way);
                ways.computeIfAbsent(condition, ignored -> new LinkedHashMap<>())
                        .put(row.getKey(), way);
            }
        }
        // A row that appears with one condition can still need those every kill passes, such as
        // a player kill for a baked potato: fail each of them alongside it.
        for (var appearing : ways.entrySet())
            for (JsonObject other : passing) {
                var forced = new HashMap<>(shadows(conditions, outcomes, appearing.getKey()));
                forced.put(appearing.getKey(), true);
                forced.put(other, false);
                Kill both = flipped(level, origin, type, tables, killer, forced);
                if (both == null) continue;
                for (var way : appearing.getValue().entrySet())
                    if (!both.rows().containsKey(way.getKey()))
                        for (var part : LootConditions.describe(other))
                            if (!way.getValue().contains(part)) way.getValue().add(part);
            }
        base.rows().putAll(added);
    }

    /**
     * The passing conditions of earlier alternatives, failed so that the alternative a condition
     * guards is the one picked when it passes: without this, an orange sheep's wool would never
     * show, as the white sheep's alternative comes first.
     */
    private static Map<JsonObject, Boolean> shadows(
            Conditions conditions, Map<JsonObject, Boolean> outcomes, JsonObject condition) {
        var shadows = new HashMap<JsonObject, Boolean>();
        for (JsonObject earlier :
                conditions.earlier().getOrDefault(condition.toString(), List.of()))
            if (Boolean.TRUE.equals(outcomes.get(earlier))) shadows.put(earlier, false);
        return shadows;
    }

    /** The exact kill with conditions forced to the given outcomes, or null if unreadable. */
    private static @Nullable Kill flipped(
            ServerLevel level,
            Vec3 origin,
            EntityType<?> type,
            Tables tables,
            FakePlayer killer,
            Map<JsonObject, Boolean> outcomes) {
        var forced = new HashMap<String, Boolean>();
        outcomes.forEach((condition, outcome) -> forced.put(condition.toString(), outcome));
        return kill(level, origin, type, tables, forced, killer, false);
    }

    private static @Nullable LivingEntity create(
            ServerLevel level, Vec3 origin, EntityType<?> type) {
        if (!type.isEnabled(level.enabledFeatures())) return null;
        // Peaceful refuses to create hostile mobs; this sample never joins the world.
        Entity entity = type.create(level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
        if (!(entity instanceof LivingEntity living)) return null;
        living.snapTo(origin);
        return living;
    }

    /**
     * The table at every looting level, with some conditions forced to an outcome (keyed by their
     * data-pack JSON). A table the exact calculation cannot read is simulated when {@code
     * sampleIfNeeded}, and otherwise gives null.
     */
    private static @Nullable Kill kill(
            ServerLevel level,
            Vec3 origin,
            EntityType<?> type,
            Tables tables,
            Map<String, Boolean> forced,
            FakePlayer killer,
            boolean sampleIfNeeded) {
        var levels = new ArrayList<Map<Item, Drop>>();
        boolean estimated = false;
        while (true) {
            levels.clear();
            try {
                for (int index = 0; index < SyncPayloads.LOOTING_LEVELS; index++) {
                    int looting = SyncPayloads.LOOTING[index];
                    LivingEntity victim = create(level, origin, type);
                    if (victim == null) return null;
                    // The killer's sword is read while the table runs, so each level runs now.
                    LootParams kill = params(level, victim, killer, origin, looting);
                    levels.add(
                            estimated
                                    ? sample(tables.table, kill, looting)
                                    : new Exact(tables, kill, forced).table());
                }
                return new Kill(rows(levels), estimated);
            } catch (Unsupported | CountDistribution.TooLarge unsupported) {
                if (estimated || !sampleIfNeeded) return null;
                estimated = true;
            }
        }
    }

    private static LootParams params(
            ServerLevel level, LivingEntity victim, FakePlayer killer, Vec3 origin, int looting) {
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        if (looting > 0)
            sword.enchant(
                    level.registryAccess()
                            .lookupOrThrow(Registries.ENCHANTMENT)
                            .getOrThrow(Enchantments.LOOTING),
                    looting);
        killer.setItemInHand(InteractionHand.MAIN_HAND, sword);
        killer.snapTo(origin);
        DamageSource source = level.damageSources().playerAttack(killer);
        return new LootParams.Builder(level)
                .withParameter(LootContextParams.THIS_ENTITY, victim)
                .withParameter(LootContextParams.ORIGIN, victim.position())
                .withParameter(LootContextParams.DAMAGE_SOURCE, source)
                .withOptionalParameter(LootContextParams.ATTACKING_ENTITY, source.getEntity())
                .withOptionalParameter(
                        LootContextParams.DIRECT_ATTACKING_ENTITY, source.getDirectEntity())
                .withParameter(LootContextParams.LAST_DAMAGE_PLAYER, killer)
                .withLuck(killer.getLuck())
                .create(LootContextParamSets.ENTITY);
    }

    /** Joins the levels by item, in the order items first appear; impossible items are left out. */
    private static Map<Item, Row> rows(List<Map<Item, Drop>> levels) {
        var stacks = new LinkedHashMap<Item, ItemStack>();
        for (var drops : levels)
            for (var drop : drops.entrySet())
                // Air and the like are no drop, and cannot be sent.
                if (!drop.getValue().stack().isEmpty())
                    stacks.putIfAbsent(drop.getKey(), drop.getValue().stack());
        var rows = new LinkedHashMap<Item, Row>();
        for (var entry : stacks.entrySet()) {
            var odds = new ArrayList<SyncPayloads.LootOdds>();
            boolean possible = false;
            for (var drops : levels) {
                Drop drop = drops.get(entry.getKey());
                CountDistribution count =
                        drop == null ? CountDistribution.none() : drop.count().nonNegative();
                // Sums of thirds and the like must not turn a certain drop into 99.99…%.
                double chance = count.chance() > 1 - 1e-9 ? 1 : count.chance();
                possible |= chance > 0;
                odds.add(
                        new SyncPayloads.LootOdds(
                                (float) chance, (float) count.average(), count.min(), count.max()));
            }
            if (possible) rows.put(entry.getKey(), new Row(entry.getValue(), List.copyOf(odds)));
        }
        return rows;
    }

    private static Map<Item, Drop> sample(LootTable table, LootParams params, int looting) {
        var histograms = new LinkedHashMap<Item, Map<Integer, Integer>>();
        var stacks = new HashMap<Item, ItemStack>();
        for (int i = 0; i < SAMPLES; i++) {
            var totals = new HashMap<Item, Integer>();
            table.getRandomItems(
                    params,
                    // Never 0, which would draw from the level's own random sequence instead.
                    (i + 1L) * 0x9E3779B97F4A7C15L + looting,
                    stack -> {
                        totals.merge(stack.getItem(), stack.getCount(), Integer::sum);
                        stacks.putIfAbsent(stack.getItem(), stack.copyWithCount(1));
                    });
            totals.forEach(
                    (item, count) ->
                            histograms
                                    .computeIfAbsent(item, ignored -> new HashMap<>())
                                    .merge(
                                            Math.min(count, CountDistribution.MAX_COUNT),
                                            1,
                                            Integer::sum));
        }
        var drops = new LinkedHashMap<Item, Drop>();
        histograms.forEach(
                (item, histogram) -> {
                    var mixture = new CountDistribution.Mixture();
                    histogram.forEach(
                            (count, runs) ->
                                    mixture.add(
                                            CountDistribution.point(count),
                                            runs / (double) SAMPLES));
                    drops.put(item, new Drop(stacks.get(item), mixture.result()));
                });
        return drops;
    }

    /** An item a table part can drop, and how many. */
    private record Drop(ItemStack stack, CountDistribution count) {}

    /** One way entry conditions can turn out, with the entries it offers the pool. */
    private record Branch(double chance, boolean expanded, List<Leaf> leaves) {}

    /** A single entry a pool can pick; {@code item} is set for one item of an expanded tag. */
    private record Leaf(JsonObject json, @Nullable Holder<Item> item, int weight, int quality) {}

    /** Thrown when a table needs something the exact calculation does not model. */
    private static final class Unsupported extends RuntimeException {
        Unsupported(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * A report's loot tables in data-pack form, encoded once and shared by its many kills, with
     * what decoding their parts gave. Decoded parts are keyed by the identity of their JSON.
     */
    private static final class Tables {
        final ServerLevel level;
        final LootTable table;
        final RegistryOps<JsonElement> ops;
        final Map<ResourceKey<LootTable>, JsonObject> nested = new HashMap<>();
        final Map<JsonElement, Object> decoded = new IdentityHashMap<>();
        final Map<JsonObject, JsonObject> unconditional = new IdentityHashMap<>();
        private @Nullable JsonObject root;

        Tables(ServerLevel level, LootTable table) {
            this.level = level;
            this.table = table;
            this.ops = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
        }

        JsonObject root() {
            if (root == null) root = encode(table);
            return root;
        }

        JsonObject nested(String id) {
            var key = ResourceKey.create(Registries.LOOT_TABLE, Identifier.parse(id));
            JsonObject json = nested.get(key);
            if (json == null) {
                json = encode(level.getServer().reloadableRegistries().getLootTable(key));
                nested.put(key, json);
            }
            return json;
        }

        private JsonObject encode(LootTable table) {
            return LootTable.DIRECT_CODEC
                    .encodeStart(ops, table)
                    .getOrThrow(Unsupported::new)
                    .getAsJsonObject();
        }
    }

    /**
     * The single conditions a table can test, in table order and once each, keyed by their JSON;
     * and for each, those of the alternatives before the one it is in.
     */
    private record Conditions(
            Map<String, JsonObject> found, Map<String, List<JsonObject>> earlier) {
        Conditions() {
            this(new LinkedHashMap<>(), new HashMap<>());
        }

        void add(JsonObject condition, List<JsonObject> before) {
            String key = condition.toString();
            if (found.size() < MAX_CONDITIONS) found.putIfAbsent(key, condition);
            if (!found.containsKey(key) || before.isEmpty()) return;
            var list = earlier.computeIfAbsent(key, ignored -> new ArrayList<>());
            for (JsonObject other : before) if (!list.contains(other)) list.add(other);
        }
    }

    /** The exact calculation for one kill. */
    private static final class Exact {
        private final Tables tables;
        private final LootContext[] contexts;
        private final float luck;

        /** Outcomes for conditions, keyed by their JSON, that replace testing them. */
        private final Map<String, Boolean> forced;

        Exact(Tables tables, LootParams params, Map<String, Boolean> forced) {
            this.tables = tables;
            this.forced = forced;
            this.contexts = new LootContext[SEEDS.length];
            for (int i = 0; i < SEEDS.length; i++)
                contexts[i] =
                        new LootContext.Builder(params)
                                .withOptionalRandomSeed(SEEDS[i])
                                .create(Optional.empty());
            this.luck = params.getLuck();
        }

        Map<Item, Drop> table() {
            return table(tables.root(), List.of(), 0);
        }

        /**
         * The single conditions the table can test: the parts of any_of, all_of and inverted,
         * including those of nested tables. Random chances are left out, as the odds already cover
         * them.
         */
        Conditions conditions() {
            var conditions = new Conditions();
            collect(tables.root(), conditions, List.of(), 0);
            return conditions;
        }

        private void collect(
                JsonElement json, Conditions found, List<JsonObject> before, int depth) {
            if (depth > MAX_DEPTH) return;
            if (json.isJsonArray()) {
                for (JsonElement element : json.getAsJsonArray())
                    collect(element, found, before, depth);
                return;
            }
            if (!json.isJsonObject()) return;
            JsonObject object = json.getAsJsonObject();
            JsonElement type = object.get("condition");
            if (type != null && type.isJsonPrimitive()) {
                switch (type.getAsString()) {
                    case "minecraft:any_of", "minecraft:all_of" -> {
                        if (object.has("terms")) collect(object.get("terms"), found, before, depth);
                    }
                    case "minecraft:inverted" -> {
                        if (object.has("term")) collect(object.get("term"), found, before, depth);
                    }
                    case "minecraft:random_chance",
                            "minecraft:random_chance_with_enchanted_bonus" -> {}
                    default -> found.add(object, before);
                }
                return;
            }
            String entryType = stringOrNull(object.get("type"));
            JsonElement value = object.get("value");
            if ("minecraft:loot_table".equals(entryType)
                    && value != null
                    && value.isJsonPrimitive())
                collect(tables.nested(value.getAsString()), found, before, depth + 1);
            if ("minecraft:alternatives".equals(entryType)
                    && object.get("children") instanceof JsonArray children) {
                // Each child is reached only when the ones before it do not expand.
                var earlier = new ArrayList<>(before);
                for (JsonElement child : children) {
                    collect(child, found, earlier, depth);
                    if (child.isJsonObject()) guards(child.getAsJsonObject(), earlier);
                }
                for (var entry : object.entrySet())
                    if (!entry.getKey().equals("children"))
                        collect(entry.getValue(), found, before, depth);
                return;
            }
            for (var entry : object.entrySet()) collect(entry.getValue(), found, before, depth);
        }

        /** Adds the conditions that decide whether an entry expands, its children's included. */
        private void guards(JsonObject entry, List<JsonObject> into) {
            var own = new Conditions();
            if (entry.has("conditions")) collect(entry.get("conditions"), own, List.of(), 0);
            for (JsonObject condition : own.found().values())
                if (!into.contains(condition)) into.add(condition);
            if (entry.get("children") instanceof JsonArray children)
                for (JsonElement child : children)
                    if (child.isJsonObject()) guards(child.getAsJsonObject(), into);
        }

        private static @Nullable String stringOrNull(@Nullable JsonElement json) {
            return json != null && json.isJsonPrimitive() ? json.getAsString() : null;
        }

        /** Whether a non-random condition holds for this kill. */
        boolean passes(JsonObject condition) {
            return condition(condition) >= 1;
        }

        /** Pools run independently, so their counts add. */
        private Map<Item, Drop> table(JsonObject table, List<JsonObject> after, int depth) {
            if (depth > MAX_DEPTH) throw new Unsupported("Nested too deeply");
            List<JsonObject> functions = concat(objects(table, "functions"), after);
            Map<Item, Drop> total = new LinkedHashMap<>();
            for (JsonObject pool : objects(table, "pools"))
                pool(pool, functions, depth)
                        .forEach(
                                (item, drop) ->
                                        total.merge(
                                                item,
                                                drop,
                                                (a, b) ->
                                                        new Drop(
                                                                a.stack(),
                                                                a.count().plus(b.count()))));
            return total;
        }

        private Map<Item, Drop> pool(JsonObject pool, List<JsonObject> after, int depth) {
            double chance = all(pool.get("conditions"));
            if (chance <= 0) return Map.of();
            CountDistribution rolls = whole(pool.get("rolls"));
            // Bonus rolls scale with luck, which is zero for most kills.
            if (luck != 0 && pool.has("bonus_rolls"))
                rolls =
                        rolls.plus(
                                CountDistribution.point(
                                        (int) Math.floor(number(pool.get("bonus_rolls")) * luck)));
            rolls = rolls.nonNegative();
            if (rolls.max() > MAX_ROLLS) throw new Unsupported("Too many rolls");
            Map<Item, Drop> once =
                    roll(
                            objects(pool, "entries"),
                            concat(objects(pool, "functions"), after),
                            depth);
            var result = new LinkedHashMap<Item, Drop>();
            for (var drop : once.entrySet())
                result.put(
                        drop.getKey(),
                        new Drop(
                                drop.getValue().stack(),
                                drop.getValue()
                                        .count()
                                        .repeated(rolls)
                                        .mixedWith(chance, CountDistribution.none())));
            return result;
        }

        /** One roll: every entry expands, then one offered entry is picked by weight. */
        private Map<Item, Drop> roll(
                List<JsonObject> entries, List<JsonObject> functions, int depth) {
            List<Branch> branches = List.of(new Branch(1, true, List.of()));
            for (JsonObject entry : entries) branches = product(branches, expand(entry), true);
            var mixtures = new LinkedHashMap<Item, CountDistribution.Mixture>();
            var stacks = new HashMap<Item, ItemStack>();
            var leaves = new IdentityHashMap<Leaf, Map<Item, Drop>>();
            for (Branch branch : branches) {
                var offered = new ArrayList<Leaf>();
                int total = 0;
                for (Leaf leaf : branch.leaves()) {
                    int weight = weight(leaf);
                    if (weight <= 0) continue;
                    offered.add(leaf);
                    total += weight;
                }
                if (offered.isEmpty() || total == 0) continue;
                for (Leaf leaf : offered) {
                    // A single offered entry is always picked, whatever its weight.
                    double share = offered.size() == 1 ? 1 : weight(leaf) / (double) total;
                    var drops = leaves.computeIfAbsent(leaf, key -> leaf(key, functions, depth));
                    for (var drop : drops.entrySet()) {
                        mixtures.computeIfAbsent(
                                        drop.getKey(), ignored -> new CountDistribution.Mixture())
                                .add(drop.getValue().count(), branch.chance() * share);
                        stacks.putIfAbsent(drop.getKey(), drop.getValue().stack());
                    }
                }
            }
            var result = new LinkedHashMap<Item, Drop>();
            mixtures.forEach(
                    (item, mixture) ->
                            result.put(item, new Drop(stacks.get(item), mixture.result())));
            return result;
        }

        private int weight(Leaf leaf) {
            return Math.max((int) Math.floor(leaf.weight() + leaf.quality() * luck), 0);
        }

        private List<Branch> expand(JsonObject entry) {
            String type = string(entry, "type");
            double chance = all(entry.get("conditions"));
            List<Branch> passed =
                    switch (type) {
                        case "minecraft:alternatives" ->
                                alternatives(objects(entry, "children"), 0);
                        case "minecraft:sequence" -> sequence(objects(entry, "children"), 0);
                        case "minecraft:group" -> {
                            List<Branch> all = List.of(new Branch(1, true, List.of()));
                            for (JsonObject child : objects(entry, "children"))
                                all = product(all, expand(child), true);
                            yield all;
                        }
                        case "minecraft:item", "minecraft:loot_table", "minecraft:empty" ->
                                List.of(new Branch(1, true, List.of(leaf(entry, null))));
                        case "minecraft:tag" -> {
                            if (!bool(entry, "expand"))
                                yield List.of(new Branch(1, true, List.of(leaf(entry, null))));
                            var items = new ArrayList<Leaf>();
                            for (Holder<Item> item : tag(string(entry, "name")))
                                items.add(leaf(entry, item));
                            yield List.of(new Branch(1, true, List.copyOf(items)));
                        }
                        default -> throw new Unsupported("Entry type " + type);
                    };
            var result = new ArrayList<Branch>();
            if (chance > 0)
                for (Branch branch : passed)
                    result.add(
                            new Branch(
                                    branch.chance() * chance, branch.expanded(), branch.leaves()));
            if (chance < 1) result.add(new Branch(1 - chance, false, List.of()));
            return result;
        }

        /** The first child that expands supplies the entries. */
        private List<Branch> alternatives(List<JsonObject> children, int index) {
            if (index == children.size()) return List.of(new Branch(1, false, List.of()));
            var result = new ArrayList<Branch>();
            for (Branch branch : expand(children.get(index))) {
                if (branch.expanded()) result.add(branch);
                else
                    for (Branch rest : alternatives(children, index + 1))
                        result.add(joined(branch, rest, rest.expanded()));
            }
            return checked(result);
        }

        /** Children expand in order until one does not. */
        private List<Branch> sequence(List<JsonObject> children, int index) {
            if (index == children.size()) return List.of(new Branch(1, true, List.of()));
            var result = new ArrayList<Branch>();
            for (Branch branch : expand(children.get(index))) {
                if (!branch.expanded()) result.add(branch);
                else
                    for (Branch rest : sequence(children, index + 1))
                        result.add(joined(branch, rest, rest.expanded()));
            }
            return checked(result);
        }

        private static List<Branch> product(
                List<Branch> first, List<Branch> second, boolean expanded) {
            var result = new ArrayList<Branch>();
            for (Branch a : first) for (Branch b : second) result.add(joined(a, b, expanded));
            return checked(result);
        }

        private static Branch joined(Branch a, Branch b, boolean expanded) {
            var leaves = new ArrayList<Leaf>(a.leaves());
            leaves.addAll(b.leaves());
            return new Branch(a.chance() * b.chance(), expanded, List.copyOf(leaves));
        }

        private static List<Branch> checked(List<Branch> branches) {
            if (branches.size() > MAX_BRANCHES) throw new Unsupported("Too many branches");
            return branches;
        }

        private static Leaf leaf(JsonObject entry, @Nullable Holder<Item> item) {
            return new Leaf(entry, item, integer(entry, "weight", 1), integer(entry, "quality", 0));
        }

        private Map<Item, Drop> leaf(Leaf leaf, List<JsonObject> after, int depth) {
            JsonObject entry = leaf.json();
            List<JsonObject> functions = concat(objects(entry, "functions"), after);
            if (leaf.item() != null) return single(new ItemStack(leaf.item()), functions);
            return switch (string(entry, "type")) {
                case "minecraft:item" ->
                        single(new ItemStack(item(string(entry, "name"))), functions);
                case "minecraft:tag" -> {
                    var drops = new LinkedHashMap<Item, Drop>();
                    for (Holder<Item> item : tag(string(entry, "name")))
                        single(new ItemStack(item), functions)
                                .forEach(
                                        (key, drop) ->
                                                drops.merge(
                                                        key,
                                                        drop,
                                                        (a, b) ->
                                                                new Drop(
                                                                        a.stack(),
                                                                        a.count()
                                                                                .plus(b.count()))));
                    yield drops;
                }
                case "minecraft:loot_table" -> {
                    JsonElement value = entry.get("value");
                    yield table(
                            value != null && value.isJsonObject()
                                    ? value.getAsJsonObject()
                                    : tables.nested(string(entry, "value")),
                            functions,
                            depth + 1);
                }
                case "minecraft:empty" -> Map.of();
                default -> throw new Unsupported("Entry type " + string(entry, "type"));
            };
        }

        /** One stack of one item through its functions: counts modeled, the rest applied. */
        private Map<Item, Drop> single(ItemStack stack, List<JsonObject> functions) {
            CountDistribution count = CountDistribution.point(1);
            for (JsonObject function : functions) {
                String type = string(function, "function");
                switch (type) {
                    case "minecraft:set_count" -> {
                        CountDistribution value = whole(function.get("count"));
                        CountDistribution set =
                                (bool(function, "add") ? count.plus(value) : value).nonNegative();
                        count = set.mixedWith(all(function.get("conditions")), count);
                    }
                    case "minecraft:enchanted_count_increase" -> {
                        int enchantmentLevel =
                                enchantmentLevel(enchantment(string(function, "enchantment")));
                        if (enchantmentLevel == 0) continue;
                        CountDistribution grown =
                                count.plus(scaled(function.get("count"), enchantmentLevel))
                                        .nonNegative();
                        int limit = integer(function, "limit", 0);
                        if (limit > 0) grown = grown.clamped(0, limit);
                        count = grown.mixedWith(all(function.get("conditions")), count);
                    }
                    case "minecraft:limit_count" -> {
                        JsonElement limit = function.get("limit");
                        int min = Integer.MIN_VALUE, max = Integer.MAX_VALUE;
                        if (limit != null && limit.isJsonPrimitive())
                            min = max = Math.round(number(limit));
                        else if (limit != null) {
                            JsonObject range = limit.getAsJsonObject();
                            if (range.has("min")) min = Math.round(number(range.get("min")));
                            if (range.has("max")) max = Math.round(number(range.get("max")));
                        }
                        count =
                                count.clamped(min, max)
                                        .nonNegative()
                                        .mixedWith(all(function.get("conditions")), count);
                    }
                    default -> {
                        // Conditions are read here, so forced outcomes reach functions too.
                        double chance = all(function.get("conditions"));
                        if (chance <= 0) continue;
                        if (chance < 1)
                            throw new Unsupported("Function applied by chance: " + function);
                        stack = apply(unconditional(function), stack);
                    }
                }
            }
            var drops = new LinkedHashMap<Item, Drop>();
            drops.put(stack.getItem(), new Drop(stack, count));
            return drops;
        }

        /** The function without its conditions, once they are known to pass. */
        private JsonObject unconditional(JsonObject function) {
            if (!function.has("conditions")) return function;
            return tables.unconditional.computeIfAbsent(
                    function,
                    key -> {
                        JsonObject copy = key.deepCopy();
                        copy.remove("conditions");
                        return copy;
                    });
        }

        /**
         * Applies a function that should not depend on chance. Random components alone (such as an
         * ominous bottle's level) only lose their exact value; a random item or count is beyond the
         * exact calculation.
         */
        private ItemStack apply(JsonObject json, ItemStack stack) {
            LootItemFunction function = decode(json, LootItemFunctions.ROOT_CODEC);
            ItemStack first = null;
            boolean same = true;
            for (LootContext context : contexts) {
                ItemStack result = function.apply(stack.copy(), context);
                if (result.isEmpty() || result.getCount() != stack.getCount())
                    throw new Unsupported("Function changes the count: " + json);
                if (first == null) first = result;
                else if (result.getItem() != first.getItem())
                    throw new Unsupported("Function picks a random item: " + json);
                else same &= ItemStack.isSameItemSameComponents(first, result);
            }
            return same ? first : new ItemStack(first.getItem());
        }

        /** The chance that every condition in a list (or one condition) passes. */
        private double all(@Nullable JsonElement conditions) {
            if (conditions == null) return 1;
            if (!conditions.isJsonArray()) return condition(conditions);
            double chance = 1;
            for (JsonElement condition : conditions.getAsJsonArray())
                chance *= condition(condition);
            return chance;
        }

        private double condition(JsonElement json) {
            if (json.isJsonArray()) return all(json);
            JsonObject condition = json.getAsJsonObject();
            return switch (string(condition, "condition")) {
                case "minecraft:inverted" -> 1 - condition(condition.get("term"));
                case "minecraft:all_of" -> all(condition.get("terms"));
                case "minecraft:any_of" -> {
                    double none = 1;
                    for (JsonElement term : condition.getAsJsonArray("terms"))
                        none *= 1 - condition(term);
                    yield 1 - none;
                }
                case "minecraft:random_chance" -> {
                    if (!(decode(condition, LootItemCondition.DIRECT_CODEC)
                                    instanceof LootItemRandomChanceCondition random)
                            || !(random.chance() instanceof ConstantValue constant))
                        throw new Unsupported("Random chance " + condition);
                    yield Math.clamp(constant.value(), 0, 1);
                }
                case "minecraft:random_chance_with_enchanted_bonus" -> {
                    if (!(decode(condition, LootItemCondition.DIRECT_CODEC)
                            instanceof LootItemRandomChanceWithEnchantedBonusCondition random))
                        throw new Unsupported("Random chance " + condition);
                    int enchantmentLevel = enchantmentLevel(random.enchantment());
                    yield Math.clamp(
                            enchantmentLevel > 0
                                    ? random.enchantedChance().calculate(enchantmentLevel)
                                    : random.unenchantedChance(),
                            0,
                            1);
                }
                default -> {
                    Boolean outcome = forced.get(condition.toString());
                    if (outcome != null) yield outcome ? 1 : 0;
                    LootItemCondition test = decode(condition, LootItemCondition.DIRECT_CODEC);
                    boolean passes = test.test(contexts[0]);
                    for (int i = 1; i < contexts.length; i++)
                        if (test.test(contexts[i]) != passes)
                            throw new Unsupported("Random condition " + condition);
                    yield passes ? 1 : 0;
                }
            };
        }

        private int enchantmentLevel(Holder<Enchantment> enchantment) {
            return contexts[0].getOptionalParameter(LootContextParams.ATTACKING_ENTITY)
                            instanceof LivingEntity attacker
                    ? EnchantmentHelper.getEnchantmentLevel(enchantment, attacker)
                    : 0;
        }

        /** A provider read as a whole number, as {@code NumberProvider.getInt} does. */
        private CountDistribution whole(@Nullable JsonElement provider) {
            if (provider == null) throw new Unsupported("Missing number");
            if (provider.isJsonPrimitive())
                return CountDistribution.point(Math.round(number(provider)));
            JsonObject object = provider.getAsJsonObject();
            return switch (string(object, "type")) {
                case "minecraft:constant" -> CountDistribution.point(Math.round(number(provider)));
                case "minecraft:uniform" ->
                        CountDistribution.uniform(
                                Math.round(number(object.get("min"))),
                                Math.round(number(object.get("max"))));
                case "minecraft:binomial" ->
                        CountDistribution.binomial(
                                Math.round(number(object.get("n"))), number(object.get("p")));
                default -> throw new Unsupported("Number provider " + provider);
            };
        }

        /** {@code Math.round(scale * provider.getFloat())}. */
        private CountDistribution scaled(@Nullable JsonElement provider, int scale) {
            if (provider == null) throw new Unsupported("Missing number");
            if (provider.isJsonPrimitive())
                return CountDistribution.point(Math.round(scale * number(provider)));
            JsonObject object = provider.getAsJsonObject();
            return switch (string(object, "type")) {
                case "minecraft:constant" ->
                        CountDistribution.point(Math.round(scale * number(provider)));
                case "minecraft:uniform" ->
                        CountDistribution.roundedScaledUniform(
                                scale, number(object.get("min")), number(object.get("max")));
                case "minecraft:binomial" -> whole(provider).scaled(scale);
                default -> throw new Unsupported("Number provider " + provider);
            };
        }

        /** A constant number: a bare value or a constant provider. */
        private static float number(@Nullable JsonElement json) {
            if (json != null && json.isJsonPrimitive() && json.getAsJsonPrimitive().isNumber())
                return json.getAsFloat();
            if (json != null
                    && json.isJsonObject()
                    && "minecraft:constant".equals(string(json.getAsJsonObject(), "type")))
                return number(json.getAsJsonObject().get("value"));
            throw new Unsupported("Not a constant: " + json);
        }

        @SuppressWarnings("unchecked")
        private <T> T decode(JsonElement json, Codec<T> codec) {
            return (T)
                    tables.decoded.computeIfAbsent(
                            json, key -> codec.parse(tables.ops, key).getOrThrow(Unsupported::new));
        }

        private Holder<Item> item(String id) {
            return tables.level
                    .registryAccess()
                    .lookupOrThrow(Registries.ITEM)
                    .get(ResourceKey.create(Registries.ITEM, Identifier.parse(id)))
                    .orElseThrow(() -> new Unsupported("Unknown item " + id));
        }

        private Iterable<Holder<Item>> tag(String id) {
            return tables.level
                    .registryAccess()
                    .lookupOrThrow(Registries.ITEM)
                    .get(TagKey.create(Registries.ITEM, Identifier.parse(id)))
                    .<Iterable<Holder<Item>>>map(set -> set)
                    .orElse(List.of());
        }

        private Holder<Enchantment> enchantment(String id) {
            return tables.level
                    .registryAccess()
                    .lookupOrThrow(Registries.ENCHANTMENT)
                    .get(ResourceKey.create(Registries.ENCHANTMENT, Identifier.parse(id)))
                    .orElseThrow(() -> new Unsupported("Unknown enchantment " + id));
        }

        private static String string(JsonObject json, String key) {
            JsonElement value = json.get(key);
            if (value == null || !value.isJsonPrimitive())
                throw new Unsupported("Missing " + key + " in " + json);
            return value.getAsString();
        }

        private static boolean bool(JsonObject json, String key) {
            JsonElement value = json.get(key);
            return value != null && value.isJsonPrimitive() && value.getAsBoolean();
        }

        private static int integer(JsonObject json, String key, int fallback) {
            JsonElement value = json.get(key);
            return value == null ? fallback : value.getAsInt();
        }

        private static List<JsonObject> objects(JsonObject json, String key) {
            JsonElement value = json.get(key);
            if (value == null) return List.of();
            JsonArray array = value.getAsJsonArray();
            var result = new ArrayList<JsonObject>(array.size());
            for (JsonElement element : array) result.add(element.getAsJsonObject());
            return result;
        }

        private static List<JsonObject> concat(List<JsonObject> first, List<JsonObject> second) {
            if (first.isEmpty()) return second;
            if (second.isEmpty()) return first;
            var result = new ArrayList<>(first);
            result.addAll(second);
            return result;
        }
    }
}
