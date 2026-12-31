package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.command.EntityDataFields;
import io.github.oqydhygf.pocket.client.command.OptionalData;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.jspecify.annotations.Nullable;

/** The block entity a block item places: which fields it has, and how an item carries them. */
final class BlockItemData {
    private BlockItemData() {}

    /** The block entity this very stack would place, or null when its block has none. */
    private static @Nullable BlockEntity placed(ItemStack stack, HolderLookup.Provider registries) {
        if (!(stack.getItem() instanceof BlockItem item)
                || !(item.getBlock() instanceof EntityBlock block)) return null;
        try {
            BlockEntity entity =
                    block.newBlockEntity(BlockPos.ZERO, item.getBlock().defaultBlockState());
            if (entity == null) return null;
            var data = stack.get(DataComponents.BLOCK_ENTITY_DATA);
            if (data != null && data.type() == entity.getType()) data.loadInto(entity, registries);
            entity.applyComponentsFromItemStack(stack);
            return entity;
        } catch (RuntimeException exception) {
            // Some block entities cannot exist outside a world.
            return null;
        }
    }

    private static CompoundTag saved(BlockEntity entity, HolderLookup.Provider registries) {
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
        entity.saveCustomOnly(output);
        return output.buildResult();
    }

    static List<EntityDataFields.Field> fields(ItemStack stack, HolderLookup.Provider registries) {
        BlockEntity entity = placed(stack, registries);
        if (entity == null) return List.of();
        try {
            return EntityDataFields.fields(saved(entity, registries), OptionalData.of(entity));
        } catch (RuntimeException exception) {
            return List.of();
        }
    }

    /**
     * Writes changed fields to the stack. Placing a block fills some fields from the item's own
     * components, such as a container's items, and ignores them in the block entity data; those are
     * set as components, like when picking a block with its data.
     */
    // Only the block entity knows which of its fields the item's components stand for.
    @SuppressWarnings("deprecation")
    static void apply(ItemStack stack, Map<String, Tag> data, HolderLookup.Provider registries) {
        BlockEntity before = placed(stack, registries), after = placed(stack, registries);
        if (before == null || after == null) return;
        CompoundTag changes = new CompoundTag();
        try {
            CompoundTag saved = saved(before, registries);
            data.forEach(
                    (key, value) -> {
                        if (!value.equals(saved.get(key))) changes.put(key, value);
                    });
            if (changes.isEmpty()) return;
            saved.merge(changes);
            after.loadCustomOnly(
                    TagValueInput.create(ProblemReporter.DISCARDING, registries, saved));
            var old = before.collectComponents();
            var components = after.collectComponents();
            for (var component : components)
                if (!Objects.equals(old.get(component.type()), component.value()))
                    copy(component.type(), components.get(component.type()), stack);
            for (var type : old.keySet()) if (!components.has(type)) stack.remove(type);
        } catch (RuntimeException exception) {
            // The data is still being typed or does not fit; leave the item as it was.
            return;
        }
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
        CompoundTag rest = output.buildResult();
        var own = stack.get(DataComponents.BLOCK_ENTITY_DATA);
        if (own != null) rest.merge(own.copyTagWithoutId());
        changes.keySet().forEach(key -> rest.put(key, changes.get(key)));
        after.removeComponentsFromTag(output);
        if (rest.isEmpty()) stack.remove(DataComponents.BLOCK_ENTITY_DATA);
        else stack.set(DataComponents.BLOCK_ENTITY_DATA, TypedEntityData.of(after.getType(), rest));
    }

    @SuppressWarnings("unchecked")
    private static <T> void copy(DataComponentType<T> type, Object value, ItemStack stack) {
        stack.set(type, (T) value);
    }
}
