package io.github.oqydhygf.pocket.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One reset can be undone without overwriting values edited after that reset. */
public final class SettingsUndo {
    private record Change(String before, String after) {}

    private final Map<Setting<?>, Change> changes = new LinkedHashMap<>();

    public void reset(List<Setting<?>> settings) {
        changes.clear();
        for (Setting<?> setting : settings) {
            String before = setting.displayValue();
            setting.reset();
            String after = setting.displayValue();
            if (!before.equals(after)) changes.put(setting, new Change(before, after));
        }
    }

    /** Forgets the last reset, so it can no longer be undone. */
    public void clear() {
        changes.clear();
    }

    public boolean available() {
        return !changes.isEmpty();
    }

    public void restore() {
        changes.forEach(
                (setting, change) -> {
                    if (setting.displayValue().equals(change.after()))
                        setting.edit(change.before());
                });
        changes.clear();
    }
}
