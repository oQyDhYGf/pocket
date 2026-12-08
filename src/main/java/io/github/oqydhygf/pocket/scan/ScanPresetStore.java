package io.github.oqydhygf.pocket.scan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Global search expressions. Tags stay symbolic so each run uses the current world's tags. */
public final class ScanPresetStore {
    public static final int MAX_QUERY_LENGTH = 8192;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path path;
    private final Consumer<String> warning;
    private final Predicate<String> reservedName;
    private Map<String, String> presets = Map.of();
    private boolean needsBackup;

    public ScanPresetStore(Path path, Consumer<String> warning) {
        this(path, warning, name -> false);
    }

    public ScanPresetStore(Path path, Consumer<String> warning, Predicate<String> reservedName) {
        this.path = path;
        this.warning = warning;
        this.reservedName = reservedName;
    }

    public Map<String, String> presets() {
        return presets;
    }

    public void load() {
        presets = Map.of();
        needsBackup = false;
        if (Files.notExists(path)) return;
        try (var reader = Files.newBufferedReader(path)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            Map<String, String> loaded = new TreeMap<>();
            for (var entry : json.entrySet()) {
                try {
                    if (!entry.getValue().isJsonPrimitive()
                            || !entry.getValue().getAsJsonPrimitive().isString())
                        throw new IllegalArgumentException("Expected a search expression");
                    String query = entry.getValue().getAsString();
                    validate(entry.getKey(), query);
                    loaded.put(entry.getKey(), query);
                } catch (IllegalArgumentException exception) {
                    needsBackup = true;
                    warning.accept("Invalid scan preset '" + entry.getKey() + "'; ignoring it.");
                }
            }
            presets = Collections.unmodifiableMap(loaded);
        } catch (IOException | RuntimeException exception) {
            needsBackup = true;
            warning.accept("Could not read " + path + ": " + exception.getMessage());
        }
    }

    public static boolean validName(String name) {
        return name != null && name.matches("[a-z0-9._-]{1,64}") && !name.equals("list");
    }

    /**
     * Registry conflicts apply to writes, keeping older conflicting presets available to rename.
     */
    public boolean canUseName(String name) {
        return validName(name) && !reservedName.test(name);
    }

    private void validateWrite(String name, String query) {
        validate(name, query);
        if (!canUseName(name))
            throw new IllegalArgumentException("Preset name conflicts with a block or tag");
    }

    private static void validate(String name, String query) {
        if (!validName(name)) throw new IllegalArgumentException("Invalid scan preset name");
        if (query == null
                || query.isBlank()
                || query.length() > MAX_QUERY_LENGTH
                || query.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid scan preset query");
    }

    /** Create or replace a preset; failed writes leave both the old file and memory unchanged. */
    public boolean save(String name, String query) {
        validateWrite(name, query);
        Map<String, String> updated = new TreeMap<>(presets);
        updated.put(name, query);
        return commit(updated);
    }

    /**
     * Editing a name and its expression is one disk operation, preserving the old preset on
     * failure.
     */
    public boolean rename(String previousName, String name, String query) {
        validateWrite(name, query);
        if (!presets.containsKey(previousName))
            throw new IllegalArgumentException("The original scan preset no longer exists");
        if (!previousName.equals(name) && presets.containsKey(name))
            throw new IllegalArgumentException("A scan preset with this name already exists");
        Map<String, String> updated = new TreeMap<>(presets);
        updated.remove(previousName);
        updated.put(name, query);
        return commit(updated);
    }

    public boolean delete(String name) {
        if (!presets.containsKey(name)) return false;
        Map<String, String> updated = new TreeMap<>(presets);
        updated.remove(name);
        return commit(updated);
    }

    private boolean commit(Map<String, String> updated) {
        try {
            if (needsBackup && Files.exists(path)) BrokenFileBackup.copy(path);
            needsBackup = false;
            JsonObject json = new JsonObject();
            updated.forEach(json::addProperty);
            byte[] text =
                    (GSON.toJson(json) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(path, "pocket-presets-", ".json.tmp", out -> out.write(text));
            presets = Collections.unmodifiableMap(updated);
            return true;
        } catch (IOException exception) {
            warning.accept("Could not save " + path + ": " + exception.getMessage());
            return false;
        }
    }
}
