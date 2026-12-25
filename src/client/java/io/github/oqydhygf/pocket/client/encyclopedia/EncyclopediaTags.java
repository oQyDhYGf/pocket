package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;

/** The tags blocks and entity types are in, which only a joined world has. */
public final class EncyclopediaTags {
    private EncyclopediaTags() {}

    /** Tag names, vanilla ones without their namespace, sorted; null outside a world. */
    public static List<String> names(Holder<?> holder) {
        if (Minecraft.getInstance().level == null) return null;
        try {
            return holder.tags()
                    .map(TagKey::location)
                    .map(EncyclopediaTags::name)
                    .sorted()
                    .toList();
        } catch (IllegalStateException exception) {
            return null; // Tags not bound yet.
        }
    }

    /**
     * What a search word such as {@code #logs} or {@code #minecraft:logs} keeps: entries in a tag
     * named exactly that. Null while the word names no tag yet, such as {@code #lo} mid-typing, so
     * the search ignores it and the suggestions show instead.
     */
    public static <T> Predicate<Holder<T>> filter(Registry<T> registry, String word) {
        var keys = resolve(registry, word);
        if (keys.isEmpty()) return null;
        return holder -> keys.stream().anyMatch(holder::is);
    }

    /** What each search word keeps by its tag, or null for words that filter by no tag. */
    static <T> List<Predicate<Holder<T>>> filters(Registry<T> registry, String[] words) {
        List<Predicate<Holder<T>>> filters = new ArrayList<>();
        for (String word : words) filters.add(tagWord(word) ? filter(registry, word) : null);
        return filters;
    }

    /** Whether an entry has every word in its text, or is in the tag where a word names one. */
    static <T> boolean matches(
            Holder<T> holder, String text, String[] words, List<Predicate<Holder<T>>> filters) {
        for (int i = 0; i < words.length; i++) {
            var tag = filters.get(i);
            if (tagWord(words[i]) ? tag != null && !tag.test(holder) : !text.contains(words[i]))
                return false;
        }
        return true;
    }

    /** The tags a word names exactly; a word without a namespace names it in any. */
    public static <T> List<TagKey<T>> resolve(Registry<T> registry, String word) {
        String query = word.substring(1).toLowerCase(Locale.ROOT);
        if (query.isEmpty() || Minecraft.getInstance().level == null) return List.of();
        try {
            return registry.listTagIds()
                    .filter(
                            key ->
                                    (query.contains(":")
                                                    ? key.location().toString()
                                                    : key.location().getPath())
                                            .equals(query))
                    .toList();
        } catch (IllegalStateException exception) {
            return List.of(); // Tags not bound yet.
        }
    }

    /** A tag to offer while typing: its name as search words use it, and how many it holds. */
    public record Suggestion(String name, int size) {}

    /**
     * Tags whose name contains the word after #, those starting with it first, then by name. Empty
     * outside a world.
     */
    public static <T> List<Suggestion> suggest(Registry<T> registry, String word, int limit) {
        String query = word.substring(1).toLowerCase(Locale.ROOT);
        if (Minecraft.getInstance().level == null) return List.of();
        try {
            return registry.getTags()
                    .map(tag -> new Suggestion(name(tag.key().location()), tag.size()))
                    .filter(tag -> tag.size() > 0 && tag.name().substring(1).contains(query))
                    .sorted(
                            Comparator.comparing(
                                            (Suggestion tag) ->
                                                    !tag.name().substring(1).startsWith(query))
                                    .thenComparing(Suggestion::name))
                    .limit(limit)
                    .toList();
        } catch (IllegalStateException exception) {
            return List.of();
        }
    }

    /** True for a word that searches tags. */
    public static boolean tagWord(String word) {
        return word.startsWith("#");
    }

    private static String name(Identifier id) {
        return "#" + (id.getNamespace().equals(Identifier.DEFAULT_NAMESPACE) ? id.getPath() : id);
    }
}
