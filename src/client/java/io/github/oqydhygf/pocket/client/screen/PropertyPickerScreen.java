package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * A searchable, grouped list of properties. The search also reads each property's description, so
 * "piston" finds Movable and "water" finds Gets flushed.
 */
final class PropertyPickerScreen extends ModalOverlayScreen {
    private final List<? extends EncyclopediaProperty<?>> properties;
    private final Set<? extends EncyclopediaProperty<?>> chosen;
    private final Consumer<EncyclopediaProperty<?>> pick;
    private String query = "";
    private PocketList list;

    PropertyPickerScreen(
            Screen parent,
            Component title,
            List<? extends EncyclopediaProperty<?>> properties,
            Set<? extends EncyclopediaProperty<?>> chosen,
            Consumer<EncyclopediaProperty<?>> pick) {
        super(parent, title);
        this.properties = properties;
        this.chosen = Set.copyOf(chosen);
        this.pick = pick;
    }

    @Override
    protected void init() {
        layoutPanel(Math.min(width - 20, 340), Math.min(height - 12, 320));
        EditBox search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                panelX + 10,
                                panelY + 30,
                                panelWidth - 44,
                                CONTROL_HEIGHT,
                                UiText.component("Search properties")));
        search.setHint(UiText.component("Search names and descriptions…"));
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
                                panelHeight - 60));
        populate();
        setInitialFocus(search);
    }

    private void populate() {
        if (list == null) return;
        var groups = new LinkedHashMap<String, List<EncyclopediaProperty<?>>>();
        for (var property : properties) {
            String text =
                    property.label()
                            + " "
                            + UiText.text(property.group())
                            + " "
                            + property.description()
                            + " "
                            + property.id().replace('_', ' ');
            if (!PocketSearch.matches(query, text)) continue;
            groups.computeIfAbsent(property.group(), ignored -> new ArrayList<>()).add(property);
        }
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

    private PocketList.Row propertyRow(EncyclopediaProperty<?> property) {
        Button button =
                new Button(
                        0,
                        0,
                        100,
                        CONTROL_HEIGHT,
                        Component.literal(property.label()),
                        ignored -> {
                            minecraft.gui.setScreen(parent);
                            pick.accept(property);
                        },
                        narration -> narration.get()) {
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
                        graphics.text(
                                font,
                                PocketStyle.fit(font, property.label(), getWidth() - 60),
                                getX() + 4,
                                getY() + 5,
                                TEXT,
                                false);
                        // What the filter will ask for, or that it is already in the table.
                        boolean inTable = chosen.contains(property);
                        String kind =
                                UiText.text(
                                        inTable
                                                ? UiText.mark("in the table")
                                                : switch (property.kind()) {
                                                    case FLAG -> UiText.mark("yes or no");
                                                    case NUMBER -> UiText.mark("number");
                                                    case CHOICE -> UiText.mark("one of several");
                                                });
                        graphics.text(
                                font,
                                kind,
                                getRight() - 4 - font.width(kind),
                                getY() + 5,
                                inTable ? PocketStyle.AMBER : MUTED,
                                false);
                    }
                };
        if (!property.description().isEmpty())
            button.setTooltip(Tooltip.create(Component.literal(property.description())));
        return new PocketList.Row(
                        CONTROL_HEIGHT + 2,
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
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {}

    /** For tests: the properties a search for {@code text} keeps. */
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
