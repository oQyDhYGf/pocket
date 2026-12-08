package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.scan.BlockListArgument;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Small display values for the preset picker; rendering never resolves a tag or scans a registry.
 */
final class ScanPresetChoices {
    record Choice(String selector, Component name, ItemStack icon, int members, boolean available) {
        boolean tag() {
            return selector.startsWith("#");
        }

        Component tooltip() {
            var text = name.copy().append("\n").append(selector);
            if (!available)
                text.append("\n")
                        .append(UiText.component("Unavailable in this world; uncheck to remove."));
            else if (tag())
                text.append("\n")
                        .append(
                                members == 1
                                        ? UiText.component("1 block type")
                                        : UiText.component("%s block types", members));
            if (selector.equals("#pocket:immovable"))
                text.append("\n")
                        .append(
                                UiText.component(
                                        "Blocks that stop pistons, including extended bases. Excludes blocks destroyed by a push."));
            return text;
        }
    }

    private ScanPresetChoices() {}

    static List<Choice> catalog(HolderLookup.Provider registries, Set<String> selected) {
        var lookup = registries.lookupOrThrow(Registries.BLOCK);
        List<Choice> choices = new ArrayList<>();
        lookup.listElements()
                .forEach(
                        holder -> {
                            Block block = holder.value();
                            choices.add(
                                    new Choice(
                                            holder.key().identifier().toString(),
                                            Component.translatable(block.getDescriptionId()),
                                            icon(block),
                                            1,
                                            true));
                        });
        lookup.listTags()
                .forEach(
                        tag -> {
                            String id = "#" + tag.key().location();
                            if (id.equals("#pocket:immovable")) return;
                            choices.add(
                                    new Choice(
                                            id,
                                            tagName(tag.key().location()),
                                            tag.stream()
                                                    .map(holder -> holder.value())
                                                    .filter(
                                                            block ->
                                                                    !block.asItem()
                                                                            .getDefaultInstance()
                                                                            .isEmpty())
                                                    .findFirst()
                                                    .map(ScanPresetChoices::icon)
                                                    .orElse(ItemStack.EMPTY),
                                            tag.size(),
                                            true));
                        });
        try {
            int members =
                    new BlockListArgument(registries)
                            .parseQuery("#pocket:immovable")
                            .values()
                            .size();
            choices.add(
                    new Choice(
                            "#pocket:immovable",
                            UiText.component("Immovable blocks"),
                            icon(Blocks.OBSIDIAN),
                            members,
                            true));
        } catch (CommandSyntaxException exception) {
            throw new IllegalStateException("Missing built-in immovable tag", exception);
        }
        for (String selector : selected)
            if (choices.stream().noneMatch(choice -> choice.selector().equals(selector)))
                choices.add(
                        new Choice(
                                selector,
                                Component.literal(selector),
                                icon(Blocks.BARRIER),
                                0,
                                false));
        return choices.stream()
                .sorted(
                        Comparator.comparing(
                                        (Choice choice) ->
                                                !choice.selector().equals("#pocket:immovable"))
                                .thenComparing(
                                        choice ->
                                                choice.name().getString().toLowerCase(Locale.ROOT))
                                .thenComparing(Choice::selector))
                .toList();
    }

    private static ItemStack icon(Block block) {
        return block.asItem().getDefaultInstance();
    }

    private static Component tagName(Identifier id) {
        String path = id.getPath().replace('_', ' ').replace('/', ' ');
        return Component.literal(
                path.isEmpty()
                        ? id.toString()
                        : Character.toUpperCase(path.charAt(0)) + path.substring(1));
    }
}
