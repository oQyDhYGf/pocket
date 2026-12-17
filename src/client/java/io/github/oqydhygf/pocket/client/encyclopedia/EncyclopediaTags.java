package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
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
     * Whether a search word such as {@code #logs} or {@code #minecraft:logs} names one of the tags,
     * in part. A lone # matches everything.
     */
    public static boolean matches(Holder<?> holder, String word) {
        String query = word.substring(1).toLowerCase(Locale.ROOT);
        if (query.isEmpty()) return true;
        if (Minecraft.getInstance().level == null) return false;
        try {
            return holder.tags()
                    .map(TagKey::location)
                    .anyMatch(
                            id ->
                                    (query.contains(":") ? id.toString() : id.getPath())
                                            .contains(query));
        } catch (IllegalStateException exception) {
            return false;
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
