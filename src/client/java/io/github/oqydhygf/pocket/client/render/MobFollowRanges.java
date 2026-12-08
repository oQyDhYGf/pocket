package io.github.oqydhygf.pocket.client.render;

import io.github.oqydhygf.pocket.client.sync.ServerData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** FOLLOW_RANGE is not syncable in vanilla; servers running this mod report the real value. */
final class MobFollowRanges {
    private final ServerData server;

    MobFollowRanges(ServerData server) {
        this.server = server;
    }

    double get(Entity entity) {
        if (!(entity instanceof LivingEntity living)) return 0;
        var details = server.details(entity);
        return details != null && !Double.isNaN(details.followRange())
                ? details.followRange()
                : living.getAttributeValue(Attributes.FOLLOW_RANGE);
    }
}
