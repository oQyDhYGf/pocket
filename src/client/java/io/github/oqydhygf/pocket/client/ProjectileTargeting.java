package io.github.oqydhygf.pocket.client;

import io.github.oqydhygf.pocket.config.PocketSettings;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class ProjectileTargeting {
    private ProjectileTargeting() {}

    public static boolean allows(Entity entity, Vec3 from, Vec3 to) {
        PocketSettings settings = PocketClient.settings();
        if (settings == null
                || !settings.projectileLimitEnabled.get()
                || !(entity instanceof Projectile)
                || !entity.isPickable()) return true;
        return intersectsWithinRange(
                entity.getBoundingBox().inflate(entity.getPickRadius()),
                from,
                to,
                settings.projectileRange.get());
    }

    public static boolean intersectsWithinRange(AABB box, Vec3 from, Vec3 to, double range) {
        // Zero must also reject a projectile whose inflated box contains the player's eyes.
        if (range <= 0) return false;
        if (box.contains(from)) return true;
        return box.clip(from, to)
                .map(hit -> from.distanceToSqr(hit) <= range * range)
                .orElse(false);
    }
}
