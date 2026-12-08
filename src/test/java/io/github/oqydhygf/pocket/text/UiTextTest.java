package io.github.oqydhygf.pocket.text;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class UiTextTest {
    private final Language original = Language.getInstance();

    @AfterEach
    void restore() {
        Language.inject(original);
    }

    private static void translate(Map<String, String> english) {
        Map<String, String> byKey = new HashMap<>();
        english.forEach((fallback, translation) -> byKey.put(UiText.key(fallback), translation));
        Language.inject(
                new Language() {
                    @Override
                    public String getOrDefault(String key, String defaultValue) {
                        return byKey.getOrDefault(key, defaultValue);
                    }

                    @Override
                    public boolean has(String key) {
                        return byKey.containsKey(key);
                    }

                    @Override
                    public boolean isDefaultRightToLeft() {
                        return false;
                    }

                    @Override
                    public FormattedCharSequence getVisualOrder(FormattedText text) {
                        return FormattedCharSequence.EMPTY;
                    }
                });
    }

    @Test
    void keysMatchTheCatalog() throws Exception {
        JsonObject catalog;
        try (var reader =
                new InputStreamReader(
                        UiTextTest.class.getResourceAsStream("/assets/pocket/lang/en_us.json"),
                        StandardCharsets.UTF_8)) {
            catalog = JsonParser.parseReader(reader).getAsJsonObject();
        }
        int checked = 0;
        for (var entry : catalog.entrySet()) {
            if (!entry.getKey().startsWith("pocket.text.")) continue;
            assertEquals(entry.getKey(), UiText.key(entry.getValue().getAsString()));
            checked++;
        }
        assertTrue(checked > 500, "checked " + checked);
    }

    @Test
    void keySlugsMatchTheTranslationScript() {
        // Expected values computed by key() in scripts/update_translations.py.
        assertEquals("pocket.text..0", UiText.key(""));
        assertEquals("pocket.text.hello_world.79fadc69", UiText.key("  Hello,  World!  "));
        assertEquals("pocket.text.s_s_s.d437a844", UiText.key("%s/%s (%s%%)"));
        assertEquals("pocket.text.n_c_d_caf.9d14c8c", UiText.key("Ünïcödé café"));
        assertEquals(
                "pocket.text." + "a".repeat(59) + "_.8ff9fc46",
                UiText.key("a".repeat(59) + " b c"));
    }

    @Test
    void recentlyUsedKeysStayCachedPastTheLimit() {
        String hot = "Hot label drawn every frame";
        UiText.key(hot);
        for (int i = 0; i < 10_000; i++) {
            UiText.key("Dynamic value " + i);
            if (i % 100 == 0) UiText.key(hot);
        }
        assertTrue(UiText.cached(hot), "Frequently used text keeps its cached key");
        assertTrue(UiText.cached("Dynamic value 9999"), "New text is still cached");
        assertFalse(UiText.cached("Dynamic value 0"), "Old dynamic text makes room");
    }

    @Test
    void formatUsesTheTranslation() {
        translate(Map.of("Exposed: %s/%s (%s%%)", "Exponiert: %s/%s (%s %%)"));
        assertEquals(
                "Exponiert: 3/8 (37.5 %)", UiText.format("Exposed: %s/%s (%s%%)", 3, 8, "37.5"));
    }

    @Test
    void translationWithBadPlaceholdersFallsBackToEnglish() {
        translate(Map.of("Exposed: %s/%s (%s%%)", "Exponiert: %d/%s (%s%)"));
        assertEquals(
                "Exposed: 3/8 (37.5%)", UiText.format("Exposed: %s/%s (%s%%)", "3", 8, "37.5"));
    }
}
