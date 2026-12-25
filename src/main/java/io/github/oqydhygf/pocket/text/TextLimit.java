package io.github.oqydhygf.pocket.text;

/** Cuts text to a length limit. */
public final class TextLimit {
    private TextLimit() {}

    /** At most {@code max} characters of the text, never half of one such as an emoji. */
    public static String cut(String text, int max) {
        if (text.length() <= max) return text;
        if (max > 0
                && Character.isHighSurrogate(text.charAt(max - 1))
                && Character.isLowSurrogate(text.charAt(max))) max--;
        return text.substring(0, max);
    }
}
