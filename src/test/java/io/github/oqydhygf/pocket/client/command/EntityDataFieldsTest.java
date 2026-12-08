package io.github.oqydhygf.pocket.client.command;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.client.command.EntityDataFields.Kind;
import java.util.List;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.Test;

class EntityDataFieldsTest {
    @Test
    void showsTheEntitysOwnFieldsAndHidesBookkeeping() {
        CompoundTag saved = new CompoundTag();
        saved.putString("id", "minecraft:creeper");
        saved.put("UUID", new IntArrayTag(new int[] {1, 2, 3, 4}));
        saved.putShort("Air", (short) 300);
        saved.putBoolean("powered", false);
        saved.putShort("Fuse", (short) 30);
        saved.putByte("ExplosionRadius", (byte) 3);
        saved.putString("variant", "minecraft:temperate");
        saved.put("Brain", new CompoundTag());
        var fields = EntityDataFields.fields(saved);
        assertEquals(
                List.of("variant", "powered", "ExplosionRadius", "Fuse"),
                fields.stream().map(EntityDataFields.Field::key).toList());
        assertEquals(
                List.of(Kind.TEXT, Kind.TOGGLE, Kind.NUMBER, Kind.NUMBER),
                fields.stream().map(EntityDataFields.Field::kind).toList());
    }

    @Test
    void numericBytesStayNumbersEvenAtZeroOrOne() {
        CompoundTag saved = new CompoundTag();
        saved.putByte("Color", (byte) 0);
        saved.putByte("pickup", (byte) 1);
        saved.putBoolean("Sheared", false);
        assertEquals(
                List.of(Kind.TOGGLE, Kind.NUMBER, Kind.NUMBER),
                EntityDataFields.fields(saved).stream().map(EntityDataFields.Field::kind).toList(),
                "Wool color and pickup rule are numbers, not switches");
    }

    @Test
    void labelsReadLikeWords() {
        assertEquals("Charged", EntityDataFields.label("powered"));
        assertEquals("Explosion radius", EntityDataFields.label("ExplosionRadius"));
        assertEquals("Sound variant", EntityDataFields.label("sound_variant"));
        assertEquals("Can duplicate", EntityDataFields.label("CanDuplicate"));
        assertEquals("Ticks since song", EntityDataFields.label("ticks_since_song"));
    }

    @Test
    void typedTextKeepsTheOriginalTagType() {
        assertEquals(
                ShortTag.valueOf((short) 60),
                EntityDataFields.parse(ShortTag.valueOf((short) 30), "60"));
        assertEquals(
                ByteTag.valueOf((byte) 7),
                EntityDataFields.parse(ByteTag.valueOf((byte) 3), " 7 "));
        assertEquals(FloatTag.valueOf(2.5F), EntityDataFields.parse(FloatTag.valueOf(1), "2.5"));
        assertEquals(
                StringTag.valueOf("abc"), EntityDataFields.parse(StringTag.valueOf(""), "abc"));
        assertNull(
                EntityDataFields.parse(ByteTag.valueOf((byte) 3), "300"),
                "Out of range for a byte");
        assertNull(EntityDataFields.parse(IntTag.valueOf(1), "x"));
        assertNull(EntityDataFields.parse(IntTag.valueOf(1), ""));
        assertNull(EntityDataFields.parse(FloatTag.valueOf(1), "NaN"), "SNBT has no NaN");
        assertNull(EntityDataFields.parse(DoubleTag.valueOf(1), "Infinity"));
    }

    @Test
    void numbersDisplayWithoutNoise() {
        assertEquals("20", EntityDataFields.display(FloatTag.valueOf(20)));
        assertEquals("0.25", EntityDataFields.display(DoubleTag.valueOf(0.25)));
        assertEquals("30", EntityDataFields.display(ShortTag.valueOf((short) 30)));
        assertEquals("0.3", EntityDataFields.display(FloatTag.valueOf(0.3F)));
        assertEquals(
                "minecraft:cold", EntityDataFields.display(StringTag.valueOf("minecraft:cold")));
    }
}
