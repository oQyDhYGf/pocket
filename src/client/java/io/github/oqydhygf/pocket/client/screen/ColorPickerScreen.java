package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.Arrays;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;

/** Colors apply immediately, like the other utility settings. */
public final class ColorPickerScreen extends Screen {
    private static final String[] NAMES = {
        UiText.mark("Black"),
        UiText.mark("Dark blue"),
        UiText.mark("Dark green"),
        UiText.mark("Dark aqua"),
        UiText.mark("Dark red"),
        UiText.mark("Dark purple"),
        UiText.mark("Gold"),
        UiText.mark("Gray"),
        UiText.mark("Dark gray"),
        UiText.mark("Blue"),
        UiText.mark("Green"),
        UiText.mark("Aqua"),
        UiText.mark("Red"),
        UiText.mark("Light purple"),
        UiText.mark("Yellow"),
        UiText.mark("White")
    };
    private static final int[] PALETTE = {
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555,
        0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };
    private static final int TEXT = PocketStyle.TEXT;
    private static final int MUTED = PocketStyle.MUTED;
    private static final int RED = PocketStyle.RED;
    private static final String[] CHANNEL_NAMES = {
        UiText.mark("Red"), UiText.mark("Green"), UiText.mark("Blue"), UiText.mark("Alpha")
    };
    private static final int[] CHANNEL_SHIFTS = {16, 8, 0, 24};
    private final Screen parent;
    private final Setting<?> setting;
    private final Runnable changed;

    /** Values when the picker opened; edits apply live, so Cancel restores these. */
    private final String initialColor;

    private final String initialFaces;
    private final EditBox[] channels = new EditBox[4];
    private EditBox hex;
    private EditBox faces;
    private String hexDraft;
    private String facesDraft;
    private final String[] channelDrafts = new String[4];
    private boolean syncing;
    private ValidationFeedback feedback;
    private int left, top, panelWidth;

    /** The color's own "Faces" switch, shown beside the face opacity; null without one. */
    private final Setting<Boolean> fill;

    private final String initialFill;
    private SwitchButton fillSwitch;

    ColorPickerScreen(Screen parent, Setting<?> setting) {
        this(parent, setting, () -> {});
    }

    @SuppressWarnings("unchecked")
    ColorPickerScreen(Screen parent, Setting<?> setting, Runnable changed) {
        super(UiText.component(setting.label()));
        if (setting.kind() != Setting.Kind.COLOR)
            throw new IllegalArgumentException("Expected a color setting");
        this.parent = parent;
        this.setting = setting;
        this.changed = changed;
        initialColor = setting.displayValue();
        initialFaces = faceOpacity() == null ? null : faceOpacity().displayValue();
        fill = ((Setting<Integer>) setting).faceFill();
        initialFill = fill == null ? null : fill.displayValue();
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 20, 300);
        // Beside the fields when there is room: a color field to pick by eye.
        boolean showField = width >= panelWidth + 170;
        left = (width - panelWidth - (showField ? 146 : 0)) / 2;
        top = Math.max(6, (height - 228) / 2);
        if (showField) {
            var picker =
                    addRenderableWidget(
                            new HueSaturationPicker(this::color, rgb -> setRgb(rgb | 0xFF000000)));
            picker.setRectangle(132, 118, left + panelWidth + 10, top + 32);
        }
        int paletteLeft = left + (panelWidth - 218) / 2;
        for (int i = 0; i < PALETTE.length; i++) {
            int color = PALETTE[i] | 0xFF000000;
            ColorSwatchButton button =
                    new ColorSwatchButton(
                            UiText.component(NAMES[i]),
                            () -> color,
                            22,
                            false,
                            ignored -> setRgb(color));
            button.setX(paletteLeft + i % 8 * 28);
            button.setY(top + 32 + i / 8 * 24);
            button.setSelected(() -> (color() & 0xFFFFFF) == (color & 0xFFFFFF));
            button.setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    UiText.format(
                                            "%s · %s",
                                            UiText.text(NAMES[i]), Setting.colorHex(color)))));
            addRenderableWidget(button);
        }
        hex =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 46,
                                top + 84,
                                panelWidth - 144,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Hex color")));
        hex.setMaxLength(9);
        hex.setTooltip(Tooltip.create(UiText.component("Hex: #RRGGBB or #RRGGBBAA (alpha last).")));
        hex.setResponder(
                value -> {
                    if (syncing) return;
                    boolean valid = setting.edit(value);
                    hex.setTextColor(valid ? TEXT : RED);
                    if (!valid) {
                        hexDraft = value;
                        showError(
                                UiText.format(
                                        "Use #RRGGBB or #RRGGBBAA. Using %s.",
                                        setting.displayValue()));
                    }
                    if (valid) {
                        changed.run();
                        syncFields(hex);
                    }
                });
        Setting<Double> faceOpacity = faceOpacity();
        int fields = channels.length + (faceOpacity == null ? 0 : 1);
        int channelWidth = (panelWidth - 32 - 8 * (fields - 1)) / fields;
        for (int i = 0; i < channels.length; i++) {
            final int channel = i;
            EditBox field =
                    addRenderableWidget(
                            new PocketEditBox(
                                    font,
                                    left + 16 + i * (channelWidth + 8),
                                    top + 128,
                                    channelWidth,
                                    PocketStyle.CONTROL_HEIGHT,
                                    UiText.component(CHANNEL_NAMES[i])));
            channels[i] = field;
            field.setMaxLength(3);
            field.setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    i == 3
                                            ? UiText.text("Alpha: 0 transparent, 255 opaque.")
                                            : UiText.format(
                                                    "%s channel: 0–255",
                                                    UiText.text(CHANNEL_NAMES[i])))));
            field.setResponder(
                    value -> {
                        if (syncing) return;
                        try {
                            if (!value.matches("[0-9]{1,3}")) throw new IllegalArgumentException();
                            int number = Integer.parseInt(value);
                            if (number > 255) throw new IllegalArgumentException();
                            int shift = CHANNEL_SHIFTS[channel];
                            setting.edit(
                                    Setting.colorHex(
                                            (color() & ~(255 << shift)) | (number << shift)));
                            changed.run();
                            field.setTextColor(TEXT);
                            syncFields(field);
                        } catch (IllegalArgumentException exception) {
                            channelDrafts[channel] = value;
                            field.setTextColor(RED);
                            showError(
                                    UiText.format(
                                            "%s: enter 0–255. Using %s.",
                                            UiText.text(CHANNEL_NAMES[channel]),
                                            (color() >>> CHANNEL_SHIFTS[channel]) & 255));
                        }
                    });
        }
        faces = null;
        if (faceOpacity != null) {
            EditBox field =
                    addRenderableWidget(
                            new PocketEditBox(
                                    font,
                                    left + 16 + channels.length * (channelWidth + 8),
                                    top + 128,
                                    channelWidth,
                                    PocketStyle.CONTROL_HEIGHT,
                                    UiText.component("Face opacity")));
            faces = field;
            field.setMaxLength(3);
            field.setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    "Filled-face opacity: 0 transparent, 255 opaque. Independent of outline alpha; requires Faces to be on.")));
            field.setResponder(
                    value -> {
                        if (syncing) return;
                        if (value.matches("[0-9]{1,3}") && faceOpacity.edit(value)) {
                            changed.run();
                            field.setTextColor(TEXT);
                            syncFields(field);
                        } else {
                            facesDraft = value;
                            field.setTextColor(RED);
                            showError(
                                    UiText.format(
                                            "Face opacity: enter 0–255. Using %s.",
                                            faceOpacity.displayValue()));
                        }
                    });
        }
        fillSwitch = null;
        if (fill != null && faces != null) {
            // The switch replaces the field's caption: "Faces" with its on/off state. It is only
            // as tall as the track, so it sits on the caption line above the field.
            fillSwitch =
                    new SwitchButton(
                            UiText.component(fill.get() ? "On" : "Off"),
                            UiText.component("Faces"),
                            fill::get,
                            button -> {
                                fill.edit(Boolean.toString(!fill.get()));
                                syncFill();
                                changed.run();
                            });
            fillSwitch.setTooltip(
                    Tooltip.create(
                            UiText.component("Fill the shape's faces, at the opacity below.")));
            fillSwitch.setHeight(PocketStyle.SWITCH_HEIGHT);
            fillSwitch.setPosition(faces.getRight() - fillSwitch.getWidth() + 4, top + 114);
            addRenderableWidget(fillSwitch);
            syncFill();
        }
        int buttonWidth = Math.min(80, (panelWidth - 48) / 3);
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component("Reset"),
                                button -> {
                                    setting.reset();
                                    if (faceOpacity != null) faceOpacity.reset();
                                    if (fill != null) fill.reset();
                                    syncFill();
                                    changed.run();
                                    syncFields(null);
                                })
                        .bounds(left + 16, top + 200, buttonWidth, PocketStyle.CONTROL_HEIGHT)
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                fill == null
                                                        ? "Restore the default color."
                                                        : "Restore the default color and faces.")))
                        .build());
        addRenderableWidget(
                PocketStyle.button(
                                UiText.component("Cancel"),
                                button -> {
                                    setting.edit(initialColor);
                                    if (faceOpacity != null) faceOpacity.edit(initialFaces);
                                    if (fill != null) fill.edit(initialFill);
                                    changed.run();
                                    onClose();
                                })
                        .bounds(
                                left + (panelWidth - buttonWidth) / 2,
                                top + 200,
                                buttonWidth,
                                PocketStyle.CONTROL_HEIGHT)
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Discard changes made since opening the picker.")))
                        .build());
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), button -> onClose())
                        .primary()
                        .bounds(
                                left + panelWidth - 16 - buttonWidth,
                                top + 200,
                                buttonWidth,
                                PocketStyle.CONTROL_HEIGHT)
                        .build());
        feedback = addRenderableWidget(new ValidationFeedback(font));
        feedback.setRectangle(panelWidth - 32, 36, left + 16, top + 156);
        String savedHexDraft = hexDraft;
        String savedFacesDraft = facesDraft;
        String[] savedChannelDrafts = channelDrafts.clone();
        syncFields(null);
        if (savedHexDraft != null) hex.setValue(savedHexDraft);
        if (savedFacesDraft != null && faces != null) faces.setValue(savedFacesDraft);
        for (int i = 0; i < channels.length; i++)
            if (savedChannelDrafts[i] != null) channels[i].setValue(savedChannelDrafts[i]);
    }

    private int color() {
        return (Integer) setting.get();
    }

    /** The switch's label and the opacity field follow the faces setting. */
    private void syncFill() {
        if (fillSwitch == null) return;
        fillSwitch.setMessage(UiText.component(fill.get() ? "On" : "Off"));
        faces.setEditable(fill.get());
    }

    @SuppressWarnings("unchecked")
    private Setting<Double> faceOpacity() {
        return ((Setting<Integer>) setting).faceOpacity();
    }

    private void setRgb(int color) {
        setting.edit(Setting.colorHex((color() & 0xFF000000) | (color & 0xFFFFFF)));
        changed.run();
        syncFields(null);
    }

    private void showError(String message) {
        feedback.setMessage(UiText.component(message));
        feedback.visible = true;
        feedback.setHeight(
                Math.min(
                        36, font.split(UiText.component(message), panelWidth - 44).size() * 9 + 8));
    }

    private void syncFields(EditBox source) {
        hexDraft = null;
        facesDraft = null;
        Arrays.fill(channelDrafts, null);
        if (feedback != null) feedback.visible = false;
        syncing = true;
        if (hex != source) {
            hex.setValue(setting.displayValue());
            hex.setTextColor(TEXT);
        }
        for (int i = 0; i < channels.length; i++) {
            if (channels[i] != source) {
                channels[i].setValue(Integer.toString((color() >>> CHANNEL_SHIFTS[i]) & 255));
                channels[i].setTextColor(TEXT);
            }
        }
        if (faces != null && faces != source) {
            faces.setValue(faceOpacity().displayValue());
            faces.setTextColor(TEXT);
        }
        syncing = false;
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left, top, panelWidth);
        graphics.text(font, UiText.text("Hex"), left + 16, top + 91, MUTED, false);
        for (int i = 0; i < CHANNEL_NAMES.length; i++) {
            // The faces switch can reach left over the last channel's caption.
            int room = channels[i].getWidth();
            if (fillSwitch != null && fillSwitch.getX() < channels[i].getRight())
                room = Math.min(room, fillSwitch.getX() - channels[i].getX() - 4);
            graphics.text(
                    font,
                    PocketStyle.fit(font, UiText.text(CHANNEL_NAMES[i]), room),
                    channels[i].getX(),
                    top + 116,
                    MUTED,
                    false);
        }
        if (faces != null && fill == null)
            graphics.text(
                    font,
                    PocketStyle.fit(font, UiText.text("Faces"), faces.getWidth()),
                    faces.getX(),
                    top + 116,
                    MUTED,
                    false);
        int previewX = left + panelWidth - 72;
        if (faces == null) PocketStyle.colorSample(graphics, previewX, top + 84, 48, 20, color());
        else {
            // A face swatch framed by the outline color, as a filled box would look; empty
            // while its faces are off.
            boolean filled = fill == null || fill.get();
            PocketStyle.colorSample(
                    graphics,
                    previewX,
                    top + 84,
                    48,
                    20,
                    Setting.withAlpha(color(), filled ? faceOpacity().get().intValue() : 0));
            int outline = color();
            graphics.fill(previewX, top + 84, previewX + 48, top + 87, outline);
            graphics.fill(previewX, top + 101, previewX + 48, top + 104, outline);
            graphics.fill(previewX, top + 87, previewX + 3, top + 101, outline);
            graphics.fill(previewX + 45, top + 87, previewX + 48, top + 101, outline);
        }
        graphics.outline(previewX, top + 84, 48, 20, PocketStyle.LINE);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
