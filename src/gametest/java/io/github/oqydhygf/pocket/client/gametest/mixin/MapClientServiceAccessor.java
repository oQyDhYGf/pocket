package io.github.oqydhygf.pocket.client.gametest.mixin;

import io.github.oqydhygf.pocket.client.map.MapClientService;
import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets tests forget when chunks were last checked, so they are checked again at once. */
@Mixin(MapClientService.class)
public interface MapClientServiceAccessor {
    @Accessor("checkedAtMillis")
    Map<String, Long2LongLinkedOpenHashMap> pocketTest$checkedAt();

    @Accessor("minimapOwnsViewport")
    boolean pocketTest$minimapOwnsViewport();
}
