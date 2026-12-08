package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Picks one item or entity from a searchable grid, for equipment slots and passengers. */
final class EntryPickerScreen extends Screen {
    private final Screen parent;
    private final Supplier<List<GiveSummonCatalog.Entry>> entries;
    private final Consumer<GiveSummonCatalog.Entry> choose;
    private List<GiveSummonCatalog.Entry> all = List.of();
    private EditBox search;
    private SlotGrid grid;
    private String query = "";
    private int left, panel;

    EntryPickerScreen(
            Screen parent,
            Component title,
            Supplier<List<GiveSummonCatalog.Entry>> entries,
            Consumer<GiveSummonCatalog.Entry> choose) {
        super(title);
        this.parent = parent;
        this.entries = entries;
        this.choose = choose;
    }

    static EntryPickerScreen items(
            Screen parent, Component title, Consumer<GiveSummonCatalog.Entry> choose) {
        var client = Minecraft.getInstance();
        return new EntryPickerScreen(
                parent, title, () -> GiveSummonCatalog.items(client).getFirst().entries(), choose);
    }

    static EntryPickerScreen entities(
            Screen parent, Component title, Consumer<GiveSummonCatalog.Entry> choose) {
        var client = Minecraft.getInstance();
        return new EntryPickerScreen(
                parent, title, () -> GiveSummonCatalog.mobs(client).getFirst().entries(), choose);
    }

    @Override
    protected void init() {
        all = entries.get();
        panel = Math.min(width - 16, 560);
        left = (width - panel) / 2;
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 4,
                                30,
                                panel - 8,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Search")));
        search.setHint(UiText.component("Search by name or ID…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    refresh();
                });
        grid = addRenderableWidget(new SlotGrid(font, entry -> {}, this::pick).clickUses());
        grid.setRectangle(
                panel - 8, Math.max(SlotGrid.SLOT + 2, height - 30 - 54 - 4), left + 4, 54);
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(left, height - 24, 64, PocketStyle.CONTROL_HEIGHT)
                        .build());
        refresh();
    }

    private List<GiveSummonCatalog.Entry> shown = List.of();

    /** What the grid shows, best matches first. */
    List<GiveSummonCatalog.Entry> shown() {
        return shown;
    }

    private void refresh() {
        shown = GiveSummonCatalog.filter(all, query);
        grid.setEntries(shown, true);
    }

    private void pick(GiveSummonCatalog.Entry entry) {
        choose.accept(entry);
        onClose();
    }

    @Override
    protected void setInitialFocus() {
        setInitialFocus(search);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (search.isFocused() && event.isConfirmation() && !query.isBlank() && !shown.isEmpty()) {
            // Enter takes the best match, like other pickers.
            pick(shown.getFirst());
            return true;
        }
        if (search.isFocused() && (event.key() == GLFW.GLFW_KEY_DOWN || event.isConfirmation())) {
            // Arrow keys move through the grid; Enter then chooses.
            setFocused(grid);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left - 8, 1, panel);
        PocketStyle.panel(graphics, left, 26, panel, height - 30 - 26);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.text(
                font,
                UiText.component("Click to choose, or press Enter for the first match."),
                left + 72,
                height - 19,
                PocketStyle.MUTED,
                false);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
