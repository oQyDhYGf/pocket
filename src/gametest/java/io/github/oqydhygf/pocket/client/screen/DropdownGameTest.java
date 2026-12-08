package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** The flat dropdown rows must retain native keyboard, scrolling and dismissal behavior. */
@SuppressWarnings("UnstableApiUsage")
final class DropdownGameTest {
    static void verify(ClientGameTestContext context) {
        try {
            context.getInput().resizeWindow(640, 480);
            var parent = context.computeOnClient(client -> new Fixture(false));
            context.setScreen(() -> parent);
            context.clickScreenButton("Option 01");
            context.waitForScreen(CategoryDropdownScreen.class);
            context.getInput().pressKey(GLFW.GLFW_KEY_DOWN);
            context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
            context.waitForScreen(Fixture.class);
            context.runOnClient(
                    client -> {
                        check(
                                parent.value.equals("Option 02"),
                                "Arrow keys and Enter must select a flat dropdown row");
                        check(
                                parent.getFocused() instanceof Button button
                                        && button.getMessage().getString().equals("Option 02"),
                                "Selection must restore focus to the rebuilt dropdown anchor");
                    });
            context.clickScreenButton("Option 02");
            context.waitForScreen(CategoryDropdownScreen.class);
            context.getInput().resizeWindow(1280, 720);
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
            context.waitForScreen(Fixture.class);
            context.runOnClient(
                    client ->
                            check(
                                    parent.value.equals("Option 02"),
                                    "Escape must dismiss without changing the selection"));
            context.clickScreenButton("Option 02");
            context.waitForScreen(CategoryDropdownScreen.class);
            context.getInput().setCursorPos(0, 0);
            context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
            context.waitForScreen(Fixture.class);
            context.runOnClient(
                    client ->
                            check(
                                    parent.value.equals("Option 02"),
                                    "Outside clicks must dismiss without selecting a row"));
            context.clickScreenButton("Option 02");
            context.waitForScreen(CategoryDropdownScreen.class);
            context.runOnClient(
                    client -> {
                        var list = list(client.gui.screen());
                        list.mouseScrolled(list.getX() + 1, list.getY() + 1, 0, -4);
                        check(
                                list.scrollAmount() > 0,
                                "Mouse-wheel scrolling must work on flat rows");
                    });
            clickButton(context, "Option 40");
            context.waitForScreen(Fixture.class);
            context.runOnClient(
                    client ->
                            check(
                                    parent.value.equals("Option 40"),
                                    "The last row in a long menu must remain reachable"));
            var bottom = context.computeOnClient(client -> new Fixture(true));
            context.setScreen(() -> bottom);
            context.clickScreenButton("Option 01");
            context.waitForScreen(CategoryDropdownScreen.class);
            context.getInput().resizeWindow(640, 480);
            context.runOnClient(
                    client -> {
                        checkLayout(client.gui.screen());
                        check(
                                list(client.gui.screen()).getBottom() <= bottom.anchor.getY(),
                                "A dropdown near the footer must open above its anchor and fit after resizing");
                    });
            context.takeScreenshot("pocket-dropdown-open-above");
            context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        } finally {
            context.setScreen(() -> null);
            context.getInput().resizeWindow(1280, 720);
        }
    }

    private static ContainerObjectSelectionList<?> list(Screen screen) {
        return (ContainerObjectSelectionList<?>)
                screen.children().stream()
                        .filter(ContainerObjectSelectionList.class::isInstance)
                        .findFirst()
                        .orElseThrow();
    }

    private static final class Fixture extends Screen {
        private final boolean bottom;
        private final List<String> values =
                IntStream.rangeClosed(1, 40)
                        .mapToObj(index -> String.format(Locale.ROOT, "Option %02d", index))
                        .toList();
        private String value = "Option 01";
        private Button anchor;

        Fixture(boolean bottom) {
            super(Component.literal("Dropdown fixture"));
            this.bottom = bottom;
        }

        @Override
        protected void init() {
            anchor =
                    addRenderableWidget(
                            CategoryDropdownScreen.button(
                                    this,
                                    "Options",
                                    values,
                                    value,
                                    selected -> value = selected,
                                    20,
                                    bottom ? height - 50 : 30,
                                    140));
        }
    }
}
