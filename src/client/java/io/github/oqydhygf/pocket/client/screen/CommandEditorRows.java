package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.Pocket;
import java.util.List;
import java.util.Locale;
import java.util.function.IntSupplier;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/** Form rows shared by the command editors: labeled controls, wrapped chips and text. */
final class CommandEditorRows {
    static final int FIELD_HEIGHT = 26;
    private static final Identifier CHECK = Pocket.id("check");

    private CommandEditorRows() {}

    static int labelWidth(int rowWidth) {
        return Math.clamp(rowWidth / 3, 64, 150);
    }

    /** A label (with a muted detail line) followed by controls laid out left to right. */
    static PocketList.Row field(
            Font font,
            Component label,
            Component detail,
            int labelColor,
            Object key,
            List<FormRows.Control> controls) {
        return field(font, label, detail, () -> labelColor, key, controls);
    }

    /** The flexible width a field row gives its controls, for sizing wrapped fields. */
    static int flexWidth(int rowWidth, List<Integer> fixedWidths, int flexible) {
        int available = rowWidth - labelWidth(rowWidth);
        int fixed = fixedWidths.stream().mapToInt(Integer::intValue).sum();
        available -= fixed + Math.max(0, fixedWidths.size() + flexible - 1) * 4;
        return flexible == 0 ? 0 : Math.max(16, available / flexible);
    }

    /**
     * Like {@link #field}, with a label color that can change (such as highlighting the part under
     * the cursor). Wrapped text fields keep their own height, so the row grows to fit them.
     */
    static PocketList.Row field(
            Font font,
            Component label,
            Component detail,
            IntSupplier labelColorSupplier,
            Object key,
            List<FormRows.Control> controls) {
        List<AbstractWidget> widgets = controls.stream().map(FormRows.Control::widget).toList();
        int tallest = PocketStyle.CONTROL_HEIGHT;
        for (AbstractWidget widget : widgets)
            if (widget instanceof WrappedTextField) tallest = Math.max(tallest, widget.getHeight());
        int rowHeight = Math.max(FIELD_HEIGHT, tallest + 6);
        return new PocketList.Row(
                        rowHeight,
                        widgets,
                        row ->
                                FormRows.layoutControls(
                                        controls,
                                        row.getX() + labelWidth(row.getWidth()),
                                        row.getX() + row.getWidth(),
                                        row.getY() + 3,
                                        4,
                                        16,
                                        false),
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int width = labelWidth(row.getWidth()) - 8;
                            // A detail that only repeats the label (an "item" part of type
                            // "Item", the "type" filter of "Entity type") is left out.
                            String detailText = detail.getString().strip();
                            boolean hasDetail =
                                    !detailText.isEmpty()
                                            && !label.getString()
                                                    .toLowerCase(Locale.ROOT)
                                                    .contains(detailText.toLowerCase(Locale.ROOT));
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, label.getString(), width),
                                    row.getX(),
                                    row.getY() + (hasDetail ? 3 : 9),
                                    labelColorSupplier.getAsInt(),
                                    false);
                            if (hasDetail)
                                graphics.text(
                                        font,
                                        PocketStyle.fit(font, detail.getString(), width),
                                        row.getX(),
                                        row.getY() + 14,
                                        PocketStyle.MUTED,
                                        false);
                        })
                .withFocusKey(key);
    }

    /** Equal-width buttons in one row, such as mutually exclusive choices. */
    static PocketList.Row buttons(List<Button> buttons, Object key) {
        return new PocketList.Row(
                        24,
                        buttons,
                        row -> {
                            int width =
                                    (row.getWidth() - (buttons.size() - 1) * 4) / buttons.size();
                            for (int i = 0; i < buttons.size(); i++)
                                buttons.get(i)
                                        .setRectangle(
                                                i == buttons.size() - 1
                                                        ? row.getWidth() - i * (width + 4)
                                                        : width,
                                                PocketStyle.CONTROL_HEIGHT,
                                                row.getX() + i * (width + 4),
                                                row.getY() + 2);
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                .withFocusKey(key);
    }

    /**
     * Focuses the row with this key, preferring its text field. Clicks assign focus after their
     * callbacks run, so screens call this again once a click that rebuilt the rows completes.
     */
    static boolean focus(ContainerEventHandler screen, PocketList list, Object key) {
        for (var row : list.children()) {
            if (!key.equals(row.focusKey()) || row.children().isEmpty()) continue;
            GuiEventListener target = row.children().getFirst();
            for (var child : row.children())
                if (child instanceof EditBox) {
                    target = child;
                    break;
                }
            screen.setFocused(list);
            list.setFocused(row);
            row.setFocused(target);
            return true;
        }
        return false;
    }

    static void icon(GuiGraphicsExtractor graphics, ItemStack icon, int swatch, int x, int y) {
        if (!icon.isEmpty()) graphics.item(icon, x, y);
        else if (swatch != 0) {
            graphics.fill(x + 2, y + 2, x + 14, y + 14, swatch);
            graphics.outline(x + 2, y + 2, 12, 12, PocketStyle.LINE);
        } else graphics.outline(x + 1, y + 1, 14, 14, PocketStyle.MUTED);
    }

    static void check(GuiGraphicsExtractor graphics, int x, int y, int color) {
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, CHECK, x, y, 12, 12, color);
    }
}
