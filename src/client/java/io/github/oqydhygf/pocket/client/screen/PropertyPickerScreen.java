package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/**
 * The encyclopedia's properties, most used first, each with what it measures. In the table's own
 * picker each row is a checkbox for its column, and changes show at once; replacing a property
 * picks one and closes instead. The search also reads descriptions, so "piston" finds Movable.
 */
final class PropertyPickerScreen<R> extends ModalOverlayScreen {
    private static final int ROW = CONTROL_HEIGHT + 2;

    private enum Mode {
        COLUMNS,
        FILTER,
        REPLACE
    }

    private final EncyclopediaScreen<R> encyclopedia;
    private final Mode mode;
    private final EncyclopediaProperty<?> replacing;
    private final Consumer<EncyclopediaProperty<?>> pick;
    private String query = "";
    private PocketList list;

    /** The checklist of columns. */
    PropertyPickerScreen(EncyclopediaScreen<R> encyclopedia) {
        super(encyclopedia, UiText.component("Columns"));
        this.encyclopedia = encyclopedia;
        this.mode = Mode.COLUMNS;
        this.replacing = null;
        this.pick = null;
    }

    /** Picks a property to open its filter editor directly. */
    static <R> PropertyPickerScreen<R> forFilter(EncyclopediaScreen<R> encyclopedia) {
        return new PropertyPickerScreen<>(
                encyclopedia,
                UiText.component("Filter"),
                Mode.FILTER,
                null,
                encyclopedia::editProperty);
    }

    /** Picks the property that takes {@code replacing}'s place. */
    PropertyPickerScreen(
            EncyclopediaScreen<R> encyclopedia,
            EncyclopediaProperty<?> replacing,
            Consumer<EncyclopediaProperty<?>> pick) {
        super(encyclopedia, UiText.component("Replace %s", replacing.label()));
        this.encyclopedia = encyclopedia;
        this.mode = Mode.REPLACE;
        this.replacing = replacing;
        this.pick = pick;
    }

    private PropertyPickerScreen(
            EncyclopediaScreen<R> encyclopedia,
            Component title,
            Mode mode,
            EncyclopediaProperty<?> replacing,
            Consumer<EncyclopediaProperty<?>> pick) {
        super(encyclopedia, title);
        this.encyclopedia = encyclopedia;
        this.mode = mode;
        this.replacing = replacing;
        this.pick = pick;
    }

    private boolean checklist() {
        return mode == Mode.COLUMNS;
    }

    @Override
    protected void init() {
        layoutPanel(Math.min(width - 20, 360), Math.min(height - 12, 340));
        int buttonsY = panelY + panelHeight - CONTROL_HEIGHT - 8;
        EditBox search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                panelX + 10,
                                panelY + 30,
                                panelWidth - 44,
                                CONTROL_HEIGHT,
                                UiText.component("Search properties")));
        search.setHint(UiText.component("Search…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    populate();
                });
        addRenderableWidget(new SearchClearButton(search));
        list =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                panelX + 6,
                                panelY + 54,
                                panelWidth - 12,
                                buttonsY - 6 - (panelY + 54)));
        Component closeLabel = UiText.component(checklist() ? "Done" : "Cancel");
        int closeWidth = Math.max(48, font.width(closeLabel) + 16);
        addRenderableWidget(
                PocketStyle.button(closeLabel, ignored -> onClose())
                        .primary()
                        .bounds(
                                panelX + panelWidth - 12 - closeWidth,
                                buttonsY,
                                closeWidth,
                                CONTROL_HEIGHT)
                        .build());
        populate();
        setInitialFocus(search);
    }

    private void populate() {
        if (list == null) return;
        var featured = encyclopedia.featuredProperties();
        var groups = new LinkedHashMap<String, List<EncyclopediaProperty<?>>>();
        String common = UiText.mark("Most used");
        for (var property : featured)
            if (matches(property, query) && property != replacing)
                groups.computeIfAbsent(common, ignored -> new ArrayList<>()).add(property);
        for (var property : encyclopedia.properties())
            if (!featured.contains(property) && matches(property, query) && property != replacing)
                groups.computeIfAbsent(property.group(), ignored -> new ArrayList<>())
                        .add(property);
        List<PocketList.Row> rows = new ArrayList<>();
        groups.forEach(
                (group, members) -> {
                    rows.add(EncyclopediaRows.heading(font, UiText.text(group)));
                    for (var property : members) rows.add(propertyRow(property));
                });
        if (rows.isEmpty())
            rows.add(
                    EncyclopediaRows.text(
                            font, list, UiText.mark("No matching properties."), MUTED));
        list.populate(rows);
    }

    /** Checking shows the column; unchecking takes it out, but keeps a filter that is set. */
    private void toggle(EncyclopediaProperty<?> property) {
        if (!encyclopedia.isColumn(property)) encyclopedia.showColumn(property, true);
        else if (encyclopedia.filter(property).active()) encyclopedia.showColumn(property, false);
        else encyclopedia.removeProperty(property);
    }

    private PocketList.Row propertyRow(EncyclopediaProperty<?> property) {
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        ROW - 2,
                        Component.literal(property.label()),
                        ignored -> {
                            if (checklist()) toggle(property);
                            else {
                                onClose();
                                pick.accept(property);
                            }
                        },
                        narration ->
                                checklist()
                                        ? UiText.component(
                                                encyclopedia.isColumn(property)
                                                        ? "%s, a column"
                                                        : "%s, not a column",
                                                property.label())
                                        : mode == Mode.FILTER
                                                ? UiText.component("Filter by %s", property.label())
                                                : narration.get()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        PocketStyle.row(
                                graphics,
                                getX(),
                                getY(),
                                getWidth(),
                                getHeight(),
                                isHoveredOrFocused(),
                                false);
                        int x = getX() + 4;
                        if (checklist()) {
                            PocketStyle.checkbox(
                                    graphics, x, getY() + 4, encyclopedia.isColumn(property));
                            x += 16;
                        }
                        // A set filter shows as the chip does, so unchecking never hides one.
                        var filter = encyclopedia.filter(property);
                        String condition =
                                filter.active() ? encyclopedia.condition(property, filter) : "";
                        int conditionWidth =
                                condition.isEmpty() ? 0 : Math.min(font.width(condition), 90);
                        int room =
                                getRight() - 4 - x - (conditionWidth == 0 ? 0 : conditionWidth + 8);
                        graphics.text(
                                font,
                                PocketStyle.fit(font, property.label(), room),
                                x,
                                getY() + 5,
                                TEXT,
                                false);
                        if (!condition.isEmpty())
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, condition, conditionWidth),
                                    getRight() - 4 - conditionWidth,
                                    getY() + 5,
                                    AMBER,
                                    false);
                        // The description is one hover away, so the list stays scannable.
                        if (isHovered() && !property.description().isEmpty())
                            graphics.setTooltipForNextFrame(
                                    font,
                                    font.split(
                                            Component.literal(property.description()),
                                            Math.min(300, width - 24)),
                                    mouseX,
                                    mouseY);
                    }
                };
        return new PocketList.Row(
                        ROW,
                        List.of(button),
                        row -> {
                            button.setX(row.getContentX());
                            button.setY(row.getContentY());
                            button.setWidth(row.getContentWidth());
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                .withFocusKey(property.id());
    }

    @Override
    public void tick() {
        encyclopedia.tick();
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {}

    /** For tests: whether a search for {@code text} keeps the property. */
    static boolean matches(EncyclopediaProperty<?> property, String text) {
        return PocketSearch.matches(
                text,
                property.label()
                        + " "
                        + UiText.text(property.group())
                        + " "
                        + property.description()
                        + " "
                        + property.id().replace('_', ' '));
    }
}
