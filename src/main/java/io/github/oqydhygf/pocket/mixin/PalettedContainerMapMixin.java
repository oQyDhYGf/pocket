package io.github.oqydhygf.pocket.mixin;

import io.github.oqydhygf.pocket.map.PalettedContainerMapAccess;
import java.util.Arrays;
import java.util.function.ToIntFunction;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Reads all 4,096 entries through {@code get(int)}, resolving an ID only when the state differs
 * from the previous entry; a single-state section is resolved once.
 */
@Mixin(PalettedContainer.class)
public abstract class PalettedContainerMapMixin<T> implements PalettedContainerMapAccess {
    @Shadow
    public abstract int bitsPerEntry();

    @Shadow
    protected abstract T get(int index);

    @Override
    public boolean pocket$extractBlockStateIds(int[] out4096, ToIntFunction<Object> idOf) {
        if (bitsPerEntry() == 0) {
            int id = idOf.applyAsInt(get(0));
            Arrays.fill(out4096, id);
            return id != 0;
        }
        boolean any = false;
        Object last = null;
        int lastId = 0;
        for (int i = 0; i < out4096.length; i++) {
            T entry = get(i);
            if (entry != last) {
                last = entry;
                lastId = idOf.applyAsInt(entry);
            }
            out4096[i] = lastId;
            if (lastId != 0) any = true;
        }
        return any;
    }
}
