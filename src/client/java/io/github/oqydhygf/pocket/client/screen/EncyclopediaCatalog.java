package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopedia;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** Catalog order keeps unavailable values last and uses IDs as stable tie breakers. */
final class EncyclopediaCatalog {
    private EncyclopediaCatalog() {}

    record Group(String key, String label, List<BlockEncyclopedia.Match> matches) {}

    static List<BlockEncyclopedia.Match> unique(List<BlockEncyclopedia.Match> matches) {
        var variants = BlockEncyclopedia.instance().variants();
        var entries = new LinkedHashMap<String, BlockEncyclopedia.Match>();
        for (var match : matches) {
            var primary = variants.primary(match.entry());
            entries.compute(
                    primary.id(),
                    (key, previous) ->
                            previous == null || match.entry().equals(primary) ? match : previous);
        }
        return List.copyOf(entries.values());
    }

    static List<Group> grouped(List<BlockEncyclopedia.Match> matches, boolean descending) {
        var families = new LinkedHashMap<String, ArrayList<BlockEncyclopedia.Match>>();
        var labels = new LinkedHashMap<String, String>();
        for (var match : matches) {
            var family = BlockEncyclopedia.instance().families().of(match.entry());
            families.computeIfAbsent(family.key(), key -> new ArrayList<>()).add(match);
            labels.putIfAbsent(family.key(), family.label());
        }
        Comparator<Group> order =
                Comparator.comparing(group -> group.label().toLowerCase(Locale.ROOT));
        if (descending) order = order.reversed();
        return families.entrySet().stream()
                .map(
                        entry ->
                                new Group(
                                        entry.getKey(),
                                        labels.get(entry.getKey()),
                                        List.copyOf(entry.getValue())))
                .sorted(order.thenComparing(Group::key))
                .toList();
    }
}
