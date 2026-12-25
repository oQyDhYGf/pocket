package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.config.Setting;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.narration.ScreenNarrationCollector;
import org.lwjgl.glfw.GLFW;

/** Sidebar navigation, context help, and translated/RTL validation layouts. */
final class NavigationAndLocaleGameTest {
    static void verify(ClientGameTestContext context) {
        context.getInput().resizeWindow(1280, 720);
        context.setScreen(() -> new PocketSettingsScreen(null, PocketClient.settings()));
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    checkLayout(screen);
                    var categories =
                            (ContainerObjectSelectionList<?>)
                                    screen.children().stream()
                                            .filter(
                                                    child ->
                                                            child
                                                                            instanceof
                                                                            ContainerObjectSelectionList<
                                                                                            ?>
                                                                                    list
                                                                    && list.children().stream()
                                                                            .anyMatch(
                                                                                    row ->
                                                                                            row
                                                                                                    .children()
                                                                                                    .stream()
                                                                                                    .anyMatch(
                                                                                                            widget ->
                                                                                                                    widget
                                                                                                                                    instanceof
                                                                                                                                    Button
                                                                                                                                            button
                                                                                                                            && button.getMessage()
                                                                                                                                    .getString()
                                                                                                                                    .equals(
                                                                                                                                            "All settings"))))
                                            .findFirst()
                                            .orElseThrow();
                    categories
                            .children()
                            .forEach(
                                    row ->
                                            row.visitWidgets(
                                                    widget ->
                                                            check(
                                                                    widget.getY()
                                                                                    >= categories
                                                                                            .getY()
                                                                            && widget.getBottom()
                                                                                    <= categories
                                                                                            .getBottom(),
                                                                    "Every built-in category must be visible without sidebar scrolling")));
                });
        clickButton(context, "Ranges");
        context.runOnClient(client -> search(client.gui.screen()).setValue("unmatched"));
        context.clickScreenButton("Sections");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.takeScreenshot("pocket-dropdown-sections");
        clickButton(context, "Entities / Breeze");
        context.waitForScreen(PocketSettingsScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            search(client.gui.screen()).getValue().isEmpty(),
                            "Section navigation must clear the search");
                    check(
                            controls(client.gui.screen()).stream()
                                    .anyMatch(
                                            widget ->
                                                    widget instanceof Button
                                                            && widget.getMessage()
                                                                    .getString()
                                                                    .equals("▾ Breeze")),
                            "Section navigation must expand the chosen mob");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("pocket-redesign-section-navigation");
        context.setScreen(() -> new BlockEncyclopediaScreen(null));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        var encyclopedia = context.computeOnClient(client -> client.gui.screen());
        context.clickScreenButton("?");
        context.waitForScreen(InfoPopupScreen.class);
        context.runOnClient(
                client ->
                        check(
                                client.gui
                                        .screen()
                                        .getNarrationMessage()
                                        .getString()
                                        .contains(
                                                "Isolated block with air neighbors, no block entity or entity context. Live-world values may differ. One block = 16 px."),
                                "Activating context help must open its complete narrated explanation"));
        context.clickScreenButton("Done");
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() == encyclopedia,
                                "Context help must return to the encyclopedia"));
        for (boolean rtl : new boolean[] {false, true}) {
            context.getInput().resizeWindow(640, 480);
            Map<String, String> messages =
                    rtl
                            ? Map.of(
                                    "Audit color",
                                    "لون العرض",
                                    "Red",
                                    "الأحمر",
                                    "%s: enter 0–255. Using %s.",
                                    "%s: أدخل رقماً بين صفر ومئتين وخمسة وخمسين. القيمة الحالية %s. يمكنك تعديل الرقم أو اختيار لون من لوحة الألوان. هذه رسالة طويلة لاختبار القراءة والتمرير باستخدام لوحة المفاتيح. تظل القيمة الصحيحة السابقة مستخدمة حتى يتم إدخال رقم صحيح. استخدم مفاتيح الأسهم لقراءة بقية الشرح ثم عد إلى الحقل لتعديل الرقم. يمكنك أيضاً إعادة ضبط اللون إلى قيمته الافتراضية أو اختيار أحد الألوان الموجودة في اللوحة.")
                            : Map.of(
                                    "Audit color",
                                    "Expanded color configuration title for layout verification",
                                    "Red",
                                    "Expanded red channel",
                                    "%s: enter 0–255. Using %s.",
                                    "%s needs a whole number from 0 to 255. The last valid value, %s, remains active. Correct the entry or choose a palette color. This longer translated explanation must stay readable without covering Reset or Done, and scrolling must reveal the rest of the message.");
            withTranslations(
                    messages,
                    rtl,
                    () -> {
                        var color =
                                Setting.color(
                                        "audit.color", "Audit", "Audit color", "", 0xFF123456);
                        context.setScreen(() -> new ColorPickerScreen(null, color));
                        context.runOnClient(
                                client -> {
                                    topField(
                                                    client.gui.screen(),
                                                    rtl ? "الأحمر" : "Expanded red channel")
                                            .setValue("999");
                                    var feedback =
                                            (ValidationFeedback)
                                                    client.gui.screen().children().stream()
                                                            .filter(
                                                                    ValidationFeedback.class
                                                                            ::isInstance)
                                                            .findFirst()
                                                            .orElseThrow();
                                    client.gui.screen().setFocused(feedback);
                                    var narration = new ScreenNarrationCollector();
                                    narration.update(feedback::updateNarration);
                                    check(
                                            narration
                                                    .collectNarrationText(false)
                                                    .contains(
                                                            rtl
                                                                    ? "الأحمر"
                                                                    : "Expanded red channel"),
                                            "Expanded and RTL validation must retain the full explanation for narration");
                                    check(
                                            color.get() == 0xFF123456,
                                            "Translated validation must retain the last valid color");
                                    checkLayout(client.gui.screen());
                                    check(
                                            client.font
                                                            .split(
                                                                    feedback.getMessage(),
                                                                    feedback.getWidth() - 12)
                                                            .size()
                                                    > 3,
                                            "The translation fixture must need scrolling");
                                });
                        context.getInput().pressKey(GLFW.GLFW_KEY_END);
                        context.takeScreenshot(
                                rtl
                                        ? "pocket-redesign-color-rtl"
                                        : "pocket-redesign-color-expanded");
                        context.clickScreenButton("Done");
                    });
        }
        context.setScreen(() -> null);
        context.getInput().resizeWindow(1280, 720);
    }
}
