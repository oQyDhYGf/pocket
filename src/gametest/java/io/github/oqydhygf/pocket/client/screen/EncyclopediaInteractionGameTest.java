package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.PropertyFilter;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import java.util.Comparator;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.lwjgl.glfw.GLFW;

public final class EncyclopediaInteractionGameTest {
    private static BlockEncyclopediaScreen screen(net.minecraft.client.Minecraft client) {
        return (BlockEncyclopediaScreen) client.gui.screen();
    }

    private static void waitIndexed(ClientGameTestContext context) {
        context.waitFor(client -> screen(client).indexingComplete());
    }

    public static void verify(ClientGameTestContext context) {
        context.setScreen(() -> new BlockEncyclopediaScreen(null));
        waitIndexed(context);
        context.runOnClient(
                client -> GameTestSupport.search(client.gui.screen()).setValue("redstone_torch"));
        waitIndexed(context);
        context.runOnClient(
                client -> screen(client).openRow(screen(client).shownRows().getFirst()));
        clickPlainText(context);
        context.getInput().pressKey(GLFW.GLFW_KEY_DOWN);
        context.waitTick();
        context.runOnClient(
                client -> {
                    GuiEventListener focused = client.gui.screen().getFocused();
                    while (focused instanceof ContainerEventHandler container
                            && container.getFocused() != null) focused = container.getFocused();
                    check(
                            focused instanceof AbstractWidget
                                    && !(focused instanceof ContainerEventHandler)
                                    && !(focused instanceof ReadableText),
                            "An arrow key after clicking plain text must move to a control");
                });
        // Jumping between sections keeps working while the clicked row still holds list focus.
        clickPlainText(context);
        GameTestSupport.jumpToSection(context, "Shape");
        context.waitTick();
        context.runOnClient(client -> focus(client.gui.screen(), "lit:"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        boolean first =
                context.computeOnClient(
                        client ->
                                screen(client)
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .getValue(BlockStateProperties.LIT));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        boolean second =
                context.computeOnClient(
                        client ->
                                screen(client)
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .getValue(BlockStateProperties.LIT));
        check(
                !first && second,
                "Repeated keyboard activation must cycle the current state each time");
        context.runOnClient(
                client -> {
                    Screen screen = client.gui.screen();
                    var list = (ContainerObjectSelectionList<?>) screen.getFocused();
                    check(
                            list.children().contains(list.getFocused()),
                            "Keyboard focus must belong to the current list");
                    GameTestSupport.search(screen).setValue("torch");
                    screen(client).setSort(BlockMetric.HEIGHT, false);
                });
        waitIndexed(context);
        GameTestSupport.clickButton(context, "Soul Torch");
        String before =
                context.computeOnClient(client -> screen(client).selectedBlock().entry().id());
        context.runOnClient(
                client -> {
                    screen(client).setSort(BlockMetric.HARDNESS, true);
                    check(
                            before.equals(screen(client).selectedBlock().entry().id()),
                            "Changing sort must preserve the selected block");
                    screen(client).setSort(null, false);
                    GameTestSupport.search(client.gui.screen()).setValue("wool");
                });
        waitIndexed(context);
        context.runOnClient(client -> focus(client.gui.screen(), "Wool (16)"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                hasButton(client.gui.screen(), "Red Wool"),
                                "Keyboard activation must expand the family"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                !hasButton(client.gui.screen(), "Red Wool"),
                                "Focus must follow the family row and permit keyboard collapse"));
        context.runOnClient(
                client -> {
                    var screen = screen(client);
                    screen.setFilter(BlockMetric.LIGHT, new PropertyFilter(null, 1.0, null));
                    screen.setFilter(BlockMetric.HARDNESS, new PropertyFilter(null, null, 5.0));
                });
        waitIndexed(context);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-filter-chips");
        // The × at a chip's end removes it; the rest of the chip edits it.
        double[] remove =
                context.computeOnClient(
                        client -> {
                            var chip =
                                    client.gui.screen().children().stream()
                                            .filter(PropertyChip.class::isInstance)
                                            .map(PropertyChip.class::cast)
                                            .filter(
                                                    widget ->
                                                            widget.getMessage()
                                                                    .getString()
                                                                    .startsWith(
                                                                            BlockMetric.LIGHT
                                                                                    .label()))
                                            .findFirst()
                                            .orElseThrow();
                            var window = client.getWindow();
                            return new double[] {
                                (chip.getRight() - 5.0)
                                        * window.getScreenWidth()
                                        / window.getGuiScaledWidth(),
                                (chip.getY() + 9.0)
                                        * window.getScreenHeight()
                                        / window.getGuiScaledHeight()
                            };
                        });
        context.getInput().setCursorPos(remove[0], remove[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.getInput().setCursorPos(0, 0);
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    var filters = screen(client).filters();
                    check(
                            !filters.containsKey(BlockMetric.LIGHT)
                                    && filters.containsKey(BlockMetric.HARDNESS),
                            "Removing a chip must preserve other filters");
                    check(
                            GameTestSupport.search(client.gui.screen()).getValue().equals("wool"),
                            "Removing a chip must preserve the block search");
                });
        context.getInput().resizeWindow(640, 480);
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-filter-chips-minimum");
        context.clickScreenButton("×");
        waitIndexed(context);
        context.runOnClient(
                client -> {
                    check(
                            GameTestSupport.search(client.gui.screen()).getValue().isEmpty(),
                            "Clear search must clear the text");
                    check(
                            screen(client).filters().containsKey(BlockMetric.HARDNESS),
                            "Clear search must keep the filters");
                });
        context.getInput().resizeWindow(1280, 720);
        context.setScreen(() -> null);
    }

    private static boolean hasButton(Screen screen, String label) {
        return GameTestSupport.controls(screen).stream()
                .anyMatch(
                        widget ->
                                widget instanceof Button
                                        && widget.getMessage().getString().equals(label));
    }

    /**
     * Plain text refuses focus, so clicking it leaves its row focused with no focused control;
     * arrow keys and rebuilding the details from that state once crashed.
     */
    private static void clickPlainText(ClientGameTestContext context) {
        // Small windows leave the details short; bring the first plain text below the top in.
        context.runOnClient(
                client -> {
                    PocketList details =
                            client.gui.screen().children().stream()
                                    .filter(PocketList.class::isInstance)
                                    .map(PocketList.class::cast)
                                    .filter(list -> list.visible)
                                    .max(Comparator.comparingInt(PocketList::getX))
                                    .orElseThrow();
                    for (var row : details.children())
                        for (var widget : row.children())
                            if (widget instanceof ReadableText text
                                    && text.getY() >= details.getY()) {
                                details.setScrollAmount(
                                        details.scrollAmount() + text.getY() - details.getY());
                                return;
                            }
                });
        context.waitTick();
        double[] point =
                context.computeOnClient(
                        client -> {
                            Screen screen = client.gui.screen();
                            // The details pane sits to the right of the catalog.
                            PocketList details =
                                    screen.children().stream()
                                            .filter(PocketList.class::isInstance)
                                            .map(PocketList.class::cast)
                                            .filter(list -> list.visible)
                                            .max(Comparator.comparingInt(PocketList::getX))
                                            .orElseThrow();
                            for (var row : details.children())
                                for (var widget : row.children())
                                    if (widget instanceof ReadableText text
                                            && text.getY() >= details.getY()
                                            && text.getBottom() <= details.getBottom()) {
                                        var window = client.getWindow();
                                        return new double[] {
                                            (text.getX() + 2.0)
                                                    * window.getScreenWidth()
                                                    / window.getGuiScaledWidth(),
                                            (text.getY() + 2.0)
                                                    * window.getScreenHeight()
                                                    / window.getGuiScaledHeight()
                                        };
                                    }
                            throw new AssertionError("Missing plain text in the block details");
                        });
        context.getInput().setCursorPos(point[0], point[1]);
        context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        context.waitTick();
        context.getInput().setCursorPos(0, 0);
        context.runOnClient(
                client -> {
                    var list = (PocketList) client.gui.screen().getFocused();
                    check(
                            list.getFocused() != null && list.getFocused().getFocused() == null,
                            "Clicking plain text must focus its row without focusing a control");
                });
    }

    private static void focus(Screen screen, String prefix) {
        boolean[] found = {false};
        for (var child : screen.children())
            if (child instanceof ContainerObjectSelectionList<?> list)
                for (var row : list.children())
                    row.visitWidgets(
                            widget -> {
                                if (widget instanceof Button button
                                        && button.getMessage().getString().startsWith(prefix)) {
                                    screen.setFocused(list);
                                    list.setFocused(row);
                                    row.setFocused(button);
                                    found[0] = true;
                                }
                            });
        check(found[0], "Missing keyboard fixture: " + prefix);
    }
}
