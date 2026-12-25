package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.command.SummonOptions;
import io.github.oqydhygf.pocket.text.UiText;
import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.TagValueOutput;

/** The items (by creative tab) and summonable entities (by kind) the give/summon menu offers. */
final class GiveSummonCatalog {
    /** One grid entry: an item stack to give, or an entity type to summon. */
    record Entry(
            String key,
            ItemStack icon,
            Component name,
            String id,
            String search,
            ItemStack stack,
            EntityType<?> type) {}

    record Category(String key, Component name, ItemStack icon, List<Entry> entries) {}

    /** What an entity can do, read once from a sample created on the client. */
    record MobInfo(Entity sample, SummonOptions.Support support, CompoundTag saved) {
        LivingEntity living() {
            return sample instanceof LivingEntity living ? living : null;
        }
    }

    private static final Map<String, String> FALLBACK_ICONS =
            Map.ofEntries(
                    Map.entry("ender_dragon", "dragon_head"),
                    Map.entry("wither", "nether_star"),
                    Map.entry("giant", "zombie_head"),
                    Map.entry("mannequin", "player_head"),
                    Map.entry("illusioner", "bow"),
                    Map.entry("lightning_bolt", "lightning_rod"),
                    Map.entry("falling_block", "sand"),
                    Map.entry("tnt", "tnt"),
                    Map.entry("item", "diamond"),
                    Map.entry("experience_orb", "experience_bottle"),
                    Map.entry("area_effect_cloud", "lingering_potion"),
                    Map.entry("marker", "structure_void"),
                    Map.entry("interaction", "structure_void"),
                    Map.entry("block_display", "grass_block"),
                    Map.entry("item_display", "item_frame"),
                    Map.entry("text_display", "oak_sign"),
                    Map.entry("evoker_fangs", "evoker_spawn_egg"),
                    Map.entry("eye_of_ender", "ender_eye"),
                    Map.entry("fireball", "fire_charge"),
                    Map.entry("small_fireball", "fire_charge"),
                    Map.entry("dragon_fireball", "dragon_breath"),
                    Map.entry("wither_skull", "wither_skeleton_skull"),
                    Map.entry("shulker_bullet", "shulker_shell"),
                    Map.entry("llama_spit", "llama_spawn_egg"),
                    Map.entry("wind_charge", "wind_charge"),
                    Map.entry("breeze_wind_charge", "wind_charge"),
                    Map.entry("ominous_item_spawner", "ominous_trial_key"),
                    Map.entry("firework_rocket", "firework_rocket"));

    private static Level infoLevel;
    private static final Map<EntityType<?>, MobInfo> INFO = new HashMap<>();
    // The categories hold names in this language, to search and sort by.
    private static List<Category> mobCategories;
    private static String mobLanguage;

    private GiveSummonCatalog() {}

    static List<Category> items(Minecraft client) {
        var player = client.player;
        boolean operator =
                player.canUseGameMasterBlocks() && client.options.operatorItemsTab().get();
        var registries = player.level().registryAccess();
        if (CreativeModeTabs.tryRebuildTabContents(
                player.connection.enabledFeatures(), operator, registries)) {
            // Keep the creative inventory's search in step, as it does after its own rebuilds.
            List<ItemStack> all = List.copyOf(CreativeModeTabs.searchTab().getDisplayItems());
            player.connection.searchTrees().updateCreativeTooltips(registries, all);
            player.connection.searchTrees().updateCreativeTags(all);
        }
        List<Category> categories = new ArrayList<>();
        CreativeModeTab search = CreativeModeTabs.searchTab();
        // Variants such as potions share an ID, so a key is the ID and the variant's place among
        // them in "All items". The same stack then has the same key in every tab.
        Map<ItemStack, String> keys = new Object2ObjectOpenCustomHashMap<>(SAME_STACK);
        Map<String, Integer> seen = new HashMap<>();
        for (ItemStack stack : search.getDisplayItems()) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            keys.putIfAbsent(stack, id + "#" + seen.merge(id, 1, Integer::sum));
        }
        categories.add(
                new Category(
                        "all",
                        UiText.component("All items"),
                        search.getIconItem(),
                        itemEntries("all", search.getDisplayItems(), keys)));
        for (CreativeModeTab tab : CreativeModeTabs.tabs()) {
            if (tab.getType() != CreativeModeTab.Type.CATEGORY || tab.getDisplayItems().isEmpty())
                continue;
            var key = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
            String categoryKey = key == null ? tab.getDisplayName().getString() : key.toString();
            categories.add(
                    new Category(
                            categoryKey,
                            tab.getDisplayName(),
                            tab.getIconItem(),
                            itemEntries(categoryKey, tab.getDisplayItems(), keys)));
        }
        return categories;
    }

    private static final Hash.Strategy<ItemStack> SAME_STACK =
            new Hash.Strategy<>() {
                @Override
                public int hashCode(ItemStack stack) {
                    return ItemStack.hashItemAndComponents(stack);
                }

                @Override
                public boolean equals(ItemStack a, ItemStack b) {
                    return a == b
                            || a != null && b != null && ItemStack.isSameItemSameComponents(a, b);
                }
            };

    private static List<Entry> itemEntries(
            String category, Collection<ItemStack> stacks, Map<ItemStack, String> keys) {
        List<Entry> entries = new ArrayList<>(stacks.size());
        Map<String, Integer> seen = new HashMap<>();
        for (ItemStack stack : stacks) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            Component name = stack.getHoverName();
            // A stack missing from "All items" is keyed by its tab, so it never takes another's.
            int index = seen.merge(id, 1, Integer::sum);
            String key = keys.get(stack);
            entries.add(
                    new Entry(
                            key != null ? key : id + "@" + category + "#" + index,
                            stack,
                            name,
                            id,
                            (name.getString() + " " + id).toLowerCase(Locale.ROOT),
                            stack,
                            null));
        }
        return entries;
    }

    /**
     * Every block: creative tabs that hold blocks, and an "All blocks" tab that also has blocks
     * without an item, such as fire, water and wall torches.
     */
    static List<Category> blocks(Minecraft client) {
        List<Category> items = items(client);
        List<Category> categories = new ArrayList<>();
        Set<String> listed = new LinkedHashSet<>();
        List<Entry> all = new ArrayList<>();
        for (Entry entry : items.getFirst().entries())
            if (entry.stack().getItem() instanceof BlockItem block
                    && listed.add(blockId(block.getBlock()))) all.add(blockEntry(block.getBlock()));
        // Air too: filling or replacing with it is the most common block argument there is.
        var features = client.player.connection.enabledFeatures();
        List<Entry> rest = new ArrayList<>();
        for (var block : BuiltInRegistries.BLOCK)
            if (block.isEnabled(features) && listed.add(blockId(block)))
                rest.add(blockEntry(block));
        rest.sort(Comparator.comparing(entry -> entry.name().getString()));
        all.addAll(rest);
        categories.add(
                new Category("all", UiText.component("All blocks"), stack("grass_block"), all));
        for (Category category : items.subList(1, items.size())) {
            List<Entry> blocks = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Entry entry : category.entries())
                if (entry.stack().getItem() instanceof BlockItem block
                        && seen.add(blockId(block.getBlock())))
                    blocks.add(blockEntry(block.getBlock()));
            if (!blocks.isEmpty())
                categories.add(
                        new Category(category.key(), category.name(), category.icon(), blocks));
        }
        return categories;
    }

    private static String blockId(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).toString();
    }

    private static Entry blockEntry(Block block) {
        String id = blockId(block);
        ItemStack own = new ItemStack(block.asItem());
        ItemStack icon = own.isEmpty() ? blockFallback(block) : own;
        Component name = block.getName();
        return new Entry(
                id,
                icon,
                name,
                id,
                (name.getString() + " " + id).toLowerCase(Locale.ROOT),
                own,
                null);
    }

    /** Blocks without an item borrow a related one, so the grid never shows a blank slot. */
    private static ItemStack blockFallback(Block block) {
        String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
        String item =
                path.contains("water")
                        ? "water_bucket"
                        : path.contains("lava")
                                ? "lava_bucket"
                                : path.contains("fire")
                                        ? "flint_and_steel"
                                        : path.contains("portal") || path.contains("gateway")
                                                ? "obsidian"
                                                : path.contains("piston")
                                                        ? "piston"
                                                        : "structure_void";
        ItemStack stack = stack(item);
        return stack.isEmpty() ? new ItemStack(Items.STRUCTURE_VOID) : stack;
    }

    static List<Category> mobs(Minecraft client) {
        prepare(client);
        String language = client.getLanguageManager().getSelected();
        if (mobCategories != null && language.equals(mobLanguage)) return mobCategories;
        mobLanguage = language;
        Map<String, List<Entry>> groups = new LinkedHashMap<>();
        for (String key : List.of("hostile", "animals", "water", "other", "objects"))
            groups.put(key, new ArrayList<>());
        var features = client.player.connection.enabledFeatures();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (!type.canSummon() || type == EntityTypes.PLAYER || !type.isEnabled(features))
                continue;
            MobInfo info = info(client, type);
            String id = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
            Component name = type.getDescription();
            Entry entry =
                    new Entry(
                            id,
                            icon(type, info),
                            name,
                            id,
                            (name.getString() + " " + id).toLowerCase(Locale.ROOT),
                            ItemStack.EMPTY,
                            type);
            groups.get(group(type, info)).add(entry);
        }
        Comparator<Entry> byName = Comparator.comparing(entry -> entry.name().getString());
        groups.values().forEach(list -> list.sort(byName));
        List<Entry> all = new ArrayList<>();
        groups.values().forEach(all::addAll);
        mobCategories =
                List.of(
                        new Category(
                                "all", UiText.component("All entities"), stack("spawner"), all),
                        category(
                                "hostile",
                                UiText.mark("Hostile mobs"),
                                "creeper_spawn_egg",
                                groups),
                        category("animals", UiText.mark("Animals"), "pig_spawn_egg", groups),
                        category(
                                "water",
                                UiText.mark("Water mobs"),
                                "tropical_fish_spawn_egg",
                                groups),
                        category(
                                "other",
                                UiText.mark("Villagers and golems"),
                                "villager_spawn_egg",
                                groups),
                        category(
                                "objects", UiText.mark("Objects and effects"), "minecart", groups));
        return mobCategories;
    }

    private static Category category(
            String key, String name, String icon, Map<String, List<Entry>> groups) {
        return new Category(key, UiText.component(name), stack(icon), List.copyOf(groups.get(key)));
    }

    private static String group(EntityType<?> type, MobInfo info) {
        MobCategory category = type.getCategory();
        if (category == MobCategory.MONSTER) return "hostile";
        if (category == MobCategory.CREATURE || category == MobCategory.AMBIENT) return "animals";
        if (category == MobCategory.WATER_CREATURE
                || category == MobCategory.WATER_AMBIENT
                || category == MobCategory.UNDERGROUND_WATER_CREATURE
                || category == MobCategory.AXOLOTLS) return "water";
        return info.living() != null ? "other" : "objects";
    }

    /** Drops entity samples so a closed world is not kept in memory. */
    static void clear() {
        infoLevel = null;
        INFO.clear();
        mobCategories = null;
    }

    /** Entity samples belong to one level; a new world gets fresh ones. */
    private static void prepare(Minecraft client) {
        if (infoLevel == client.level) return;
        infoLevel = client.level;
        INFO.clear();
        mobCategories = null;
    }

    static MobInfo info(Minecraft client, EntityType<?> type) {
        prepare(client);
        return INFO.computeIfAbsent(type, ignored -> createInfo(client.level, type));
    }

    private static MobInfo createInfo(Level level, EntityType<?> type) {
        Entity sample;
        try {
            // Skip the spawn checks: Peaceful would refuse every hostile mob.
            sample = type.create(level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
        } catch (RuntimeException exception) {
            sample = null;
        }
        if (sample == null) return new MobInfo(null, SummonOptions.Support.NONE, new CompoundTag());
        // Rendering looks entities up by ID; negative IDs never clash with real ones.
        sample.setId(-1_000_000 - INFO.size());
        SummonOptions.Baby baby = SummonOptions.Baby.NONE;
        if (sample instanceof Mob mob) {
            try {
                mob.setBaby(true);
                if (mob.isBaby())
                    baby =
                            mob instanceof AgeableMob
                                    ? SummonOptions.Baby.AGE
                                    : SummonOptions.Baby.FLAG;
                mob.setBaby(false);
            } catch (RuntimeException ignored) {
                // Some mobs cannot be babies at all.
            }
        }
        return new MobInfo(
                sample,
                new SummonOptions.Support(sample instanceof Mob, baby, sample instanceof Creeper),
                saved(level, sample));
    }

    /** The sample's default saved data, which lists every field this entity type has. */
    private static CompoundTag saved(Level level, Entity sample) {
        try {
            TagValueOutput output =
                    TagValueOutput.createWithContext(
                            ProblemReporter.DISCARDING, level.registryAccess());
            sample.saveWithoutId(output);
            return output.buildResult();
        } catch (RuntimeException exception) {
            return new CompoundTag();
        }
    }

    private static ItemStack icon(EntityType<?> type, MobInfo info) {
        Item item = iconItem(type);
        if (item != Items.AIR) return new ItemStack(item);
        if (info.sample() != null) {
            try {
                ItemStack pick = info.sample().getPickResult();
                if (pick != null && !pick.isEmpty()) return pick;
            } catch (RuntimeException ignored) {
                // Pick results can depend on world state the sample does not have.
            }
        }
        return new ItemStack(info.living() != null ? Items.NAME_TAG : Items.STRUCTURE_VOID);
    }

    /** An item that stands for an entity type without needing a world, or air when none does. */
    static Item iconItem(EntityType<?> type) {
        Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        // Eggs name their entity in a component, bound only once a world is joined; menus
        // outside a world go by the naming convention instead.
        if (BuiltInRegistries.ITEM.wrapAsHolder(Items.STONE).areComponentsBound()) {
            var egg = SpawnEggItem.byId(type);
            if (egg.isPresent()) return egg.get().value();
        } else {
            Item egg =
                    BuiltInRegistries.ITEM
                            .getOptional(
                                    Identifier.fromNamespaceAndPath(
                                            key.getNamespace(), key.getPath() + "_spawn_egg"))
                            .orElse(Items.AIR);
            if (egg != Items.AIR) return egg;
        }
        String fallback =
                key.getNamespace().equals(Identifier.DEFAULT_NAMESPACE)
                        ? FALLBACK_ICONS.get(key.getPath())
                        : null;
        Item item = fallback == null ? Items.AIR : item(fallback);
        // Thrown and shot entities share their item's ID: arrow, trident, snowball, egg, ender
        // pearl, splash and lingering potions, experience bottle and the like.
        return item != Items.AIR ? item : BuiltInRegistries.ITEM.getOptional(key).orElse(Items.AIR);
    }

    /** Entries matching {@code query}, sorted with exact and prefix matches first. */
    static List<Entry> filter(List<Entry> entries, String query) {
        List<Entry> matches = new ArrayList<>();
        boolean blank = query.isBlank();
        for (Entry entry : entries)
            if (blank || PocketSearch.matches(query, entry.search())) matches.add(entry);
        if (!blank) {
            String wanted = query.strip().toLowerCase(Locale.ROOT);
            matches.sort(
                    Comparator.comparingInt(
                            entry -> {
                                String name = entry.name().getString().toLowerCase(Locale.ROOT);
                                String path = entry.id().substring(entry.id().indexOf(':') + 1);
                                if (name.equals(wanted)
                                        || path.equals(wanted)
                                        || entry.id().equals(wanted)) return 0;
                                return name.startsWith(wanted) || path.startsWith(wanted) ? 1 : 2;
                            }));
        }
        return matches;
    }

    private static Item item(String id) {
        return BuiltInRegistries.ITEM
                .getOptional(Identifier.withDefaultNamespace(id))
                .orElse(Items.AIR);
    }

    private static ItemStack stack(String id) {
        return BuiltInRegistries.ITEM
                .getOptional(Identifier.withDefaultNamespace(id))
                .map(ItemStack::new)
                .orElse(ItemStack.EMPTY);
    }
}
