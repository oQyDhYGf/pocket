package io.github.oqydhygf.pocket.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oqydhygf.pocket.AtomicFiles;
import io.github.oqydhygf.pocket.BrokenFileBackup;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

public final class ConfigStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path path;
    private final Consumer<String> warning;
    private final Map<String, Setting<?>> settings = new LinkedHashMap<>();
    // What the file holds, so an unchanged save leaves it alone.
    private JsonObject saved = new JsonObject();
    private boolean writable = true;
    private String lastFailure;
    private boolean needsReplacement;

    public ConfigStore(Path path, Consumer<String> warning) {
        this.path = path;
        this.warning = warning;
    }

    public <T> Setting<T> register(Setting<T> setting) {
        if (settings.putIfAbsent(setting.key(), setting) != null) {
            throw new IllegalArgumentException("Duplicate setting: " + setting.key());
        }
        return setting;
    }

    public List<Setting<?>> settings() {
        return List.copyOf(settings.values());
    }

    public void load() {
        settings.values().forEach(Setting::reset);
        saved = new JsonObject();
        writable = true;
        needsReplacement = false;
        lastFailure = null;
        if (Files.notExists(path)) return;
        try (Reader reader = Files.newBufferedReader(path)) {
            saved = JsonParser.parseReader(reader).getAsJsonObject();
            for (Setting<?> setting : settings.values()) {
                if (!saved.has(setting.key())) continue;
                try {
                    setting.read(saved.get(setting.key()), true);
                } catch (RuntimeException exception) {
                    warning.accept("Invalid setting '" + setting.key() + "'; using its default.");
                }
            }
        } catch (IOException | RuntimeException exception) {
            needsReplacement = true;
            warning.accept("Could not read " + path + ": " + exception.getMessage());
            writable = backupOriginal();
        }
    }

    private boolean backupOriginal() {
        if (Files.notExists(path)) return true;
        try {
            BrokenFileBackup.copy(path);
            return true;
        } catch (IOException backupException) {
            warning.accept(
                    "Could not back up the config; saving is disabled to preserve the original.");
            return false;
        }
    }

    /** Why the last save failed, for display; null after a successful save. */
    public String lastFailure() {
        return lastFailure;
    }

    public boolean save() {
        if (!writable) {
            if (!backupOriginal()) {
                lastFailure = "the unreadable settings file could not be backed up first";
                return false;
            }
            writable = true;
        }
        try {
            JsonObject json = new JsonObject();
            settings.values().forEach(setting -> json.add(setting.key(), setting.write()));
            if (!needsReplacement && Files.isRegularFile(path) && json.equals(saved)) {
                lastFailure = null;
                return true;
            }
            byte[] text =
                    (GSON.toJson(json) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
            AtomicFiles.write(path, "pocket-", ".json.tmp", out -> out.write(text));
            saved = json;
            needsReplacement = false;
            lastFailure = null;
            return true;
        } catch (IOException exception) {
            warning.accept("Could not save " + path + ": " + exception.getMessage());
            lastFailure =
                    exception instanceof AccessDeniedException
                            ? "access denied to " + exception.getMessage()
                            : Objects.toString(
                                    exception.getMessage(), exception.getClass().getSimpleName());
            return false;
        }
    }
}
