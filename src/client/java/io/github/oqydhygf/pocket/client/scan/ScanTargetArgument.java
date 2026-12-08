package io.github.oqydhygf.pocket.client.scan;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.SharedSuggestionProvider;

/** A single preset name, or the existing block/tag selector list. */
public final class ScanTargetArgument implements ArgumentType<ScanTargetArgument.Target> {
    private final BlockListArgument blocks;
    private final ScanPresetStore presets;

    public ScanTargetArgument(BlockListArgument blocks, ScanPresetStore presets) {
        this.blocks = blocks;
        this.presets = presets;
    }

    public record Target(String preset, BlockListArgument.Blocks blocks) {}

    @Override
    public Target parse(StringReader reader) throws CommandSyntaxException {
        int start = reader.getCursor();
        String name = reader.readUnquotedString();
        if (presets.presets().containsKey(name)
                && presets.canUseName(name)
                && blocks.allowsPresetName(name)
                && (!reader.canRead() || Character.isWhitespace(reader.peek())))
            return new Target(name, null);
        reader.setCursor(start);
        return new Target(null, blocks.parse(reader));
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(
            CommandContext<S> context, SuggestionsBuilder builder) {
        var selectors = blocks.listSuggestions(context, builder);
        String remaining = builder.getRemaining();
        if (remaining.indexOf(',') >= 0 || remaining.chars().anyMatch(Character::isWhitespace))
            return selectors;
        return selectors.thenCombine(
                SharedSuggestionProvider.suggest(
                        presets.presets().keySet().stream()
                                .filter(presets::canUseName)
                                .filter(blocks::allowsPresetName),
                        builder),
                (a, b) -> Suggestions.merge(builder.getInput(), List.of(a, b)));
    }

    @Override
    public Collection<String> getExamples() {
        return List.of("valuables", "diamond_ore", "#minecraft:diamond_ores");
    }
}
