package io.github.oqydhygf.pocket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Pocket {
    public static final String MOD_ID = "pocket";

    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private Pocket() {}

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    /**
     * The mod's folder in the game's config folder ({@code config/pocket}), holding everything it
     * saves: settings, scan presets, saved scans, maps, waypoints and the server's map settings.
     */
    public static Path configDir() {
        return FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
    }

    /** Lowercase SHA-256 hex digest of UTF-8 text (full 64 hex chars). */
    public static String sha256Hex(String text) {
        return sha256Hex(text, 32);
    }

    /** Lowercase SHA-256 hex digest of UTF-8 text, truncated to the first {@code bytes} bytes. */
    public static String sha256Hex(String text, int bytes) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
