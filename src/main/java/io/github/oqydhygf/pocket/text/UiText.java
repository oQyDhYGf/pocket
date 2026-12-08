package io.github.oqydhygf.pocket.text;

import java.util.IllegalFormatException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** UI text: the English string is both the fallback and the source of its translation key. */
public final class UiText {
    private static final int KEY_CACHE_LIMIT = 2048;

    /**
     * Recently used keys. Least recently used ones make room, so dynamic text passed through here
     * by mistake cannot crowd out the fixed text drawn every frame.
     */
    private static final Map<String, String> KEYS =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > KEY_CACHE_LIMIT;
                }
            };

    private UiText() {}

    /** Declares a template whose arguments are translated when the metadata is displayed. */
    public record Message(String fallback, List<Object> arguments) {
        public Message {
            Objects.requireNonNull(fallback);
            arguments = List.copyOf(arguments);
        }

        public String text() {
            if (arguments.isEmpty()) return UiText.text(fallback);
            Object[] values =
                    arguments.stream()
                            .map(value -> value instanceof Message message ? message.text() : value)
                            .toArray();
            return UiText.format(fallback, values);
        }
    }

    public static Message message(String fallback, Object... arguments) {
        return new Message(fallback, List.of(arguments));
    }

    /** Declares reusable English text without translating a stable identifier. */
    public static String mark(String fallback) {
        return fallback;
    }

    /** The catalog key for English text; scripts/update_translations.py computes the same. */
    public static String key(String english) {
        synchronized (KEYS) {
            String cached = KEYS.get(english);
            if (cached != null) return cached;
        }
        String key =
                "pocket.text."
                        + slug(english)
                        + "."
                        + Integer.toUnsignedString(english.hashCode(), 16);
        synchronized (KEYS) {
            KEYS.put(english, key);
        }
        return key;
    }

    /** Whether {@code english}'s key is cached (for tests). */
    static boolean cached(String english) {
        synchronized (KEYS) {
            return KEYS.containsKey(english);
        }
    }

    /**
     * Lowercase ASCII letters and digits, with each run of anything else between them as one
     * underscore, cut to 60 characters. Same as the regex version in update_translations.py.
     */
    private static String slug(String english) {
        String lower = english.toLowerCase(Locale.ROOT);
        StringBuilder slug = new StringBuilder(lower.length());
        boolean gap = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                if (gap && !slug.isEmpty()) slug.append('_');
                gap = false;
                slug.append(c);
            } else {
                gap = true;
            }
        }
        return slug.length() > 60 ? slug.substring(0, 60) : slug.toString();
    }

    public static String text(String english) {
        return Language.getInstance().getOrDefault(key(english), english);
    }

    /** A resource-pack translation with mismatched placeholders falls back to the English text. */
    public static String format(String english, Object... values) {
        String template = text(english);
        try {
            return String.format(Locale.ROOT, template, values);
        } catch (IllegalFormatException exception) {
            if (template.equals(english)) throw exception;
            return String.format(Locale.ROOT, english, values);
        }
    }

    public static MutableComponent component(String english, Object... values) {
        return Component.translatableWithFallback(key(english), english, values);
    }
}
