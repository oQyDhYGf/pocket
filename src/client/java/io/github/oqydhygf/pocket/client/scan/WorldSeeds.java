package io.github.oqydhygf.pocket.client.scan;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import io.github.oqydhygf.pocket.Pocket;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Tells apart worlds that share a server address or save folder, by the hash of the world's seed
 * that every server sends its players for biome blending. A proxy's lobby and the world behind it,
 * or a singleplayer world deleted and created again under the same name, then keep their own maps,
 * scans and waypoints.
 *
 * <p>The first seed seen under an address or folder keeps its plain key, so what was saved there
 * before worlds were told apart stays with it; any other seed gets a key of its own. Which seed
 * owns each plain key is kept in a small file, by the key's hash.
 */
public final class WorldSeeds {
    private final Path file;
    private final Consumer<String> warning;
    private Map<String, Long> owners;

    public WorldSeeds(Path file, Consumer<String> warning) {
        this.file = file;
        this.warning = warning;
    }

    /** The key for a world at {@code base} with this seed hash; 0 means the seed is unknown. */
    public synchronized String key(String base, long seed) {
        if (seed == 0) return base;
        Map<String, Long> owners = owners();
        String id = Pocket.sha256Hex(base);
        Long owner = owners.get(id);
        if (owner == null) {
            owners.put(id, seed);
            save();
            return base;
        }
        return owner == seed ? base : base + "|seed:" + Long.toHexString(seed);
    }

    private Map<String, Long> owners() {
        if (owners != null) return owners;
        owners = new HashMap<>();
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject json = JsonParser.parseString(text).getAsJsonObject();
            for (var entry : json.entrySet())
                owners.put(
                        entry.getKey(), Long.parseUnsignedLong(entry.getValue().getAsString(), 16));
        } catch (NoSuchFileException missing) {
            // Nothing seen yet.
        } catch (IOException | RuntimeException exception) {
            owners.clear();
            try {
                BrokenFileBackup.copy(file);
            } catch (IOException ignored) {
                // The warning below still says what happened.
            }
            warning.accept("Could not read " + file + " (" + exception.getMessage() + ")");
        }
        return owners;
    }

    private void save() {
        JsonObject json = new JsonObject();
        owners.forEach((id, seed) -> json.addProperty(id, Long.toHexString(seed)));
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        try {
            AtomicFiles.write(file, "world-seeds-", ".json.tmp", out -> out.write(bytes));
        } catch (IOException exception) {
            // Kept for this session; the next one claims the key again.
            warning.accept("Could not save " + file + " (" + exception.getMessage() + ")");
        }
    }
}
