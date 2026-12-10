package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.Pocket;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * A small popup menu opened by right-clicking the map: a title row (the clicked coordinates or
 * waypoint) followed by actions, each with a small icon, which headers can gather into groups.
 * Disabled actions stay listed with the reason as their tooltip; destructive ones are red.
 */
final class MapContextMenu {
    private static final int ROW = 15;
    private static final int PAD = 4;
    private static final int ICON = 9;

    static final Identifier ADD_WAYPOINT = Pocket.id("map/add_waypoint");
    static final Identifier TELEPORT = Pocket.id("map/teleport");
    static final Identifier CENTER = Pocket.id("map/center");
    static final Identifier COPY = Pocket.id("map/copy");
    static final Identifier EDIT = Pocket.id("map/edit");
    static final Identifier SHARE = Pocket.id("map/share");
    static final Identifier SHOW = Pocket.id("map/show");
    static final Identifier HIDE = Pocket.id("map/hide");
    static final Identifier DELETE = Pocket.id("map/delete");
    static final Identifier SELECT_CHUNK = Pocket.id("map/select_chunk");
    static final Identifier CLEAR_SELECTION = Pocket.id("map/clear_selection");
    static final Identifier REFRESH = Pocket.id("map/refresh");
    static final Identifier SCAN = Pocket.id("map/scan");

    private static final int DANGER_TEXT = 0xFFF2A3A5;

    record Item(
            @Nullable Identifier icon,
            Component label,
            boolean enabled,
            @Nullable Component confirm,
            @Nullable Component reason,
            Runnable action) {
        static Item of(Identifier icon, Component label, Runnable action) {
            return new Item(icon, label, true, null, null, action);
        }

        /** The name of a group of the actions after it: a quiet row that does nothing. */
        static Item header(Component label) {
            return new Item(null, label, false, null, null, () -> {});
        }

        boolean isHeader() {
            return icon == null;
        }

        /**
         * A destructive action: red, and it takes a second click, the row asking {@code confirm} in
         * between.
         */
        static Item danger(Identifier icon, Component label, Component confirm, Runnable action) {
            return new Item(icon, label, true, confirm, null, action);
        }

        static Item disabled(Identifier icon, Component label, Component reason) {
            return new Item(icon, label, false, null, reason, () -> {});
        }

        boolean danger() {
            return confirm != null;
        }
    }

    private int armed = -1;

    private final Component title;
    private final List<Item> items;
    private final int x;
    private final int y;
    private final int width;
    private final int height;

    MapContextMenu(
            Font font,
            Component title,
            List<Item> items,
            int mouseX,
            int mouseY,
            int screenWidth,
            int screenHeight,
            int minY) {
        this.title = title;
        this.items = List.copyOf(items);
        int w = font.width(title) + PAD * 2 + 4;
        for (Item item : items) {
            w = Math.max(w, font.width(item.label) + PAD * 2 + ICON + 14);
            if (item.confirm != null)
                w = Math.max(w, font.width(item.confirm) + PAD * 2 + ICON + 14);
        }
        this.width = Math.min(w, Math.max(80, screenWidth - 8));
        this.height = ROW * (items.size() + 1) + 4;
        this.x = Math.clamp(mouseX + 2, 4, Math.max(4, screenWidth - width - 4));
        int below = mouseY + 2;
        this.y =
                below + height <= screenHeight - 4
                        ? below
                        : Math.clamp(
                                mouseY - height - 2,
                                minY,
                                Math.max(minY, screenHeight - height - 4));
    }

    /** The rows' labels, top first (tests). */
    List<String> labels() {
        return items.stream().map(item -> item.label.getString()).toList();
    }

    /** The middle of the row labeled {@code label}, or {@code null} without one (tests). */
    int @Nullable [] rowCenter(String label) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).label.getString().equals(label)) {
                return new int[] {x + width / 2, y + 2 + ROW * (i + 1) + ROW / 2};
            }
        }
        return null;
    }

    boolean contains(double mx, double my) {
        return mx >= x && mx < x + width && my >= y && my < y + height;
    }

    private int rowAt(double mx, double my) {
        if (!contains(mx, my)) return -1;
        int row = (int) ((my - y - 2) / ROW) - 1;
        return row >= 0 && row < items.size() ? row : -1;
    }

    /**
     * Runs the clicked action. Returns {@code true} when the menu should close: after an action, or
     * on a click outside it. Only the left button picks a row.
     */
    boolean click(double mx, double my, int button) {
        if (!contains(mx, my)) return true;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        int row = rowAt(mx, my);
        if (row < 0) return false;
        Item item = items.get(row);
        if (!item.enabled) return false;
        if (item.danger() && armed != row) {
            armed = row;
            return false;
        }
        item.action.run();
        return true;
    }

    void render(GuiGraphicsExtractor graphics, Font font, int mouseX, int mouseY) {
        graphics.fill(x + 2, y + 2, x + width + 2, y + height + 2, 0x60000000);
        PocketStyle.panel(graphics, x, y, width, height);
        graphics.outline(x, y, width, height, PocketStyle.LINE_STRONG);
        graphics.text(
                font,
                PocketStyle.fit(font, title.getString(), width - PAD * 2),
                x + PAD,
                y + 2 + (ROW - 8) / 2,
                PocketStyle.MUTED,
                false);
        graphics.fill(x + 1, y + 2 + ROW - 1, x + width - 1, y + 2 + ROW, PocketStyle.LINE);
        int hovered = rowAt(mouseX, mouseY);
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            int ry = y + 2 + ROW * (i + 1);
            if (item.isHeader()) {
                // A line above it, and its name as quiet as the title.
                graphics.fill(x + 1, ry, x + width - 1, ry + 1, PocketStyle.LINE);
                graphics.text(
                        font,
                        PocketStyle.fit(font, item.label.getString(), width - PAD * 2),
                        x + PAD,
                        ry + (ROW - 8) / 2 + 1,
                        PocketStyle.FAINT,
                        false);
                continue;
            }
            boolean confirming = i == armed;
            if (confirming) {
                graphics.fill(x + 1, ry, x + width - 1, ry + ROW, PocketStyle.RED);
            } else if (i == hovered && item.enabled) {
                graphics.fill(x + 1, ry, x + width - 1, ry + ROW, PocketStyle.RAISED_HOVER);
            }
            int color =
                    confirming
                            ? PocketStyle.ON_FILL
                            : !item.enabled
                                    ? PocketStyle.FAINT
                                    : item.danger() ? DANGER_TEXT : PocketStyle.TEXT;
            int iconColor =
                    confirming
                            ? PocketStyle.ON_FILL
                            : !item.enabled
                                    ? PocketStyle.FAINT
                                    : item.danger()
                                            ? DANGER_TEXT
                                            : i == hovered ? PocketStyle.TEXT : PocketStyle.MUTED;
            Component label = confirming ? item.confirm : item.label;
            graphics.blitSprite(
                    RenderPipelines.GUI_TEXTURED,
                    item.icon,
                    x + PAD + 1,
                    ry + (ROW - ICON) / 2,
                    ICON,
                    ICON,
                    iconColor);
            int textX = x + PAD + ICON + 6;
            graphics.text(
                    font,
                    PocketStyle.fit(font, label.getString(), x + width - PAD - textX),
                    textX,
                    ry + (ROW - 8) / 2,
                    color,
                    false);
            if (i == hovered && !item.enabled && item.reason != null) {
                graphics.setTooltipForNextFrame(font, item.reason, mouseX, mouseY);
            }
        }
    }
}
