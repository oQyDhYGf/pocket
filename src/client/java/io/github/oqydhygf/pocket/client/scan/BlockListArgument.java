package io.github.oqydhygf.pocket.client.scan;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;

/** Commas and spaces separate IDs/tags; the first coordinate starts the optional area arguments. */
public final class BlockListArgument implements ArgumentType<BlockListArgument.Blocks> {
    private static final DynamicCommandExceptionType UNKNOWN =
            new DynamicCommandExceptionType(id -> UiText.component("Unknown block: %s", id));
    private static final DynamicCommandExceptionType UNKNOWN_TAG =
            new DynamicCommandExceptionType(id -> UiText.component("Unknown block tag: #%s", id));
    private final HolderLookup.RegistryLookup<Block> lookup;

    public BlockListArgument(HolderLookup.Provider registries) {
        lookup = registries.lookupOrThrow(Registries.BLOCK);
    }

    boolean allowsPresetName(String name) {
        return ScanPresetNames.conflict(name, lookup) == ScanPresetNames.Conflict.NONE;
    }

    public record Blocks(Set<Block> values, List<String> selectors, Set<Block> immovableOnly) {
        public Blocks {
            values = Set.copyOf(values);
            selectors = List.copyOf(selectors);
            immovableOnly = Set.copyOf(immovableOnly);
        }

        public String query() {
            return String.join(",", selectors);
        }

        public ScanSelection selection() {
            return new ScanSelection(values, immovableOnly);
        }
    }

    /** Presets contain only selectors, never coordinates or another command. */
    public Blocks parseQuery(String query) throws CommandSyntaxException {
        StringReader reader = new StringReader(query);
        Blocks result = parse(reader);
        reader.skipWhitespace();
        if (reader.canRead())
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                    .dispatcherUnknownArgument()
                    .createWithContext(reader);
        return result;
    }

    @Override
    public Blocks parse(StringReader reader) throws CommandSyntaxException {
        Set<Block> result = new LinkedHashSet<>();
        Set<String> selectors = new LinkedHashSet<>();
        Set<Block> restricted = new LinkedHashSet<>();
        Set<Block> unrestricted = new LinkedHashSet<>();
        while (true) {
            int start = reader.getCursor();
            boolean tag = reader.canRead() && reader.peek() == '#';
            if (tag) reader.skip();
            Identifier id = Identifier.readNonEmpty(reader);
            if (tag && id.equals(ScanBlockTags.IMMOVABLE)) {
                Set<Block> candidates = ScanBlockTags.immovable(lookup);
                result.addAll(candidates);
                restricted.addAll(candidates);
            } else if (tag) {
                var holders = lookup.get(TagKey.create(Registries.BLOCK, id)).orElse(null);
                if (holders == null) {
                    reader.setCursor(start);
                    throw UNKNOWN_TAG.createWithContext(reader, id);
                }
                holders.forEach(
                        holder -> {
                            result.add(holder.value());
                            unrestricted.add(holder.value());
                        });
            } else {
                var block = lookup.get(ResourceKey.create(Registries.BLOCK, id)).orElse(null);
                if (block == null) {
                    reader.setCursor(start);
                    throw UNKNOWN.createWithContext(reader, id);
                }
                result.add(block.value());
                unrestricted.add(block.value());
            }
            selectors.add((tag ? "#" : "") + id);
            int separator = reader.getCursor();
            reader.skipWhitespace();
            if (reader.canRead() && reader.peek() == ',') {
                reader.skip();
                reader.skipWhitespace();
                continue; // A comma requires another ID, even at the end of the input.
            }
            if (!reader.canRead()) {
                reader.setCursor(separator);
                break;
            }
            char next = reader.peek();
            if (separator == reader.getCursor()
                    || next == '~'
                    || next == '^'
                    || next == '+'
                    || next == '-'
                    || next >= '0' && next <= '9') {
                reader.setCursor(separator);
                break;
            }
        }
        restricted.removeAll(unrestricted);
        return new Blocks(result, List.copyOf(selectors), restricted);
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(
            CommandContext<S> context, SuggestionsBuilder builder) {
        String input = builder.getRemaining();
        int token = 0;
        for (int i = 0; i < input.length(); i++)
            if (input.charAt(i) == ',' || Character.isWhitespace(input.charAt(i))) token = i + 1;
        SuggestionsBuilder current = builder.createOffset(builder.getStart() + token);
        SharedSuggestionProvider.suggestResource(
                lookup.listElementIds().map(key -> key.identifier()), current);
        return SharedSuggestionProvider.suggestResource(
                Stream.concat(
                                Stream.of(ScanBlockTags.IMMOVABLE),
                                lookup.listTagIds().map(TagKey::location))
                        .distinct(),
                current,
                "#");
    }

    @Override
    public Collection<String> getExamples() {
        return List.of(
                "diamond_ore",
                "#minecraft:diamond_ores",
                "#pocket:immovable",
                "stone,#minecraft:logs",
                "stone oak_planks");
    }
}
