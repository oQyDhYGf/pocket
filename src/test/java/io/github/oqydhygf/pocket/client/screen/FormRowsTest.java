package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class FormRowsTest {
    private static boolean useful(String label, String tooltip) {
        return FormRows.useful(
                Component.literal(label), tooltip == null ? null : Component.literal(tooltip));
    }

    @Test
    void tooltipsThatRepeatTheLabelOrItsIdAreHidden() {
        assertFalse(useful("Max durability", "Max durability"));
        assertFalse(useful("Max durability", "max_durability"));
        assertFalse(useful("Glint", " glint. "));
        assertFalse(useful("Glint", null));
        assertFalse(useful("Glint", "  "));
    }

    @Test
    void tooltipsThatExplainShow() {
        assertTrue(useful("Glint", "Draws the enchantment shimmer."));
        assertTrue(useful("Count", "How many items to give, up to 99."));
    }

    @Test
    void nonLatinTooltipsAreComparedByTheirLetters() {
        assertTrue(useful("耐久度", "物品损坏前可以使用的次数。"));
        assertFalse(useful("耐久度", "耐久度"));
        assertTrue(useful("Прочность", "Сколько раз можно использовать предмет."));
        assertFalse(useful("Прочность", "прочность"));
        assertTrue(useful("التوهج", "يرسم بريق السحر."));
    }

    @Test
    void symbolOnlyTooltipsAreComparedAsWritten() {
        assertTrue(useful("Arrow", "→"));
        assertFalse(useful("→", "→"));
    }
}
