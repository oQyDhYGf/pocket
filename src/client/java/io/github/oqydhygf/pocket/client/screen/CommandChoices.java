package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.scores.PlayerTeam;

/** Display rows for command values: names, icons and descriptions resolved from registries. */
final class CommandChoices {
    /** One selectable value; {@code swatch} is an ARGB color shown when there is no icon. */
    /** {@code group} heads a run of choices in the unfiltered list, such as "Common". */
    record Choice(
            String value,
            Component name,
            ItemStack icon,
            int swatch,
            Component detail,
            Component group) {
        Choice(String value, Component name, ItemStack icon, int swatch, Component detail) {
            this(value, name, icon, swatch, detail, Component.empty());
        }

        Choice(String value, Component name, ItemStack icon, Component detail) {
            this(value, name, icon, 0, detail);
        }

        String searchText() {
            return name.getString() + " " + value + " " + detail.getString();
        }
    }

    private record Display(Component name, ItemStack icon, int swatch) {}

    private CommandChoices() {}

    /**
     * Commands with the common ones first, then the rest alphabetically; aliases from mods and
     * plugins (such as {@code //br}) come last so they do not bury the game's own.
     */
    static List<Choice> commands(Collection<String> names, List<String> common) {
        List<Choice> choices = new ArrayList<>();
        Component popular = UiText.component("Common");
        Component all = UiText.component("All commands");
        Component other = UiText.component("Other names");
        for (String name : common)
            if (names.contains(name))
                choices.add(
                        new Choice(
                                name,
                                Component.literal(name),
                                ItemStack.EMPTY,
                                0,
                                Component.empty(),
                                popular));
        List<String> rest = names.stream().filter(name -> !common.contains(name)).sorted().toList();
        for (String name : rest)
            if (plain(name))
                choices.add(
                        new Choice(
                                name,
                                Component.literal(name),
                                ItemStack.EMPTY,
                                0,
                                Component.empty(),
                                all));
        for (String name : rest)
            if (!plain(name))
                choices.add(
                        new Choice(
                                name,
                                Component.literal(name),
                                ItemStack.EMPTY,
                                0,
                                Component.empty(),
                                other));
        return choices;
    }

    private static boolean plain(String name) {
        return name.matches("[a-z][a-z0-9_-]*");
    }

    static List<Choice> literals(Collection<String> names, Component detail) {
        return names.stream()
                .sorted()
                .map(name -> new Choice(name, Component.literal(name), ItemStack.EMPTY, detail))
                .toList();
    }

    /** Suggestion rows, named and drawn from the registry the argument reads when known. */
    static List<Choice> suggestions(
            Suggestions suggestions,
            ResourceKey<? extends Registry<?>> registry,
            RegistryAccess registries) {
        List<Choice> choices = new ArrayList<>();
        for (Suggestion suggestion : suggestions.getList()) {
            String value = suggestion.getText();
            Component tooltip =
                    suggestion.getTooltip() == null
                            ? Component.empty()
                            : ComponentUtils.fromMessage(suggestion.getTooltip());
            Display display = display(value, registry, registries).orElse(null);
            choices.add(
                    display == null
                            ? new Choice(value, Component.literal(value), ItemStack.EMPTY, tooltip)
                            : new Choice(
                                    value,
                                    display.name(),
                                    display.icon(),
                                    display.swatch(),
                                    tooltip.getString().isEmpty()
                                                    || tooltip.getString()
                                                            .equals(display.name().getString())
                                            ? Component.literal(value)
                                            : tooltip));
        }
        return choices;
    }

    /** Summonable entity types and, for selectors, entity type tags. */
    static List<Choice> entityTypes(RegistryAccess registries, boolean tags) {
        List<Choice> choices = new ArrayList<>();
        var lookup = registries.lookupOrThrow(Registries.ENTITY_TYPE);
        lookup.listElements()
                .forEach(
                        holder -> {
                            String id = holder.key().identifier().toString();
                            choices.add(
                                    new Choice(
                                            id,
                                            holder.value().getDescription(),
                                            entityIcon(holder.value()),
                                            Component.literal(id)));
                        });
        if (tags)
            lookup.listTags()
                    .forEach(
                            tag -> {
                                String id = "#" + tag.key().location();
                                choices.add(
                                        new Choice(
                                                id,
                                                UiText.component(
                                                        "%s (tag)", humanize(tag.key().location())),
                                                tag.stream()
                                                        .map(holder -> entityIcon(holder.value()))
                                                        .filter(stack -> !stack.isEmpty())
                                                        .findFirst()
                                                        .orElse(ItemStack.EMPTY),
                                                tag.size() == 1
                                                        ? UiText.component("%s · 1 entity type", id)
                                                        : UiText.component(
                                                                "%s · %s entity types",
                                                                id, tag.size())));
                            });
        return sorted(choices);
    }

    static List<Choice> teams(Collection<PlayerTeam> teams) {
        return teams.stream()
                .map(
                        team ->
                                new Choice(
                                        team.getName(),
                                        team.getDisplayName(),
                                        ItemStack.EMPTY,
                                        team.getColor()
                                                .map(color -> 0xFF000000 | color.rgb())
                                                .orElse(0),
                                        Component.literal(team.getName())))
                .sorted(Comparator.comparing(Choice::value))
                .toList();
    }

    static List<Choice> players(Collection<PlayerInfo> players) {
        ItemStack head = new ItemStack(Items.PLAYER_HEAD);
        return players.stream()
                .map(info -> info.getProfile().name())
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .map(
                        name ->
                                new Choice(
                                        name,
                                        Component.literal(name),
                                        head,
                                        UiText.component("Online player")))
                .toList();
    }

    private static Optional<Display> display(
            String value, ResourceKey<? extends Registry<?>> registry, RegistryAccess registries) {
        String raw = value.startsWith("!") ? value.substring(1) : value;
        if (raw.startsWith("#")) {
            Identifier tag = Identifier.tryParse(raw.substring(1));
            return tag == null
                    ? Optional.empty()
                    : Optional.of(
                            new Display(
                                    UiText.component("%s (tag)", humanize(tag)),
                                    ItemStack.EMPTY,
                                    0));
        }
        Identifier id =
                raw.contains(":") || raw.matches("[a-z0-9_./-]+") ? Identifier.tryParse(raw) : null;
        if (id == null) return Optional.empty();
        if (registry == null || registry.equals(Registries.ITEM)) {
            var item =
                    registries
                            .lookupOrThrow(Registries.ITEM)
                            .get(ResourceKey.create(Registries.ITEM, id));
            if (item.isPresent()) {
                ItemStack stack = item.get().value().getDefaultInstance();
                return Optional.of(new Display(stack.getHoverName(), stack, 0));
            }
        }
        if (registry == null || registry.equals(Registries.BLOCK)) {
            var block = BuiltInRegistries.BLOCK.getOptional(id);
            if (block.isPresent())
                return Optional.of(
                        new Display(
                                block.get().getName(),
                                block.get().asItem().getDefaultInstance(),
                                0));
        }
        if (registry == null || registry.equals(Registries.ENTITY_TYPE)) {
            var type = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
            if (type.isPresent())
                return Optional.of(
                        new Display(type.get().getDescription(), entityIcon(type.get()), 0));
        }
        if (registry == null || registry.equals(Registries.MOB_EFFECT)) {
            var effect =
                    registries
                            .lookup(Registries.MOB_EFFECT)
                            .flatMap(lookup -> lookup.getOptional(id));
            if (effect.isPresent())
                return Optional.of(
                        new Display(
                                effect.get().getDisplayName(),
                                ItemStack.EMPTY,
                                0xFF000000 | effect.get().getColor()));
        }
        if (registry == null || registry.equals(Registries.ENCHANTMENT)) {
            var enchantment =
                    registries
                            .lookup(Registries.ENCHANTMENT)
                            .flatMap(lookup -> lookup.getOptional(id));
            if (enchantment.isPresent())
                return Optional.of(
                        new Display(
                                enchantment.get().description(),
                                new ItemStack(Items.ENCHANTED_BOOK),
                                0));
        }
        return registry == null
                ? Optional.empty()
                : Optional.of(new Display(Component.literal(humanize(id)), ItemStack.EMPTY, 0));
    }

    /** The spawn egg or representative item for an entity type. */
    static ItemStack entityIcon(EntityType<?> type) {
        Item item = GiveSummonCatalog.iconItem(type);
        return item == Items.AIR ? ItemStack.EMPTY : item.getDefaultInstance();
    }

    static String humanize(Identifier id) {
        String path = id.getPath().replace('_', ' ').replace('/', ' ');
        if (path.isEmpty()) return id.toString();
        return Character.toUpperCase(path.charAt(0)) + path.substring(1);
    }

    private static List<Choice> sorted(List<Choice> choices) {
        return choices.stream()
                .sorted(
                        Comparator.comparing(
                                        (Choice choice) ->
                                                choice.name().getString().toLowerCase(Locale.ROOT))
                                .thenComparing(Choice::value))
                .toList();
    }
}
