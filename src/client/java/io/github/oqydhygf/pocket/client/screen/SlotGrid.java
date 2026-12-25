package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.lwjgl.glfw.GLFW;

/**
 * An inventory-style grid of entries. Click selects, double-click or Shift-click uses the entry
 * right away; arrow keys move the selection and Enter uses it.
 */
final class SlotGrid extends AbstractWidget {
    static final int SLOT = 18;
    private static final int SCROLLBAR = 6;
    private static final int SLOT_FILL = 0xFF101011;
    private static final int ACCENT = PocketStyle.SIGNAL;

    private final Font font;
    private final Consumer<GiveSummonCatalog.Entry> select;
    private final Consumer<GiveSummonCatalog.Entry> use;
    private List<GiveSummonCatalog.Entry> entries = List.of();
    private String selectedKey;
    private int firstRow;
    private boolean draggingBar;
    private boolean clickUses;

    SlotGrid(
            Font font,
            Consumer<GiveSummonCatalog.Entry> select,
            Consumer<GiveSummonCatalog.Entry> use) {
        super(0, 0, 100, 100, UiText.component("Items"));
        this.font = font;
        this.select = select;
        this.use = use;
    }

    void setEntries(List<GiveSummonCatalog.Entry> entries, boolean resetScroll) {
        this.entries = entries;
        if (resetScroll) firstRow = 0;
        clampScroll();
    }

    /** A single click uses the entry, for pickers where choosing is the only action. */
    SlotGrid clickUses() {
        clickUses = true;
        return this;
    }

    void setSelectedKey(String key) {
        selectedKey = key;
    }

    int firstRow() {
        return firstRow;
    }

    void setFirstRow(int row) {
        firstRow = row;
        clampScroll();
    }

    int columns() {
        return Math.max(1, (getWidth() - SCROLLBAR - 2) / SLOT);
    }

    private int visibleRows() {
        return Math.max(1, (getHeight() - 2) / SLOT);
    }

    private int totalRows() {
        return (entries.size() + columns() - 1) / columns();
    }

    private int maxFirstRow() {
        return Math.max(0, totalRows() - visibleRows());
    }

    private void clampScroll() {
        firstRow = Math.clamp(firstRow, 0, maxFirstRow());
    }

    private int selectedIndex() {
        if (selectedKey == null) return -1;
        for (int i = 0; i < entries.size(); i++)
            if (entries.get(i).key().equals(selectedKey)) return i;
        return -1;
    }

    /** Scrolls so the selected entry is visible. */
    void reveal() {
        int index = selectedIndex();
        if (index < 0) return;
        int row = index / columns();
        if (row < firstRow) firstRow = row;
        else if (row >= firstRow + visibleRows()) firstRow = row - visibleRows() + 1;
        clampScroll();
    }

    private int gridLeft() {
        int used = columns() * SLOT;
        return getX() + 1 + Math.max(0, (getWidth() - SCROLLBAR - 2 - used) / 2);
    }

    private int indexAt(double mouseX, double mouseY) {
        int column = (int) Math.floor((mouseX - gridLeft()) / SLOT);
        int row = (int) Math.floor((mouseY - getY() - 1) / SLOT);
        if (column < 0 || column >= columns() || row < 0 || row >= visibleRows()) return -1;
        int index = (firstRow + row) * columns() + column;
        return index < entries.size() ? index : -1;
    }

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {

        int columns = columns(), left = gridLeft(), selected = selectedIndex();
        int hovered = isHovered() ? indexAt(mouseX, mouseY) : -1;
        graphics.enableScissor(getX(), getY(), getRight(), getBottom());
        for (int row = 0; row < visibleRows(); row++) {
            for (int column = 0; column < columns; column++) {
                int index = (firstRow + row) * columns + column;
                int x = left + column * SLOT, y = getY() + 1 + row * SLOT;
                slot(graphics, x, y);
                if (index >= entries.size()) continue;
                var entry = entries.get(index);
                graphics.item(entry.icon(), x + 1, y + 1);
                if (index == hovered) graphics.fill(x, y, x + SLOT - 1, y + SLOT - 1, 0x38FFFFFF);
                if (index == selected) {
                    graphics.fill(x, y, x + SLOT - 1, y + SLOT - 1, 0x30FFFFFF);
                    graphics.outline(x - 1, y - 1, SLOT + 1, SLOT + 1, ACCENT);
                    if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
                        graphics.outline(x - 1, y - 1, SLOT + 2, SLOT + 2, PocketStyle.TEXT);
                }
            }
        }
        graphics.disableScissor();
        if (maxFirstRow() > 0) {
            int trackX = getRight() - SCROLLBAR, trackTop = getY() + 1;
            int track = getHeight() - 2;
            int thumb = Math.max(10, track * visibleRows() / totalRows());
            int thumbY = trackTop + (track - thumb) * firstRow / maxFirstRow();
            graphics.fill(
                    trackX + 1, trackTop, trackX + SCROLLBAR - 1, trackTop + track, 0xFF101010);
            graphics.fill(
                    trackX + 1,
                    thumbY,
                    trackX + SCROLLBAR - 1,
                    thumbY + thumb,
                    draggingBar ? PocketStyle.TEXT : PocketStyle.LINE);
        }
        if (hovered >= 0) {
            var entry = entries.get(hovered);
            if (!entry.stack().isEmpty())
                graphics.setTooltipForNextFrame(font, entry.stack(), mouseX, mouseY);
            else
                graphics.setComponentTooltipForNextFrame(
                        font,
                        List.of(
                                entry.name(),
                                Component.literal(entry.id())
                                        .withStyle(style -> style.withColor(0xFF808080))),
                        mouseX,
                        mouseY);
        }
    }

    /** A recessed inventory slot in the menu's dark palette. */
    private static void slot(GuiGraphicsExtractor graphics, int x, int y) {
        graphics.fill(x, y, x + SLOT - 1, y + SLOT - 1, SLOT_FILL);
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (maxFirstRow() > 0 && event.x() >= getRight() - SCROLLBAR) {
            draggingBar = true;
            scrollToMouse(event.y());
            return;
        }
        int index = indexAt(event.x(), event.y());
        if (index < 0) return;
        var entry = entries.get(index);
        selectedKey = entry.key();
        select.accept(entry);
        if (doubleClick || event.hasShiftDown() || clickUses) use.accept(entry);
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        if (draggingBar) scrollToMouse(event.y());
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        draggingBar = false;
    }

    private void scrollToMouse(double mouseY) {
        double fraction = (mouseY - getY()) / Math.max(1, getHeight());
        firstRow = (int) Math.round(fraction * maxFirstRow());
        clampScroll();
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (!isMouseOver(x, y) || vertical == 0) return false;
        firstRow -= (int) Math.signum(vertical);
        clampScroll();
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isFocused() || entries.isEmpty()) return false;
        int index = selectedIndex(), columns = columns();
        int next =
                switch (event.key()) {
                    case GLFW.GLFW_KEY_LEFT -> index - 1;
                    case GLFW.GLFW_KEY_RIGHT -> index + 1;
                    case GLFW.GLFW_KEY_UP -> index - columns;
                    case GLFW.GLFW_KEY_DOWN -> index < 0 ? 0 : index + columns;
                    case GLFW.GLFW_KEY_PAGE_UP -> index - columns * visibleRows();
                    case GLFW.GLFW_KEY_PAGE_DOWN -> index + columns * visibleRows();
                    case GLFW.GLFW_KEY_HOME -> 0;
                    case GLFW.GLFW_KEY_END -> entries.size() - 1;
                    default -> Integer.MIN_VALUE;
                };
        if (next == Integer.MIN_VALUE) {
            if ((event.isConfirmation() || event.key() == GLFW.GLFW_KEY_SPACE) && index >= 0) {
                use.accept(entries.get(index));
                return true;
            }
            return false;
        }
        // Up from the first row leaves the grid, so focus can return to the search box.
        if (next < 0 && event.key() == GLFW.GLFW_KEY_UP) return false;
        next = Math.clamp(next, 0, entries.size() - 1);
        var entry = entries.get(next);
        selectedKey = entry.key();
        select.accept(entry);
        reveal();
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        int index = selectedIndex();
        MutableComponent text =
                index < 0
                        ? UiText.component(
                                "%s entries. Use the arrow keys to choose.", entries.size())
                        : UiText.component(
                                "%s, %s of %s. Enter to use.",
                                entries.get(index).name(), index + 1, entries.size());
        output.add(NarratedElementType.TITLE, text);
    }

    @Override
    public void playDownSound(SoundManager sounds) {}
}
