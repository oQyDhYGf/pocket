package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Reusable block/tag searches, shared by all worlds and servers. */
public final class ScanPresetsScreen extends Screen {
    private final Screen parent;
    private final ScanPresetStore presets;
    private PocketList list;
    private String query = "";
    private String deletedName;
    private String deletedQuery;
    private Component feedback = Component.empty();
    private Button undo;
    private int left, panelWidth;

    public ScanPresetsScreen(Screen parent, ScanPresetStore presets) {
        super(UiText.component("Scan presets"));
        this.parent = parent;
        this.presets = presets;
    }

    @Override
    protected void init() {
        double scroll = list == null ? 0 : list.scrollAmount();
        panelWidth = Math.min(width - 20, 700);
        left = (width - panelWidth) / 2;
        Button create =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Create preset"),
                                        button ->
                                                minecraft.gui.setScreen(
                                                        new ScanPresetEditorScreen(
                                                                this, presets, null)))
                                .bounds(left + panelWidth - 108, 7, 100, PocketStyle.CONTROL_HEIGHT)
                                .primary()
                                .build());
        create.active = minecraft.player != null;
        // The block and tag picker lists what the world's registries hold.
        if (!create.active)
            create.setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    "Join a world to create presets. The block and tag list comes from the world.")));
        EditBox search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 8,
                                38,
                                panelWidth - 40,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Search scan presets")));
        search.setMaxLength(100);
        search.setHint(UiText.component("Preset name, block ID or #tag…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    populate(false);
                });
        addRenderableWidget(new SearchClearButton(search));
        list =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                left + 8,
                                88,
                                panelWidth - 16,
                                Math.max(40, height - 146)));
        undo =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Undo delete"),
                                        button -> {
                                            if (deletedName == null) return;
                                            if (!presets.canUseName(deletedName)) {
                                                feedback =
                                                        UiText.component(
                                                                "This preset name is now reserved. Choose another name.");
                                                return;
                                            }
                                            if (presets.save(deletedName, deletedQuery)) {
                                                deletedName = deletedQuery = null;
                                                feedback = Component.empty();
                                                populate(true);
                                            } else saveFailed();
                                        })
                                .bounds(left + 8, height - 31, 90, PocketStyle.CONTROL_HEIGHT)
                                .build());
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), button -> onClose())
                        .bounds(left + panelWidth - 80, height - 31, 72, PocketStyle.CONTROL_HEIGHT)
                        .build());
        populate(true);
        list.setScrollAmount(scroll);
    }

    void presetSaved(String name) {
        query = name;
        feedback = Component.empty();
    }

    private void populate(boolean preserveScroll) {
        if (list == null) return;
        double scroll = preserveScroll ? list.scrollAmount() : 0;
        List<PocketList.Row> rows = new ArrayList<>();
        for (Map.Entry<String, String> entry : presets.presets().entrySet()) {
            String name = entry.getKey(), expression = entry.getValue();
            if (!PocketSearch.matches(query, name + " " + expression)) continue;
            Button edit =
                    PocketStyle.button(
                                    UiText.component("Edit"),
                                    button ->
                                            minecraft.gui.setScreen(
                                                    new ScanPresetEditorScreen(
                                                            this, presets, name)))
                            .bounds(0, 0, 46, PocketStyle.CONTROL_HEIGHT)
                            .tooltip(Tooltip.create(UiText.component("%s\n%s", name, expression)))
                            .build();
            Button delete =
                    PocketStyle.button(
                                    UiText.component("Delete"),
                                    button -> {
                                        if (presets.delete(name)) {
                                            deletedName = name;
                                            deletedQuery = expression;
                                            feedback = Component.empty();
                                            populate(true);
                                        } else saveFailed();
                                    })
                            .bounds(0, 0, 54, PocketStyle.CONTROL_HEIGHT)
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    "Delete preset %s. Saved scan marks are kept.",
                                                    name)))
                            .danger()
                            .build();
            edit.active = minecraft.player != null;
            if (!edit.active)
                edit.setTooltip(
                        Tooltip.create(
                                UiText.component(
                                        "Join a world to edit presets. The block and tag list comes from the world.")));
            List<Button> buttons = List.of(edit, delete);
            rows.add(
                    new PocketList.Row(
                                    44,
                                    buttons,
                                    row -> {
                                        int x = row.getX() + row.getWidth() - 110;
                                        for (Button button : buttons) {
                                            button.setX(x);
                                            button.setY(row.getY() + 11);
                                            x += button.getWidth() + 6;
                                        }
                                    },
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {
                                        PocketStyle.row(
                                                graphics,
                                                row.getX(),
                                                row.getY(),
                                                row.getWidth(),
                                                row.getHeight(),
                                                hovered,
                                                false);
                                        graphics.text(
                                                font,
                                                PocketStyle.fit(font, name, row.getWidth() - 124),
                                                row.getX() + 4,
                                                row.getY() + 5,
                                                PocketStyle.TEXT);
                                        graphics.text(
                                                font,
                                                PocketStyle.fit(
                                                        font, expression, row.getWidth() - 124),
                                                row.getX() + 4,
                                                row.getY() + 20,
                                                PocketStyle.MUTED);
                                    })
                            .withFocusKey(name));
        }
        list.populate(rows);
        list.setScrollAmount(scroll);
        updateUndo();
    }

    private void updateUndo() {
        undo.active =
                deletedName != null
                        && !presets.presets().containsKey(deletedName)
                        && presets.canUseName(deletedName);
        undo.setTooltip(
                deletedName == null
                        ? null
                        : Tooltip.create(
                                !presets.canUseName(deletedName)
                                        ? UiText.component(
                                                "This preset name is now reserved. Choose another name.")
                                        : presets.presets().containsKey(deletedName)
                                                ? UiText.component(
                                                        "A preset named %s already exists.",
                                                        deletedName)
                                                : UiText.component("Restore %s.", deletedName)));
    }

    private void saveFailed() {
        feedback = UiText.component("Could not save scan presets. Check the log and try again.");
    }

    @Override
    public void tick() {
        updateUndo();
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left, 6, panelWidth - 112);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.text(
                font,
                PocketStyle.fit(
                        font,
                        UiText.text("Run presets with /pocket scan <name>."),
                        panelWidth - 16),
                left + 8,
                69,
                PocketStyle.MUTED);
        if (list.children().isEmpty()) {
            Component empty =
                    presets.presets().isEmpty()
                            ? UiText.component(
                                    "No presets yet. Choose Create preset to save a block or #tag search.")
                            : UiText.component("No matching presets.");
            var lines = font.split(empty, list.getWidth() - 24);
            for (int i = 0; i < lines.size(); i++)
                graphics.text(font, lines.get(i), left + 20, 100 + i * 12, PocketStyle.MUTED);
        }
        graphics.text(
                font,
                PocketStyle.fit(font, feedback.getString(), panelWidth - 16),
                left + 8,
                height - 48,
                PocketStyle.RED);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
