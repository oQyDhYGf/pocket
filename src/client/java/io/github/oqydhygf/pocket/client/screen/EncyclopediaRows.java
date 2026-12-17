package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.slot;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** Heading, label/value and paragraph rows shared by the block and entity encyclopedias. */
final class EncyclopediaRows {
    private EncyclopediaRows() {}

    /** A labeled value; the label and tooltip are already translated. */
    record Cell(String label, String value, int color, String tooltip) {}

    static PocketList.Row heading(Font font, String text) {
        return PocketList.section(font, UiText.component(text));
    }

    /** Cells two to a row when the list is wide enough, one otherwise. */
    static void addCells(
            List<PocketList.Row> rows,
            Font font,
            PocketList list,
            List<Cell> cells,
            int screenWidth) {
        int columns = list.getRowWidth() >= 300 ? 2 : 1;
        for (int i = 0; i < cells.size(); i += columns)
            rows.add(
                    values(
                            font,
                            list,
                            cells.subList(i, Math.min(i + columns, cells.size())),
                            screenWidth));
    }

    static PocketList.Row values(Font font, PocketList list, List<Cell> cells, int screenWidth) {
        int cellWidth = (list.getRowWidth() - (cells.size() - 1) * 5) / cells.size();
        int rowHeight =
                cells.stream()
                        .mapToInt(
                                cell ->
                                        font.split(
                                                                        UiText.component(
                                                                                cell.label()),
                                                                        Math.max(
                                                                                38,
                                                                                cellWidth
                                                                                        - Math.min(
                                                                                                cellWidth
                                                                                                        / 2,
                                                                                                font
                                                                                                        .width(
                                                                                                                cell
                                                                                                                        .value()))
                                                                                        - 12))
                                                                .size()
                                                        * 9
                                                + 9)
                        .max()
                        .orElse(21);
        return new PocketList.Row(
                        Math.max(21, rowHeight),
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int w = (row.getContentWidth() - (cells.size() - 1) * 5) / cells.size();
                            for (int i = 0; i < cells.size(); i++) {
                                Cell cell = cells.get(i);
                                int x = row.getContentX() + i * (w + 5), y = row.getContentY() + 5;
                                int valueWidth = Math.min(w / 2, font.width(cell.value()));
                                boolean cellHovered = hovered && mouseX >= x && mouseX < x + w;
                                PocketStyle.row(
                                        graphics,
                                        x,
                                        row.getContentY(),
                                        w,
                                        row.getContentHeight() - 1,
                                        cellHovered,
                                        false);
                                for (var line :
                                        font.split(
                                                Component.literal(cell.label()),
                                                Math.max(38, w - valueWidth - 12))) {
                                    graphics.text(font, line, x + 3, y, MUTED);
                                    y += 9;
                                }
                                String shown =
                                        font.plainSubstrByWidth(
                                                cell.value(), Math.max(20, valueWidth));
                                graphics.text(
                                        font,
                                        shown,
                                        x + w - font.width(shown) - 3,
                                        row.getContentY() + 5,
                                        cell.color());
                                // Only an explanation earns a tooltip; the label is shown.
                                if (cellHovered && !cell.tooltip().isEmpty())
                                    graphics.setTooltipForNextFrame(
                                            font,
                                            font.split(
                                                    UiText.component(cell.tooltip()),
                                                    Math.min(300, screenWidth - 24)),
                                            mouseX,
                                            mouseY);
                            }
                        })
                .withNarration(
                        Component.literal(
                                cells.stream()
                                        .map(
                                                cell ->
                                                        cell.label()
                                                                + ": "
                                                                + cell.value()
                                                                + ". "
                                                                + cell.tooltip())
                                        .collect(Collectors.joining("\n"))));
    }

    /** An entry's tags as one wrapped line; searching #name finds everything with a tag. */
    /** Each tag a button that searches for it, wrapped into as many rows as they need. */
    static List<PocketList.Row> tags(
            Font font, PocketList list, List<String> tags, Consumer<String> search) {
        if (tags == null)
            return List.of(
                    text(font, list, UiText.mark("Join a world to see tags."), PocketStyle.MUTED));
        if (tags.isEmpty())
            return List.of(text(font, list, UiText.mark("No tags."), PocketStyle.MUTED));
        int room = list.getRowWidth() - 8;
        List<PocketList.Row> rows = new ArrayList<>();
        List<Button> line = new ArrayList<>();
        int used = 0;
        for (String tag : tags) {
            int width = Math.min(room, font.width(tag) + 10);
            if (used > 0 && used + width > room) {
                rows.add(tagRow(List.copyOf(line)));
                line.clear();
                used = 0;
            }
            line.add(
                    PocketStyle.button(Component.literal(tag), ignored -> search.accept(tag))
                            .bounds(0, 0, width, PocketStyle.CONTROL_HEIGHT)
                            .tooltip(Tooltip.create(UiText.component("Search %s", tag)))
                            .build());
            used += width + 3;
        }
        rows.add(tagRow(List.copyOf(line)));
        return rows;
    }

    private static PocketList.Row tagRow(List<Button> buttons) {
        return new PocketList.Row(
                PocketStyle.CONTROL_HEIGHT + 3,
                buttons,
                row -> {
                    int x = row.getContentX();
                    for (Button button : buttons) {
                        button.setPosition(x, row.getContentY() + 1);
                        x += button.getWidth() + 3;
                    }
                },
                (row, graphics, mouseX, mouseY, hovered, delta) -> {});
    }

    static PocketList.Row text(Font font, PocketList list, String text, int color) {
        return PocketList.text(font, list.getRowWidth() - 8, UiText.component(text), color);
    }

    @FunctionalInterface
    interface IconDrawer {
        void draw(GuiGraphicsExtractor graphics, int x, int y);
    }

    /** Draws a two-line catalog entry button with a 20px icon slot and optional chevron. */
    static void drawCatalogButton(
            Minecraft minecraft,
            Font font,
            Button button,
            GuiGraphicsExtractor graphics,
            IconDrawer icon,
            String title,
            String subtitle,
            boolean selected,
            Boolean expanded) {
        PocketStyle.row(
                graphics,
                button.getX(),
                button.getY(),
                button.getWidth(),
                button.getHeight(),
                button.isHovered(),
                selected);
        if (button.isFocused() && minecraft.getLastInputType().isKeyboard())
            graphics.outline(
                    button.getX(),
                    button.getY(),
                    button.getWidth(),
                    button.getHeight(),
                    PocketStyle.SIGNAL);
        slot(graphics, button.getX() + 5, button.getY() + 5, 20);
        icon.draw(graphics, button.getX() + 7, button.getY() + 7);
        int textWidth = button.getWidth() - (expanded == null ? 34 : 46);
        graphics.text(
                font,
                font.plainSubstrByWidth(title, textWidth),
                button.getX() + 30,
                button.getY() + 6,
                TEXT);
        graphics.text(
                font,
                font.plainSubstrByWidth(subtitle, textWidth),
                button.getX() + 30,
                button.getY() + 17,
                MUTED);
        if (expanded != null)
            PocketStyle.chevron(
                    graphics, button.getRight() - 8, button.getY() + 15, expanded, MUTED);
    }

    /** Wraps a table row's button, which draws its own cells. */
    static PocketList.Row tableRow(Button button) {
        return new PocketList.Row(
                EncyclopediaScreen.ROW_HEIGHT,
                List.of(button),
                row -> {
                    button.setX(row.getContentX());
                    button.setY(row.getContentY());
                    button.setWidth(row.getContentWidth());
                },
                (row, graphics, mouseX, mouseY, hovered, delta) -> {});
    }

    /** Wraps a catalog button in a standard 33px list row. */
    static PocketList.Row catalogRow(Button button) {
        return new PocketList.Row(
                33,
                List.of(button),
                row -> {
                    button.setX(row.getContentX());
                    button.setY(row.getContentY());
                    button.setWidth(row.getContentWidth());
                },
                (row, graphics, mouseX, mouseY, hovered, delta) -> {});
    }
}
