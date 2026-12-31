package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.animal.cow.MushroomCow;
import net.minecraft.world.entity.animal.equine.AbstractChestedHorse;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.PatrollingMonster;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.illager.Vindicator;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.entity.projectile.EvokerFangs;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ShulkerBullet;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;

/**
 * Fields the game reads but leaves out of saved data until they are set, such as a projectile's
 * owner. Each comes with an example value, or the game's own fallback, of the type it is saved as.
 */
public final class OptionalData {
    private static final String ENTITY = "[I;0,0,0,0]", POSITION = "[I;0,0,0]";
    private static final String ITEM = "{}", BLOCK = "{}";

    private OptionalData() {}

    public static CompoundTag of(Entity entity) {
        CompoundTag tag = new CompoundTag();
        add(tag, "Tags", "[\"my_tag\"]");
        add(tag, "data", "{key:1}");
        add(tag, "TicksFrozen", "0");
        add(tag, "HasVisualFire", "0b");
        if (entity instanceof Leashable) add(tag, "leash", POSITION);
        if (entity instanceof Mob) {
            add(tag, "DeathLootTable", "\"\"");
            add(tag, "DeathLootTableSeed", "0L");
            add(tag, "drop_chances", "{mainhand:1f}");
            add(tag, "home_pos", POSITION);
            add(tag, "home_radius", "0");
        }
        if (entity instanceof LivingEntity) living(tag, entity);
        if (entity instanceof Projectile
                || entity instanceof EvokerFangs
                || entity instanceof AreaEffectCloud
                || entity instanceof ItemEntity
                || entity instanceof TamableAnimal
                || entity instanceof AbstractHorse) add(tag, "Owner", ENTITY);
        if (entity instanceof Vex || entity instanceof PrimedTnt) add(tag, "owner", ENTITY);
        if (entity instanceof Projectile) add(tag, "LeftOwner", "0b");
        if (entity instanceof AbstractArrow) {
            add(tag, "weapon", ITEM);
            add(tag, "inBlockState", BLOCK);
        }
        if (entity instanceof ShulkerBullet) {
            add(tag, "Target", ENTITY);
            add(tag, "Dir", "0b");
        }
        if (entity instanceof AreaEffectCloud) {
            add(tag, "potion_contents", "{potion:\"poison\"}");
            add(tag, "potion_duration_scale", "1f");
            add(tag, "custom_particle", "{type:\"flame\"}");
        }
        if (entity instanceof ItemEntity) {
            add(tag, "Item", ITEM);
            add(tag, "Thrower", ENTITY);
        }
        if (entity instanceof ItemFrame) add(tag, "Item", ITEM);
        if (entity instanceof FallingBlockEntity) add(tag, "TileEntityData", "{Items:[]}");
        if (entity instanceof PrimedTnt || entity instanceof MinecartTNT)
            add(tag, "explosion_power", "4f");
        if (entity instanceof MinecartTNT) add(tag, "explosion_speed_factor", "1f");
        if (entity instanceof AbstractMinecart) {
            add(tag, "DisplayState", BLOCK);
            add(tag, "DisplayOffset", "6");
        }
        if (entity instanceof ContainerEntity) lootTable(tag);
        if (entity instanceof EndCrystal) add(tag, "beam_target", POSITION);
        if (entity instanceof Display) add(tag, "brightness", "{block:15,sky:15}");
        if (entity instanceof Display.ItemDisplay) add(tag, "item", ITEM);
        return tag;
    }

    private static void living(CompoundTag tag, Entity entity) {
        if (entity instanceof NeutralMob) add(tag, "angry_at", ENTITY);
        if (entity instanceof Animal) add(tag, "LoveCause", ENTITY);
        if (entity instanceof AbstractChestedHorse)
            add(tag, "Items", "[{Slot:0b,id:\"stone\",count:1}]");
        if (entity instanceof Bee) {
            add(tag, "hive_pos", POSITION);
            add(tag, "flower_pos", POSITION);
        }
        if (entity instanceof MushroomCow)
            add(tag, "stew_effects", "[{id:\"speed\",duration:100}]");
        if (entity instanceof Vex) {
            add(tag, "bound_pos", POSITION);
            add(tag, "life_ticks", "0");
        }
        if (entity instanceof ZombieVillager) add(tag, "ConversionPlayer", ENTITY);
        if (entity instanceof AbstractVillager || entity instanceof ZombieVillager)
            add(
                    tag,
                    "Offers",
                    "{Recipes:[{buy:{id:\"emerald\",count:1},sell:{id:\"stone\",count:1}}]}");
        if (entity instanceof Villager) add(tag, "AssignProfessionWhenSpawned", "0b");
        if (entity instanceof WanderingTrader) add(tag, "wander_target", POSITION);
        if (entity instanceof PatrollingMonster) add(tag, "patrol_target", POSITION);
        if (entity instanceof Vindicator) add(tag, "Johnny", "0b");
        if (entity instanceof EnderMan) add(tag, "carriedBlockState", BLOCK);
        if (entity instanceof Phantom) add(tag, "anchor_pos", POSITION);
        if (entity instanceof Mannequin) {
            add(tag, "description", "\"\"");
            add(tag, "hide_description", "0b");
        }
    }

    public static CompoundTag of(BlockEntity entity) {
        CompoundTag tag = new CompoundTag();
        if (entity instanceof BaseContainerBlockEntity) add(tag, "lock", "{items:\"stick\"}");
        if (entity instanceof RandomizableContainerBlockEntity
                || entity instanceof DecoratedPotBlockEntity
                || entity instanceof BrushableBlockEntity) lootTable(tag);
        if (entity instanceof DecoratedPotBlockEntity || entity instanceof BrushableBlockEntity)
            add(tag, "item", ITEM);
        if (entity instanceof DecoratedPotBlockEntity)
            add(tag, "sherds", "[\"brick\",\"brick\",\"brick\",\"brick\"]");
        if (entity instanceof SkullBlockEntity) {
            add(tag, "profile", "{name:\"Steve\"}");
            add(tag, "note_block_sound", "\"\"");
        }
        if (entity instanceof BannerBlockEntity)
            add(tag, "patterns", "[{pattern:\"creeper\",color:\"red\"}]");
        if (entity instanceof BeaconBlockEntity) {
            add(tag, "primary_effect", "\"\"");
            add(tag, "secondary_effect", "\"\"");
        }
        if (entity instanceof LecternBlockEntity) {
            add(tag, "Book", ITEM);
            add(tag, "Page", "0");
        }
        if (entity instanceof JukeboxBlockEntity) add(tag, "RecordItem", ITEM);
        if (entity instanceof SpawnerBlockEntity) add(tag, "SpawnData", "{entity:{id:\"zombie\"}}");
        return tag;
    }

    private static void lootTable(CompoundTag tag) {
        add(tag, "LootTable", "\"\"");
        add(tag, "LootTableSeed", "0L");
    }

    private static void add(CompoundTag tag, String key, String example) {
        try {
            tag.merge(TagParser.parseCompoundFully("{" + key + ":" + example + "}"));
        } catch (CommandSyntaxException exception) {
            throw new IllegalArgumentException(key, exception);
        }
    }
}
