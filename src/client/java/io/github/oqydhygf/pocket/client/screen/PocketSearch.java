package io.github.oqydhygf.pocket.client.screen;

import java.util.Arrays;
import java.util.Locale;

/** Space-separated search terms can match different parts of a name, ID or description. */
final class PocketSearch {
    private PocketSearch() {}

    static boolean matches(String query, String text) {
        String haystack = text.toLowerCase(Locale.ROOT);
        return Arrays.stream(query.toLowerCase(Locale.ROOT).strip().split("\\s+"))
                .allMatch(haystack::contains);
    }
}
