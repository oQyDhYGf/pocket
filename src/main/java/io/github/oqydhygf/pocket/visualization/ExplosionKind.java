package io.github.oqydhygf.pocket.visualization;

import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;

/** Servers running this mod report the kind; vanilla packets only identify wind bursts by sound. */
public enum ExplosionKind {
    TNT("tnt", UiText.mark("TNT"), EntityTypes.TNT),
    TNT_MINECART("tntMinecart", UiText.mark("TNT minecarts"), EntityTypes.TNT_MINECART),
    CREEPER("creeper", UiText.mark("Creepers"), EntityTypes.CREEPER),
    END_CRYSTAL("endCrystal", UiText.mark("End crystals"), EntityTypes.END_CRYSTAL),
    FIREBALL("fireball", UiText.mark("Fireballs"), EntityTypes.FIREBALL),
    WITHER(
            "wither",
            UiText.mark("Withers and wither skulls"),
            EntityTypes.WITHER,
            EntityTypes.WITHER_SKULL),
    WIND_CHARGE("windCharge", UiText.mark("Player wind charges"), EntityTypes.WIND_CHARGE),
    BREEZE_WIND_CHARGE(
            "breezeWindCharge", UiText.mark("Breeze wind charges"), EntityTypes.BREEZE_WIND_CHARGE),
    WIND_CHARGED("windCharged", UiText.mark("Wind-charged mob bursts")),
    OTHER("other", UiText.mark("Other / unknown explosions"));

    public final String key;
    public final String label;
    private final EntityType<?>[] types;

    ExplosionKind(String key, String label, EntityType<?>... types) {
        this.key = key;
        this.label = label;
        this.types = types;
    }

    /** Sources whose explosion point, relative to their position, is known. */
    public static boolean anchored(Entity source, ExplosionKind kind) {
        return kind != OTHER || source.getType() == EntityTypes.SULFUR_CUBE;
    }

    /**
     * Height of the explosion point above the source's position, per vanilla's explode calls: TNT
     * and sulfur cubes 1/16 of their height, withers their eyes, wind-charged mobs their middle,
     * everything else its feet.
     */
    public static double originOffset(Entity source, ExplosionKind kind) {
        if (kind == TNT || source.getType() == EntityTypes.SULFUR_CUBE)
            return source.getBbHeight() * 0.0625;
        if (kind == WIND_CHARGED) return source.getBbHeight() / 2;
        return source.getType() == EntityTypes.WITHER ? source.getEyeHeight() : 0;
    }

    public static ExplosionKind of(EntityType<?> type) {
        for (ExplosionKind kind : values())
            for (EntityType<?> candidate : kind.types) if (candidate == type) return kind;
        return OTHER;
    }
}
