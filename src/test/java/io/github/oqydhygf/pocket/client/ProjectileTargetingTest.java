package io.github.oqydhygf.pocket.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class ProjectileTargetingTest {
    @Test
    void zeroRejectsEvenAnOverlappingProjectile() {
        AABB box = new AABB(-1, -1, -1, 1, 1, 1);
        assertFalse(
                ProjectileTargeting.intersectsWithinRange(box, Vec3.ZERO, new Vec3(10, 0, 0), 0));
        assertTrue(
                ProjectileTargeting.intersectsWithinRange(box, Vec3.ZERO, new Vec3(10, 0, 0), 0.1));
    }

    @Test
    void rangeUsesTheHitSurfaceRatherThanTheEntityCenter() {
        AABB box = new AABB(2, -1, -1, 4, 1, 1);
        Vec3 end = new Vec3(10, 0, 0);
        assertFalse(ProjectileTargeting.intersectsWithinRange(box, Vec3.ZERO, end, 1.99));
        assertTrue(ProjectileTargeting.intersectsWithinRange(box, Vec3.ZERO, end, 2));
        assertTrue(ProjectileTargeting.intersectsWithinRange(box, Vec3.ZERO, end, 2.5));
    }

    @Test
    void aNearbyEntityOutsideTheRayIsIgnored() {
        assertFalse(
                ProjectileTargeting.intersectsWithinRange(
                        new AABB(1, 2, -1, 2, 3, 1), Vec3.ZERO, new Vec3(10, 0, 0), 64));
    }
}
