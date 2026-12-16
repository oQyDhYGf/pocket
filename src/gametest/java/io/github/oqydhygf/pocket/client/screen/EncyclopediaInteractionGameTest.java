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
    public static void verify(ClientGameTestContext context) {
        context.setScreen(() -> new BlockEncyclopediaScreen(null));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client -> GameTestSupport.search(client.gui.screen()).setValue("redstone_torch"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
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
        // Switching tabs rebuilds the details while the clicked row still holds list focus.
        clickPlainText(context);
        context.clickScreenButton("Shape");
        context.waitTick();
        context.runOnClient(client -> focus(client.gui.screen(), "lit:"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        boolean first =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .state()
                                        .getValue(BlockStateProperties.LIT));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        boolean second =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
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
                });
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.clickScreenButton("Sort");
        context.waitForScreen(BlockFilterScreen.class);
        GameTestSupport.clickButton(context, "Height");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        GameTestSupport.clickButton(context, "Soul Torch");
        String before =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .entry()
                                        .id());
        context.clickScreenButton("Sort");
        context.waitForScreen(BlockFilterScreen.class);
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        String after =
                context.computeOnClient(
                        client ->
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .entry()
                                        .id());
        check(before.equals(after), "Cancelling Sort must preserve the selected block");
        context.clickScreenButton("Sort");
        context.waitForScreen(BlockFilterScreen.class);
        GameTestSupport.clickButton(context, "Hardness");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.runOnClient(
                client ->
                        check(
                                before.equals(
                                        ((BlockEncyclopediaScreen) client.gui.screen())
                                                .selectedBlock()
                                                .entry()
                                                .id()),
                                "Changing sort must preserve the selected block"));
        context.clickScreenButton("Sort");
        context.waitForScreen(BlockFilterScreen.class);
        context.clickScreenButton("Name");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.runOnClient(client -> GameTestSupport.search(client.gui.screen()).setValue("wool"));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(client -> focus(client.gui.screen(), "▸ Wool (16)"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                GameTestSupport.controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("▾ Wool (16)")),
                                "Keyboard activation must expand the family"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                GameTestSupport.controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .equals("▸ Wool (16)")),
                                "Focus must follow the family heading and permit keyboard collapse"));
        context.clickScreenButton("Filters (0)");
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(
                client -> {
                    var list =
                            (ContainerObjectSelectionList<?>)
                                    client.gui.screen().children().stream()
                                            .filter(ContainerObjectSelectionList.class::isInstance)
                                            .findFirst()
                                            .orElseThrow();
                    list.setScrollAmount(100);
                    check(list.scrollAmount() == 100, "Scroll fixture must have enough rows");
                });
        context.clickScreenButton("All");
        context.waitForScreen(CategoryDropdownScreen.class);
        context.takeScreenshot("pocket-dropdown-filters");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(BlockFilterScreen.class);
        context.runOnClient(
                client -> {
                    var list =
                            (ContainerObjectSelectionList<?>)
                                    client.gui.screen().children().stream()
                                            .filter(ContainerObjectSelectionList.class::isInstance)
                                            .findFirst()
                                            .orElseThrow();
                    check(
                            list.scrollAmount() == 100,
                            "Cancelling a category dropdown must preserve filter scroll");
                });
        context.clickScreenButton("Done");
        context.waitForScreen(BlockEncyclopediaScreen.class);
        context.runOnClient(
                client -> {
                    var screen = (BlockEncyclopediaScreen) client.gui.screen();
                    screen.filters().put(BlockMetric.LIGHT, new PropertyFilter(null, 1.0, null));
                    screen.filters().put(BlockMetric.HARDNESS, new PropertyFilter(null, null, 5.0));
                    screen.filtersChanged();
                });
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.takeScreenshot("block-encyclopedia-filter-chips");
        GameTestSupport.clickButton(context, "Light level: ≥ 1 ×");
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client -> {
                    var filters = ((BlockEncyclopediaScreen) client.gui.screen()).filters();
                    check(
                            !filters.containsKey(BlockMetric.LIGHT)
                                    && filters.containsKey(BlockMetric.HARDNESS),
                            "Removing a chip must preserve other filters");
                    check(
                            GameTestSupport.search(client.gui.screen()).getValue().equals("wool"),
                            "Removing a chip must preserve the block search");
                });
        context.getInput().resizeWindow(640, 480);
        context.clickScreenButton("List");
        context.runOnClient(client -> GameTestSupport.checkLayout(client.gui.screen()));
        context.runOnClient(
                client -> {
                    var chips =
                            (FilterChips)
                                    client.gui.screen().children().stream()
                                            .filter(FilterChips.class::isInstance)
                                            .findFirst()
                                            .orElseThrow();
                    chips.children()
                            .forEach(
                                    row ->
                                            row.visitWidgets(
                                                    widget ->
                                                            check(
                                                                    widget.getY() >= chips.getY()
                                                                            && widget.getBottom()
                                                                                    <= chips
                                                                                            .getBottom(),
                                                                    "A single filter chip must fit completely in its panel")));
                });
        context.takeScreenshot("block-encyclopedia-filter-chips-minimum");
        context.clickScreenButton("×");
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.runOnClient(
                client ->
                        check(
                                GameTestSupport.search(client.gui.screen()).getValue().isEmpty(),
                                "Clear search must preserve active filters while clearing text"));
        context.getInput().resizeWindow(1280, 720);
        context.setScreen(() -> null);
    }

    /**
     * Plain text refuses focus, so clicking it leaves its row focused with no focused control;
     * arrow keys and rebuilding the details from that state once crashed.
     */
    private static void clickPlainText(ClientGameTestContext context) {
        double[] point =
                context.computeOnClient(
                        client -> {
                            Screen screen = client.gui.screen();
                            // The details pane sits to the right of the catalog.
                            PocketList details =
                                    screen.children().stream()
                                            .filter(PocketList.class::isInstance)
                                            .map(PocketList.class::cast)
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
