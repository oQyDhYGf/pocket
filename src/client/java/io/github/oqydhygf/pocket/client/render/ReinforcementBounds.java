package io.github.oqydhygf.pocket.client.render;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Inclusive block-cell regions for Zombie.hurtServer's independent offset samples. */
final class ReinforcementBounds {
    private static final int[][] INTERVALS = {{-40, -6}, {0, 1}, {7, 41}};

    private ReinforcementBounds() {}

    static List<AABB> of(Vec3 position) {
        double originX = Math.floor(position.x);
        double originY = Math.floor(position.y);
        double originZ = Math.floor(position.z);
        List<AABB> regions = new ArrayList<>(27);
        for (int[] x : INTERVALS)
            for (int[] y : INTERVALS)
                for (int[] z : INTERVALS)
                    regions.add(
                            new AABB(
                                    originX + x[0],
                                    originY + y[0],
                                    originZ + z[0],
                                    originX + x[1],
                                    originY + y[1],
                                    originZ + z[1]));
        return List.copyOf(regions);
    }
}
