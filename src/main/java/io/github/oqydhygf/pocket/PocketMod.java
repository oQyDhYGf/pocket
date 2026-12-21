package io.github.oqydhygf.pocket;

import io.github.oqydhygf.pocket.loot.LootService;
import io.github.oqydhygf.pocket.map.MapServerService;
import io.github.oqydhygf.pocket.map.SurfaceData;
import io.github.oqydhygf.pocket.sync.ServerSync;
import io.github.oqydhygf.pocket.waypoint.WaypointServerService;
import net.fabricmc.api.ModInitializer;

/** Runs on dedicated and integrated servers, so installed servers report exact data. */
public final class PocketMod implements ModInitializer {
    @Override
    public void onInitialize() {
        ServerSync.register();
        LootService.register();
        MapServerService.register();
        WaypointServerService.register();
        SurfaceData.forgetStatesOnRenumbering();
    }
}
