package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * Every column the table could show, with why it is there. A line marks how many fit beside the
 * names at the current width; the rest scroll sideways.
 */
final class EncyclopediaColumnsScreen extends ModalOverlayScreen {
    private final EncyclopediaScreen<?> encyclopedia;
    private PocketList list;

    EncyclopediaColumnsScreen(EncyclopediaScreen<?> encyclopedia) {
        super(encyclopedia, UiText.component("Columns"));
        this.encyclopedia = encyclopedia;
    }

    @Override
    protected void init() {
        double scroll = list == null ? 0 : list.scrollAmount();
        layoutPanel(Math.min(width - 20, 320), Math.min(height - 12, 300));
        list =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                panelX + 6,
                                panelY + 28,
                                panelWidth - 12,
                                panelHeight - 28 - CONTROL_HEIGHT - 14));
        int buttonsY = panelY + panelHeight - CONTROL_HEIGHT - 8;
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component("+ Add column…"),
                                ignored ->
                                        minecraft.gui.setScreen(
                                                new PropertyPickerScreen(
                                                        this,
                                                        UiText.component("Add a column"),
                                                        encyclopedia.properties(),
                                                        property -> {
                                                            encyclopedia.showColumn(property, true);
                                                            encyclopedia.touchColumn(property);
                                                            encyclopedia.rebuild();
                                                            rebuildWidgets();
                                                        })))
                        .bounds(panelX + 12, buttonsY, 110, CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), ignored -> onClose())
                        .primary()
                        .bounds(panelX + panelWidth - 76, buttonsY, 64, CONTROL_HEIGHT)
                        .build());
        populate();
        list.setScrollAmount(scroll);
    }

    private void populate() {
        List<PocketList.Row> rows = new ArrayList<>();
        var shown = encyclopedia.visibleColumns();
        int fits = encyclopedia.fittingColumns();
        for (int i = 0; i < shown.size(); i++) {
            if (i == fits)
                rows.add(
                        new PocketList.Row(
                                14,
                                (row, graphics, mouseX, mouseY, hovered, delta) -> {
                                    int y = row.getContentY() + 6;
                                    String label = UiText.text("fits at this width");
                                    graphics.fill(
                                            row.getContentX(),
                                            y,
                                            row.getContentX() + 8,
                                            y + 1,
                                            AMBER);
                                    graphics.text(
                                            font,
                                            label,
                                            row.getContentX() + 12,
                                            y - 4,
                                            AMBER,
                                            false);
                                    graphics.fill(
                                            row.getContentX() + 16 + font.width(label),
                                            y,
                                            row.getContentRight(),
                                            y + 1,
                                            AMBER);
                                }));
            rows.add(columnRow(shown.get(i), true, i, shown.size()));
        }
        if (shown.size() <= fits && !shown.isEmpty())
            rows.add(
                    EncyclopediaRows.text(
                            font, list, UiText.mark("Every shown column fits."), MUTED));
        // Hidden columns and one-value filters can be turned on here.
        for (var property : encyclopedia.properties()) {
            if (shown.contains(property)) continue;
            boolean candidate =
                    encyclopedia.hiddenColumns.contains(property)
                            || encyclopedia.filter(property).active();
            if (candidate) rows.add(columnRow(property, false, -1, 0));
        }
        if (rows.isEmpty())
            rows.add(
                    EncyclopediaRows.text(
                            font,
                            list,
                            UiText.mark(
                                    "No columns yet. Filters on ranges, the sort and columns you add appear here."),
                            MUTED));
        list.populate(rows);
    }

    private PocketList.Row columnRow(
            EncyclopediaProperty<?> property, boolean shown, int index, int count) {
        List<AbstractWidget> widgets = new ArrayList<>();
        Button check =
                PocketStyle.button(
                                Component.literal(shown ? "✔" : ""),
                                ignored -> {
                                    encyclopedia.showColumn(property, !shown);
                                    rebuildWidgets();
                                })
                        .bounds(0, 0, CONTROL_HEIGHT, CONTROL_HEIGHT)
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                shown ? "Hide %s" : "Show %s", property.label())))
                        .build();
        widgets.add(check);
        Button up = null, down = null;
        if (shown) {
            up =
                    PocketStyle.button(
                                    Component.literal("↑"),
                                    ignored -> {
                                        encyclopedia.moveColumn(property, -1);
                                        rebuildWidgets();
                                    })
                            .bounds(0, 0, 16, CONTROL_HEIGHT)
                            .tooltip(Tooltip.create(UiText.component("Move left")))
                            .build();
            down =
                    PocketStyle.button(
                                    Component.literal("↓"),
                                    ignored -> {
                                        encyclopedia.moveColumn(property, 1);
                                        rebuildWidgets();
                                    })
                            .bounds(0, 0, 16, CONTROL_HEIGHT)
                            .tooltip(Tooltip.create(UiText.component("Move right")))
                            .build();
            up.active = index > 0;
            down.active = index < count - 1;
            widgets.add(up);
            widgets.add(down);
        }
        Button moveUp = up, moveDown = down;
        String reason = reason(property);
        return new PocketList.Row(
                        CONTROL_HEIGHT + 2,
                        widgets,
                        row -> {
                            check.setX(row.getContentX());
                            check.setY(row.getContentY());
                            if (moveUp != null) {
                                moveDown.setX(row.getContentRight() - 16);
                                moveDown.setY(row.getContentY());
                                moveUp.setX(row.getContentRight() - 33);
                                moveUp.setY(row.getContentY());
                            }
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int x = row.getContentX() + CONTROL_HEIGHT + 6;
                            int right = row.getContentRight() - (shown ? 38 : 0);
                            int reasonWidth = font.width(reason);
                            graphics.text(
                                    font,
                                    PocketStyle.fit(
                                            font, property.label(), right - x - reasonWidth - 6),
                                    x,
                                    row.getContentY() + 5,
                                    shown ? TEXT : MUTED,
                                    false);
                            graphics.text(
                                    font,
                                    reason,
                                    right - reasonWidth - 4,
                                    row.getContentY() + 5,
                                    MUTED,
                                    false);
                        })
                .withFocusKey(property.id());
    }

    private String reason(EncyclopediaProperty<?> property) {
        List<String> reasons = new ArrayList<>();
        if (property == encyclopedia.sort) reasons.add(UiText.text("sort"));
        if (encyclopedia.filter(property).active())
            reasons.add(
                    EncyclopediaScreen.showsColumn(property, encyclopedia.filter(property))
                            ? UiText.text("filter")
                            : UiText.text("filter, one value"));
        if (encyclopedia.manualColumns.contains(property)) reasons.add(UiText.text("added"));
        if (encyclopedia.hiddenColumns.contains(property)) reasons.add(UiText.text("hidden"));
        return String.join(", ", reasons);
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {}
}
