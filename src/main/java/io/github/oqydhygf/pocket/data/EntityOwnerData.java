package io.github.oqydhygf.pocket.data;

import io.github.oqydhygf.pocket.mixin.EntityOwnerReferenceAccessor;
import io.github.oqydhygf.pocket.mixin.ItemOwnerAccessor;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TraceableEntity;

/** A detached snapshot; no server entity or mutable owner reference crosses threads. */
public record EntityOwnerData(UUID id, String name) {
    public static final EntityOwnerData NONE = new EntityOwnerData(null, null);

    public static boolean supported(Entity entity) {
        return entity instanceof OwnableEntity || entity instanceof TraceableEntity;
    }

    public static EntityOwnerData read(Entity entity) {
        if (entity instanceof ItemOwnerAccessor item) return resolve(entity, item.pocket$ownerId());
        EntityReference<?> reference =
                entity instanceof OwnableEntity ownable
                        ? ownable.getOwnerReference()
                        : entity instanceof EntityOwnerReferenceAccessor accessor
                                ? accessor.pocket$ownerReference()
                                : null;
        Entity owner =
                entity instanceof OwnableEntity ownable
                        ? ownable.getOwner()
                        : entity instanceof TraceableEntity traceable ? traceable.getOwner() : null;
        UUID id = reference != null ? reference.getUUID() : owner == null ? null : owner.getUUID();
        if (id == null) return NONE;
        return owner != null && id.equals(owner.getUUID())
                ? new EntityOwnerData(id, owner.getDisplayName().getString())
                : resolve(entity, id);
    }

    public static EntityOwnerData fromTag(Entity entity, CompoundTag tag) {
        if (tag == null) return NONE;
        UUID id =
                tag.read("Owner", UUIDUtil.CODEC)
                        .or(() -> tag.read("owner", UUIDUtil.CODEC))
                        .orElse(null);
        return resolve(entity, id);
    }

    private static EntityOwnerData resolve(Entity entity, UUID id) {
        if (id == null) return NONE;
        Entity owner = entity.level().getEntityInAnyDimension(id);
        return new EntityOwnerData(id, owner == null ? null : owner.getDisplayName().getString());
    }
}
