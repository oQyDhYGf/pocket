package io.github.oqydhygf.pocket.client.data;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

/**
 * Cached parser for comma-separated entity type filter settings (defaulting to {@code minecraft:}).
 */
public final class EntityTypeFilter {
    private String previous;
    private Set<String> types = Set.of();

    public void update(String filter) {
        if (filter.equals(previous)) return;
        previous = filter;
        types =
                Arrays.stream(filter.split(","))
                        .map(String::strip)
                        .filter(id -> !id.isEmpty())
                        .map(id -> id.contains(":") ? id : "minecraft:" + id)
                        .collect(Collectors.toUnmodifiableSet());
    }

    public boolean isEmpty() {
        return types.isEmpty();
    }

    public boolean includes(String typeId) {
        return types.isEmpty() || types.contains(typeId);
    }

    public boolean contains(Entity entity) {
        return types.contains(typeId(entity.getType()));
    }

    public boolean matches(Entity entity) {
        return includes(typeId(entity.getType()));
    }

    public static String typeId(EntityType<?> type) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
    }
}
