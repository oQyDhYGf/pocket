package io.github.oqydhygf.pocket.client.command;

import java.util.ArrayList;
import java.util.List;

/** Small syntax helpers that respect quotes and nested brackets in selector and item text. */
public final class CommandText {
    private CommandText() {}

    /**
     * Index of the bracket that closes {@code text.charAt(open)}, or -1 when it is unbalanced.
     * Quoted strings and nested {}, [] and () pairs are skipped.
     */
    public static int closing(String text, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                if (--depth == 0) return i;
                if (depth < 0) return -1;
            }
        }
        return -1;
    }

    /** Splits on separators outside quotes and brackets; returns null for unbalanced text. */
    public static List<String> splitTopLevel(String text, char separator) {
        List<String> parts = new ArrayList<>();
        int depth = 0, start = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                if (--depth < 0) return null;
            } else if (c == separator && depth == 0) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        if (depth != 0 || quote != 0) return null;
        parts.add(text.substring(start));
        return parts;
    }

    /** Brigadier's unquoted-string alphabet. */
    public static boolean unquotedAllowed(char c) {
        return c >= '0' && c <= '9'
                || c >= 'A' && c <= 'Z'
                || c >= 'a' && c <= 'z'
                || c == '_'
                || c == '-'
                || c == '.'
                || c == '+';
    }

    /** Leaves simple words alone and double-quotes everything else, as Brigadier reads strings. */
    public static String quoteIfNeeded(String value) {
        if (!value.isEmpty() && value.chars().allMatch(c -> unquotedAllowed((char) c)))
            return value;
        return quote(value);
    }

    public static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /** Reverses {@link #quote} for double or single quotes; other text is returned unchanged. */
    public static String unquote(String value) {
        if (value.length() < 2) return value;
        char first = value.charAt(0);
        if ((first != '"' && first != '\'') || value.charAt(value.length() - 1) != first)
            return value;
        StringBuilder result = new StringBuilder();
        for (int i = 1; i < value.length() - 1; i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length() - 1) c = value.charAt(++i);
            result.append(c);
        }
        return result.toString();
    }

    /** Selector ranges: equal bounds collapse to one value and missing bounds stay open. */
    public static String range(String min, String max) {
        min = min.strip();
        max = max.strip();
        if (min.isEmpty() && max.isEmpty()) return "";
        if (min.equals(max)) return min;
        return min + ".." + max;
    }

    /** Returns {min, max}; a single value is both bounds. */
    public static String[] splitRange(String value) {
        int separator = value.indexOf("..");
        if (separator < 0) return new String[] {value.strip(), value.strip()};
        return new String[] {
            value.substring(0, separator).strip(), value.substring(separator + 2).strip()
        };
    }

    public static String replace(String text, int start, int end, String replacement) {
        return text.substring(0, start) + replacement + text.substring(end);
    }
}
