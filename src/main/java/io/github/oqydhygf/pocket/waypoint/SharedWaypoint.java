package io.github.oqydhygf.pocket.waypoint;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.resources.Identifier;
import net.minecraft.util.StringUtil;
import org.jspecify.annotations.Nullable;

/**
 * Shared waypoint model, validation, and sanitization used by both the server and client. Local
 * visibility is intentionally excluded because hiding a shared waypoint is strictly per player.
 */
public record SharedWaypoint(
        UUID id,
        String name,
        String dimension,
        int x,
        int y,
        int z,
        int color,
        long createdAt,
        UUID ownerId,
        String ownerName,
        long revision) {
    /** Eight distinct, readable marker colors handed out in turn to new waypoints. */
    public static final int[] PALETTE = {
        0xFFE5686B,
        0xFF5AB0F0,
        0xFF7DD08F,
        0xFFEBB352,
        0xFFC77DE8,
        0xFF4FD1C5,
        0xFFF08A4B,
        0xFFF2F2F3
    };

    public static final int DEFAULT_COLOR = PALETTE[0];

    /** Largest X or Z accepted anywhere (the game's own coordinate limit). */
    public static final int MAX_HORIZONTAL = 30_000_000;

    /** Largest Y accepted anywhere, far beyond any build height. */
    public static final int MAX_VERTICAL = 20_000;

    public static final int MAX_NAME_LENGTH = 48;
    public static final int MAX_OWNER_NAME_LENGTH = 32;

    /**
     * Bounds dimension IDs sent over the waypoint sync protocol so a full snapshot of {@code 2048}
     * waypoints always stays below Minecraft's 1 MiB clientbound custom payload limit.
     */
    public static final int MAX_SYNC_DIMENSION_LENGTH = 128;

    public static final String UNKNOWN_OWNER = "Unknown";

    public SharedWaypoint {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(ownerId, "ownerId");
        name = sanitizeName(name);
        ownerName = sanitizeOwnerName(ownerName);
        color = opaqueColor(color);
        if (revision < 0L) throw new IllegalArgumentException("revision must not be negative");
    }

    /**
     * Drops formatting codes and control characters that chat refuses (including the section sign)
     * and caps the name without splitting a surrogate pair. Blank names fall back to "Waypoint".
     */
    public static String sanitizeName(@Nullable String name) {
        return sanitizeText(name, MAX_NAME_LENGTH, UiText.text("Waypoint"));
    }

    /** Sanitizes and caps a waypoint owner's display name. */
    public static String sanitizeOwnerName(@Nullable String ownerName) {
        return sanitizeText(ownerName, MAX_OWNER_NAME_LENGTH, UNKNOWN_OWNER);
    }

    private static String sanitizeText(@Nullable String text, int maxLength, String fallback) {
        if (text != null) text = StringUtil.filterText(StringUtil.stripColor(text));
        text = text == null || text.isBlank() ? fallback : text.strip();
        if (text.length() > maxLength) {
            int cut =
                    Character.isHighSurrogate(text.charAt(maxLength - 1))
                            ? maxLength - 1
                            : maxLength;
            text = text.substring(0, cut);
        }
        return text;
    }

    public static int opaqueColor(int color) {
        return color | 0xFF000000;
    }

    /** Whether a position is inside the coordinates the game allows. */
    public static boolean inWorld(int x, int y, int z) {
        return x >= -MAX_HORIZONTAL
                && x <= MAX_HORIZONTAL
                && z >= -MAX_HORIZONTAL
                && z <= MAX_HORIZONTAL
                && y >= -MAX_VERTICAL
                && y <= MAX_VERTICAL;
    }

    /**
     * A dimension id in its full form ({@code foo} becomes {@code minecraft:foo}), or null when the
     * text is not one. Ids with empty, {@code .} or {@code ..} parts are refused too: no dimension
     * uses them, and dimension ids end up in commands and file names.
     */
    public static @Nullable String dimensionId(@Nullable String text) {
        Identifier id = text == null ? null : Identifier.tryParse(text);
        if (id == null) return null;
        for (String part : (id.getNamespace() + "/" + id.getPath()).split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return null;
        }
        return id.toString();
    }

    /**
     * A valid dimension id within {@link #MAX_SYNC_DIMENSION_LENGTH}, or null when unsuitable for
     * network sync.
     */
    public static @Nullable String syncDimensionId(@Nullable String text) {
        String id = dimensionId(text);
        return id != null && id.length() <= MAX_SYNC_DIMENSION_LENGTH ? id : null;
    }

    /** Parses a canonical 36-character UUID string, returning null for any other text. */
    public static @Nullable UUID parseUuid(@Nullable String text) {
        if (text == null || text.length() != 36) return null;
        try {
            UUID parsed = UUID.fromString(text);
            return parsed.toString().equalsIgnoreCase(text) ? parsed : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    /** Parses a 6-digit RGB hex color string (with optional leading {@code #}), or null. */
    public static @Nullable Integer parseHexColor(@Nullable String text) {
        if (text == null) return null;
        String digits = text.startsWith("#") ? text.substring(1) : text;
        if (digits.length() != 6) return null;
        for (int i = 0; i < 6; i++) {
            char c = digits.charAt(i);
            boolean hex =
                    (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return null;
        }
        return opaqueColor(Integer.parseInt(digits, 16));
    }

    public static String formatHexColor(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
    }

    /**
     * The character a waypoint's marker shows: the first letter or digit of its name, in capitals
     * ("Pond" is P, "2nd base" is 2), or ? when it has none.
     */
    public static String symbolOf(String name) {
        for (int i = 0; i < name.length(); ) {
            int c = name.codePointAt(i);
            if (Character.isLetterOrDigit(c)) {
                return new String(Character.toChars(c)).toUpperCase(Locale.ROOT);
            }
            i += Character.charCount(c);
        }
        return "?";
    }
}
