package io.github.oqydhygf.pocket.mixin;

import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.EvokerFangs;
import net.minecraft.world.entity.projectile.Projectile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Keep a client-known owner UUID available after its entity leaves the loaded world. */
@Mixin({Projectile.class, AreaEffectCloud.class, EvokerFangs.class, PrimedTnt.class})
public interface EntityOwnerReferenceAccessor {
    @Accessor("owner")
    EntityReference<?> pocket$ownerReference();
}
