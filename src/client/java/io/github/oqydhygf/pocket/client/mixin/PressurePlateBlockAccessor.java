package io.github.oqydhygf.pocket.client.mixin;

import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BasePressurePlateBlock.class)
public interface PressurePlateBlockAccessor {
    @Accessor("TOUCH_AABB")
    static AABB pocket$touchAabb() {
        throw new AssertionError("Mixin accessor was not applied");
    }

    @Accessor("type")
    BlockSetType pocket$blockSetType();
}
