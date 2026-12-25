package io.github.oqydhygf.pocket.client.scan;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;

/** Builds runnable {@code /pocket scan} commands from saved scans. */
public final class ScanCommand {
    private ScanCommand() {}

    interface Resolver {
        boolean knownBlock(String id);

        String presetExpression(String name);

        Parsed parse(String query) throws CommandSyntaxException;
    }

    /**
     * {@code stateFiltered} are the blocks the selectors match only in some states, which listing
     * them by ID would not.
     */
    record Parsed(Set<String> blockIds, List<String> selectors, Set<String> stateFiltered) {}

    /**
     * Returns a {@code /pocket scan} command reproducing this scan's inclusive bounds and currently
     * remaining block filters, or {@code null} if no known block IDs remain or no selector matches
     * them the way the scan did.
     */
    public static String forScan(
            BlockScanner.SavedScan scan,
            HolderLookup.Provider registries,
            ScanPresetStore presets) {
        if (scan == null) return null;
        Resolver resolver = registries == null ? null : new RegistryResolver(registries, presets);
        return build(scan.query(), scan.blocks().keySet(), scan.bounds(), resolver);
    }

    static String build(
            String query, Set<String> blockIds, BlockScanner.Bounds bounds, Resolver resolver) {
        if (bounds == null) return null;
        Set<String> remaining =
                blockIds.stream()
                        .filter(id -> !id.isEmpty())
                        .filter(id -> resolver == null || resolver.knownBlock(id))
                        .collect(Collectors.toCollection(TreeSet::new));
        if (remaining.isEmpty()) return null;
        String targets = targets(query, remaining, resolver);
        if (targets.isEmpty()) return null;
        return "/pocket scan "
                + targets
                + " "
                + bounds.minX()
                + " "
                + bounds.minY()
                + " "
                + bounds.minZ()
                + " "
                + bounds.maxX()
                + " "
                + bounds.maxY()
                + " "
                + bounds.maxZ();
    }

    private static String targets(String query, Set<String> remaining, Resolver resolver) {
        String trimmed = query == null ? "" : query.trim();
        if (resolver == null || trimmed.isEmpty()) return formatAll(remaining);
        String presetExpression = resolver.presetExpression(trimmed);
        if (presetExpression != null) {
            try {
                Parsed resolved = resolver.parse(presetExpression);
                if (resolved.blockIds().equals(remaining)) return trimmed;
                if (resolved.blockIds().containsAll(remaining))
                    return reduceSelectors(resolved.selectors(), remaining, resolver);
            } catch (CommandSyntaxException ignored) {
                // Fall back to the scan's remaining blocks if the preset expression no longer
                // parses.
            }
            return formatAll(remaining);
        }
        try {
            Parsed parsed = resolver.parse(trimmed);
            if (parsed.blockIds().equals(remaining)) return formatSelectors(parsed.selectors());
            return reduceSelectors(parsed.selectors(), remaining, resolver);
        } catch (CommandSyntaxException ignored) {
            List<String> tokens = new ArrayList<>();
            for (String token : trimmed.split("[,\\s]+")) {
                if (!token.isEmpty()) tokens.add(token);
            }
            return reduceSelectors(tokens, remaining, resolver);
        }
    }

    private static String reduceSelectors(
            List<String> selectors, Set<String> remaining, Resolver resolver) {
        Set<String> kept = new LinkedHashSet<>();
        Set<String> covered = new LinkedHashSet<>();
        Set<String> stateFiltered = new HashSet<>();
        for (String selector : selectors) {
            try {
                Parsed parsed = resolver.parse(selector);
                stateFiltered.addAll(parsed.stateFiltered());
                if (!parsed.blockIds().isEmpty() && remaining.containsAll(parsed.blockIds())) {
                    for (String canonical : parsed.selectors()) kept.add(formatSelector(canonical));
                    covered.addAll(parsed.blockIds());
                }
            } catch (CommandSyntaxException ignored) {
                // Skip removed tags or obsolete names; uncovered blocks are appended below.
            }
        }
        for (String id : remaining) {
            if (covered.contains(id)) continue;
            if (stateFiltered.contains(id)) return "";
            kept.add(formatSelector(id));
        }
        return String.join(",", kept);
    }

    private static String formatSelectors(List<String> selectors) {
        Set<String> formatted = new LinkedHashSet<>();
        for (String selector : selectors) formatted.add(formatSelector(selector));
        return String.join(",", formatted);
    }

    private static String formatAll(Set<String> ids) {
        return ids.stream().map(ScanCommand::formatSelector).collect(Collectors.joining(","));
    }

    static String formatSelector(String selector) {
        if (selector.startsWith("#minecraft:")) {
            String path = selector.substring("#minecraft:".length());
            if (!path.isEmpty()) return "#" + path;
        } else if (selector.startsWith("minecraft:")) {
            String path = selector.substring("minecraft:".length());
            if (!path.isEmpty() && !path.equals("list")) return path;
        }
        return selector;
    }

    private static final class RegistryResolver implements Resolver {
        private final HolderLookup.RegistryLookup<Block> lookup;
        private final BlockListArgument argument;
        private final ScanPresetStore presets;

        RegistryResolver(HolderLookup.Provider registries, ScanPresetStore presets) {
            this.lookup = registries.lookupOrThrow(Registries.BLOCK);
            this.argument = new BlockListArgument(registries);
            this.presets = presets;
        }

        @Override
        public boolean knownBlock(String id) {
            Identifier parsed = Identifier.tryParse(id);
            return parsed != null
                    && lookup.get(ResourceKey.create(Registries.BLOCK, parsed)).isPresent();
        }

        @Override
        public String presetExpression(String name) {
            if (presets == null
                    || !presets.presets().containsKey(name)
                    || !presets.canUseName(name)
                    || !argument.allowsPresetName(name)) return null;
            return presets.presets().get(name);
        }

        @Override
        public Parsed parse(String query) throws CommandSyntaxException {
            BlockListArgument.Blocks blocks = argument.parseQuery(query);
            return new Parsed(
                    ids(blocks.values().stream()),
                    blocks.selectors(),
                    ids(blocks.immovableOnly().stream().filter(ScanBlockTags::sometimesMovable)));
        }

        private static Set<String> ids(Stream<Block> blocks) {
            return blocks.map(block -> BuiltInRegistries.BLOCK.getKey(block).toString())
                    .collect(Collectors.toSet());
        }
    }
}
