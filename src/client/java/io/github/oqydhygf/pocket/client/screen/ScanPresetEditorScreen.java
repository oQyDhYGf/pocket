package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.scan.BlockListArgument;
import io.github.oqydhygf.pocket.client.scan.ScanPresetNames;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Name and validate a reusable search using the shared block/tag picker. */
public final class ScanPresetEditorScreen extends Screen {
    private final ScanPresetsScreen parent;
    private final ScanPresetStore presets;
    private final String previousName;
    private final ScanBlockPicker picker;
    private String nameDraft;
    private EditBox name;
    private Button save;
    private ValidationFeedback feedback;
    private Component diskError;
    private String validatedQuery;
    private int left, panelWidth;

    ScanPresetEditorScreen(ScanPresetsScreen parent, ScanPresetStore presets, String previousName) {
        super(UiText.component(previousName == null ? "Create preset" : "Edit preset"));
        this.parent = parent;
        this.presets = presets;
        this.previousName = previousName;
        nameDraft = previousName == null ? "" : previousName;
        String expression =
                previousName == null ? "" : presets.presets().getOrDefault(previousName, "");
        picker = new ScanBlockPicker(List.of(expression.split("[,\\s]+")));
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 20, 680);
        left = (width - panelWidth) / 2;
        name =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 86,
                                36,
                                panelWidth - 94,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Preset name")));
        name.setMaxLength(64);
        name.setHint(Component.literal("valuables"));
        name.setValue(nameDraft);
        name.setTooltip(
                Tooltip.create(
                        UiText.component(
                                "Use 1–64 lowercase letters, digits, dots, underscores or hyphens. Spaces are not allowed.")));
        picker.mount(
                minecraft,
                font,
                widget -> addRenderableWidget(widget),
                left + 8,
                62,
                panelWidth - 16,
                height - 39,
                () -> {
                    diskError = null;
                    validate();
                });
        feedback = addRenderableWidget(new ValidationFeedback(font));
        feedback.setRectangle(panelWidth - 16, 32, left + 8, height - 69);
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(left + 8, height - 31, 80, PocketStyle.CONTROL_HEIGHT)
                        .build());
        save =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Save preset"), button -> save())
                                .primary()
                                .bounds(
                                        left + panelWidth - 108,
                                        height - 31,
                                        100,
                                        PocketStyle.CONTROL_HEIGHT)
                                .build());
        name.setResponder(
                value -> {
                    nameDraft = value;
                    diskError = null;
                    validate();
                });
        validate();
        setInitialFocus(previousName == null ? name : picker.search());
    }

    public List<String> selectedSelectors() {
        return picker.selectedSelectors();
    }

    private void validate() {
        Component error = Component.empty();
        boolean validName = ScanPresetStore.validName(nameDraft);
        var conflict =
                validName
                        ? ScanPresetNames.currentConflict(nameDraft)
                        : ScanPresetNames.Conflict.NONE;
        boolean duplicate =
                !nameDraft.equals(previousName) && presets.presets().containsKey(nameDraft);
        if (nameDraft.equals("list"))
            error = UiText.component("This name is used by a scan command. Choose another name.");
        else if (!nameDraft.isEmpty() && !validName)
            error =
                    UiText.component(
                            "Use 1–64 lowercase letters, digits, dots, underscores or hyphens. Spaces are not allowed.");
        else if (conflict == ScanPresetNames.Conflict.BLOCK)
            error = UiText.component("A block already uses this name. Choose another preset name.");
        else if (conflict == ScanPresetNames.Conflict.TAG)
            error =
                    UiText.component(
                            "A block tag already uses this name. Choose another preset name.");
        else if (duplicate) error = UiText.component("A preset with this name already exists.");
        name.setTextColor(
                nameDraft.isEmpty()
                                || validName
                                        && !duplicate
                                        && conflict == ScanPresetNames.Conflict.NONE
                        ? PocketStyle.TEXT
                        : PocketStyle.RED);
        validatedQuery = null;
        int matches = 0;
        if (!picker.selectedSelectors().isEmpty()) {
            try {
                if (String.join(",", picker.selectedSelectors()).length()
                        > ScanPresetStore.MAX_QUERY_LENGTH) {
                    if (error.getString().isEmpty())
                        error =
                                UiText.component(
                                        "This preset is too large. Remove some blocks or tags.");
                } else if (minecraft.level == null) {
                    if (error.getString().isEmpty())
                        error = UiText.component("Join a world to choose blocks and tags.");
                } else {
                    var parsed =
                            new BlockListArgument(minecraft.level.registryAccess())
                                    .parseQuery(String.join(",", picker.selectedSelectors()));
                    if (parsed.values().isEmpty()) {
                        if (error.getString().isEmpty())
                            error = UiText.component("No blocks match this search.");
                    } else {
                        validatedQuery = parsed.query();
                        matches = parsed.values().size();
                    }
                }
            } catch (CommandSyntaxException exception) {
                if (error.getString().isEmpty())
                    error = Component.literal(exception.getRawMessage().getString());
            }
        }
        save.active =
                validName
                        && conflict == ScanPresetNames.Conflict.NONE
                        && !duplicate
                        && presets.canUseName(nameDraft)
                        && validatedQuery != null;
        save.setTooltip(
                Tooltip.create(
                        save.active
                                ? UiText.component("Matches %s block types.", matches)
                                : !error.getString().isEmpty()
                                        ? error
                                        : UiText.component(
                                                nameDraft.isEmpty()
                                                        ? "Enter a preset name."
                                                        : "Choose at least one block or tag.")));
        feedback.setMessage(diskError == null ? error : diskError);
        feedback.visible = !feedback.getMessage().getString().isEmpty();
        picker.setBottom(height - (feedback.visible ? 76 : 39));
    }

    private void save() {
        validate();
        if (!save.active) return;
        boolean saved =
                previousName == null
                        ? presets.save(nameDraft, validatedQuery)
                        : presets.rename(previousName, nameDraft, validatedQuery);
        if (!saved) {
            diskError =
                    UiText.component("Could not save scan presets. Check the log and try again.");
            validate();
            return;
        }
        parent.presetSaved(nameDraft);
        onClose();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
            if (picker.toggleFirst()) return true;
            if (name.isFocused() && save.active) {
                save();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left, 6, panelWidth);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.text(
                font,
                PocketStyle.fit(font, UiText.text("Preset name"), 70),
                left + 8,
                42,
                PocketStyle.TEXT);
        graphics.text(
                font,
                PocketStyle.fit(
                        font,
                        UiText.format("%s selected", selectedSelectors().size()),
                        panelWidth - 212),
                left + 96,
                height - 24,
                PocketStyle.MUTED,
                false);
        picker.extractEmpty(graphics);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
