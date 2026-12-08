package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.screen.PocketSettingsScreen.SectionKey;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Constructs settings controls and lays out their rows from metadata. */
final class SettingsRows {
    private static final int GREEN = PocketStyle.GREEN & 0xFFFFFF;
    private static final int OFF = PocketStyle.MUTED & 0xFFFFFF;
    private static final int TEXT = PocketStyle.TEXT;
    private static final int MUTED = PocketStyle.MUTED;
    static final int SUBSECTION_INDENT = 6;
    private static final int TEXT_TOP = 4;
    private static final int DESCRIPTION_GAP = 2;
    private static final int LINE_HEIGHT = 9;
    private static final int CONTROL_TOP = 4;
    private static final int STACK_GAP = 4;
    private static final int BOTTOM_PADDING = 2;
    private final PocketSettingsScreen screen;
    private final Minecraft minecraft;
    private final Font font;

    SettingsRows(PocketSettingsScreen screen, Minecraft minecraft, Font font) {
        this.screen = screen;
        this.minecraft = minecraft;
        this.font = font;
    }

    Row heading(String label, SectionKey key) {
        return new Row(label, key);
    }

    Row heading(String label, SectionKey key, int indent, Setting<?> toggle) {
        return new Row(label, key, indent, toggle);
    }

    Row setting(Setting<?> setting) {
        return new Row(setting);
    }

    private AbstractWidget colorControl(Setting<?> color, int width, boolean showHex) {
        ColorSwatchButton button =
                new ColorSwatchButton(
                        UiText.component(color.label()),
                        () -> (Integer) color.get(),
                        width,
                        showHex,
                        ignored -> minecraft.gui.setScreen(new ColorPickerScreen(screen, color)));
        @SuppressWarnings("unchecked")
        Setting<Double> opacity = ((Setting<Integer>) color).faceOpacity();
        @SuppressWarnings("unchecked")
        Setting<Boolean> fill = ((Setting<Integer>) color).faceFill();
        String detail = color.displayValue();
        if (fill != null)
            detail +=
                    "\n"
                            + (fill.get()
                                    ? UiText.format(
                                            "Faces filled at %s/255",
                                            opacity == null ? "255" : opacity.displayValue())
                                    : UiText.text("Faces not filled"));
        button.setTooltip(Tooltip.create(Component.literal(color.label() + "\n" + detail)));
        return button;
    }

    private static Component optionLabel(Setting.Option option) {
        boolean enabled = (Boolean) option.setting().get();
        return UiText.component("%s: %s", option.label(), UiText.text(enabled ? "On" : "Off"))
                .withStyle(style -> style.withColor(enabled ? GREEN : OFF));
    }

    private static Component valueLabel(Setting<?> setting) {
        String value =
                setting.kind() == Setting.Kind.BOOLEAN
                        ? ((Boolean) setting.get() ? "On" : "Off")
                        : setting.displayValue();
        int color =
                switch (value.toLowerCase(Locale.ROOT)) {
                    case "on", "true", "enabled", "yes" -> GREEN;
                    case "off", "false", "disabled", "no" -> OFF;
                    default -> TEXT & 0xFFFFFF;
                };
        Component label =
                switch (setting.kind()) {
                    case BOOLEAN, CHOICE -> UiText.component(value);
                    default -> Component.literal(value);
                };
        return label.copy().withStyle(style -> style.withColor(color));
    }

    final class Row extends WidgetRow<Row> {
        private final String heading;
        private final SectionKey headingKey;
        private final Setting<?> setting;
        private final AbstractWidget control;
        private final List<AbstractWidget> controls;
        private final boolean stacked;
        private final List<FormattedCharSequence> label;
        private final List<FormattedCharSequence> description;
        private final int indent;
        private final int unitWidth;
        private boolean valid = true;
        private String tooltipState = "";

        Row(String heading, SectionKey key) {
            this(heading, key, 0, null);
        }

        Row(String heading, SectionKey key, int indent, Setting<?> subsectionToggle) {
            this.heading = heading;
            headingKey = key;
            this.indent = indent;
            setting = null;
            boolean expanded = screen.sectionExpanded(key);
            control =
                    new Button(
                            0,
                            0,
                            100,
                            PocketStyle.CONTROL_HEIGHT,
                            UiText.component("%s %s", expanded ? "▾" : "▸", UiText.text(heading)),
                            button -> {
                                screen.toggleSection(key);
                            },
                            narration ->
                                    UiText.component(
                                            expanded ? "Collapse %s" : "Expand %s",
                                            UiText.text(heading))) {
                        @Override
                        protected void extractContents(
                                GuiGraphicsExtractor graphics,
                                int mouseX,
                                int mouseY,
                                float delta) {
                            PocketStyle.row(
                                    graphics,
                                    getX(),
                                    getY(),
                                    getWidth(),
                                    getHeight(),
                                    isHoveredOrFocused(),
                                    false);
                            if (isFocused() && minecraft.getLastInputType().isKeyboard())
                                graphics.outline(
                                        getX(),
                                        getY(),
                                        getWidth(),
                                        getHeight(),
                                        PocketStyle.SIGNAL);
                            PocketStyle.chevron(graphics, getX() + 5, getY() + 10, expanded, MUTED);
                            PocketStyle.section(
                                    graphics,
                                    font,
                                    UiText.text(heading),
                                    getX() + 14,
                                    getY() + 6,
                                    getWidth() - 14);
                        }
                    };
            control.active = screen.query().isBlank();
            if (!screen.query().isBlank())
                control.setTooltip(
                        Tooltip.create(UiText.component("Clear search to collapse sections.")));
            if (subsectionToggle == null) controls = List.of(control);
            else {
                Button toggle =
                        new SwitchButton(
                                        valueLabel(subsectionToggle),
                                        null,
                                        () -> (Boolean) subsectionToggle.get(),
                                        button -> {
                                            subsectionToggle.edit(
                                                    Boolean.toString(
                                                            !((Boolean) subsectionToggle.get())));
                                            button.setMessage(valueLabel(subsectionToggle));
                                        })
                                .named(Component.literal(subsectionToggle.label()))
                                .dimmedWhen(() -> !subsectionToggle.prerequisite().isEmpty());
                controls = List.of(control, toggle);
            }
            stacked = false;
            label = List.of();
            description = List.of();
            unitWidth = 0;
        }

        Row(Setting<?> setting) {
            this.setting = setting;
            heading = null;
            headingKey = null;
            indent = setting.subsection().isEmpty() ? 0 : SUBSECTION_INDENT;
            int rowWidth = screen.rowWidth() - 4 - indent;
            int controlWidth =
                    switch (setting.kind()) {
                        case BOOLEAN -> PocketStyle.SWITCH_WIDTH + 8;
                        case NUMBER -> 74;
                        case CHOICE -> Math.min(120, rowWidth / 2);
                        case TEXT -> rowWidth - 12;
                        case COLOR -> 86;
                    };
            List<AbstractWidget> extra = new ArrayList<>();
            for (Setting.Option option : setting.options()) {
                Setting<?> adjacent = option.setting();
                if (adjacent.kind() == Setting.Kind.COLOR)
                    extra.add(colorControl(adjacent, 22, false));
                else {
                    Button optionSwitch =
                            new SwitchButton(
                                            optionLabel(option),
                                            Component.literal(option.label()),
                                            () -> (Boolean) adjacent.get(),
                                            button -> {
                                                adjacent.edit(
                                                        Boolean.toString(
                                                                !((Boolean) adjacent.get())));
                                                button.setMessage(optionLabel(option));
                                            })
                                    .dimmedWhen(() -> !setting.prerequisite().isEmpty());
                    if (!adjacent.description().isBlank())
                        optionSwitch.setTooltip(
                                Tooltip.create(UiText.component(adjacent.description())));
                    extra.add(optionSwitch);
                }
            }
            unitWidth =
                    setting.kind() == Setting.Kind.NUMBER && !setting.unit().isEmpty()
                            ? font.width(setting.unit()) + 4
                            : 0;
            int controlsWidth =
                    controlWidth
                            + unitWidth
                            + extra.stream().mapToInt(widget -> widget.getWidth() + 4).sum();
            stacked = setting.kind() != Setting.Kind.TEXT && rowWidth - controlsWidth - 22 < 90;
            int textWidth =
                    setting.kind() == Setting.Kind.TEXT || stacked
                            ? rowWidth - 12
                            : rowWidth - controlsWidth - 22;
            label = font.split(Component.literal(setting.label()), textWidth);
            // A declared summary sits right under the label, two lines at most; a text field shows
            // it as its placeholder instead. Everything else lives in the tooltip.
            String summary = setting.summary();
            List<FormattedCharSequence> summaryLines =
                    font.split(Component.literal(summary), textWidth);
            description =
                    summary.isBlank() || screen.compact() || setting.kind() == Setting.Kind.TEXT
                            ? List.of()
                            : List.copyOf(
                                    summaryLines.subList(0, Math.min(2, summaryLines.size())));
            if (setting.kind() == Setting.Kind.BOOLEAN) {
                control =
                        new SwitchButton(
                                        valueLabel(setting),
                                        null,
                                        () -> (Boolean) setting.get(),
                                        button -> {
                                            setting.edit(
                                                    Boolean.toString(!((Boolean) setting.get())));
                                            button.setMessage(valueLabel(setting));
                                        })
                                .named(Component.literal(setting.label()))
                                .dimmedWhen(() -> !setting.prerequisite().isEmpty());
            } else if (setting.kind() == Setting.Kind.CHOICE) {
                control =
                        CategoryDropdownScreen.button(
                                screen,
                                setting.label(),
                                setting.choices(),
                                setting.displayValue(),
                                choice -> setting.edit(choice),
                                0,
                                0,
                                controlWidth);
            } else if (setting.kind() == Setting.Kind.COLOR) {
                control = colorControl(setting, controlWidth, true);
            } else {
                EditBox edit =
                        new PocketEditBox(
                                font,
                                0,
                                0,
                                controlWidth,
                                PocketStyle.CONTROL_HEIGHT,
                                Component.literal(setting.label()));
                edit.setMaxLength(
                        setting.kind() == Setting.Kind.TEXT ? Setting.MAX_TEXT_LENGTH : 24);
                if (setting.kind() == Setting.Kind.TEXT && !summary.isBlank())
                    edit.setHint(UiText.component(summary));
                edit.setValue(
                        setting.kind() == Setting.Kind.NUMBER
                                ? screen.numberDraft(setting)
                                : setting.displayValue());
                valid = setting.kind() != Setting.Kind.NUMBER || !screen.hasNumberDraft(setting);
                edit.setTextColor(valid ? TEXT : PocketStyle.RED);
                edit.setResponder(
                        value -> {
                            valid = setting.edit(value);
                            if (setting.kind() == Setting.Kind.NUMBER)
                                screen.numberDraft(setting, value, valid);
                            edit.setTextColor(valid ? TEXT : PocketStyle.RED);
                        });
                control = edit;
            }
            controls = new ArrayList<>();
            controls.add(control);
            controls.addAll(extra);
        }

        private String number(double value) {
            return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
        }

        private boolean controlBelow() {
            return setting.kind() == Setting.Kind.TEXT || stacked;
        }

        /** Label and summary, as one block of text. */
        private int textHeight() {
            return TEXT_TOP
                    + label.size() * LINE_HEIGHT
                    + (description.isEmpty()
                            ? 0
                            : DESCRIPTION_GAP + description.size() * LINE_HEIGHT);
        }

        /**
         * Where the label starts: a lone one-line label is centered on the control beside it, so
         * the row reads as one line.
         */
        private int labelTop() {
            return !controlBelow() && description.isEmpty() && label.size() == 1
                    ? CONTROL_TOP + (PocketStyle.CONTROL_HEIGHT - 8) / 2
                    : TEXT_TOP;
        }

        private int mainHeight() {
            return controlBelow()
                    ? textHeight() + STACK_GAP + PocketStyle.CONTROL_HEIGHT
                    : Math.max(textHeight(), CONTROL_TOP + PocketStyle.CONTROL_HEIGHT);
        }

        Object focusKey() {
            return setting == null ? headingKey : setting.key();
        }

        int rowHeight() {
            if (heading != null) return PocketStyle.CONTROL_HEIGHT + CONTENT_PADDING * 2;
            return mainHeight() + BOTTOM_PADDING + CONTENT_PADDING * 2;
        }

        @Override
        protected void position() {
            if (control == null) return;
            if (heading != null) {
                control.setX(getContentX() + 6 + indent);
                control.setY(getContentY());
                control.setWidth(getContentWidth() - 12 - indent - (controls.size() > 1 ? 64 : 0));
                if (controls.size() > 1) {
                    AbstractWidget toggle = controls.get(1);
                    toggle.setX(getContentRight() - 6 - toggle.getWidth());
                    toggle.setY(getContentY());
                }
                return;
            }
            int groupWidth =
                    controls.stream().mapToInt(AbstractWidget::getWidth).sum()
                            + (controls.size() - 1) * 4
                            + unitWidth;
            int x =
                    setting.kind() == Setting.Kind.TEXT
                            ? getContentX() + 6 + indent
                            : getContentRight() - groupWidth - 6;
            int y =
                    controlBelow()
                            ? getContentY() + textHeight() + STACK_GAP
                            : getContentY() + CONTROL_TOP;
            for (AbstractWidget widget : controls) {
                widget.setX(x);
                widget.setY(y);
                x += widget.getWidth() + 4 + (widget == control ? unitWidth : 0);
            }
        }

        @Override
        public void extractContent(
                GuiGraphicsExtractor graphics,
                int mouseX,
                int mouseY,
                boolean hovered,
                float delta) {
            if (heading != null) {
                position();
                controls.forEach(
                        widget -> widget.extractRenderState(graphics, mouseX, mouseY, delta));
                return;
            }
            PocketStyle.row(graphics, getX(), getY(), getWidth(), getHeight(), hovered, false);
            String prerequisite = setting.prerequisite();
            boolean applies = prerequisite.isEmpty();
            // Name in full white, its summary clearly quieter; a setting waiting on another one
            // fades back, and an invalid number turns its name red.
            // A switch row also shows its value in its name: bright when on, a step down when
            // off, faint while it waits on another setting.
            boolean toggle = setting.kind() == Setting.Kind.BOOLEAN;
            boolean on = toggle && (Boolean) setting.get();
            int labelColor =
                    !valid
                            ? PocketStyle.RED
                            : !applies
                                    ? PocketStyle.FAINT
                                    : toggle && !on ? PocketStyle.TEXT_OFF : TEXT;
            int y = getContentY() + labelTop();
            for (FormattedCharSequence line : label) {
                graphics.text(font, line, getContentX() + 6 + indent, y, labelColor, false);
                y += LINE_HEIGHT;
            }
            y += DESCRIPTION_GAP;
            for (FormattedCharSequence line : description) {
                graphics.text(
                        font,
                        line,
                        getContentX() + 6 + indent,
                        y,
                        applies ? MUTED : PocketStyle.FAINT,
                        false);
                y += LINE_HEIGHT;
            }
            graphics.fill(
                    getX() + 4,
                    getY() + getHeight() - 1,
                    getX() + getWidth() - 4,
                    getY() + getHeight(),
                    PocketStyle.LINE);
            position();
            if (unitWidth > 0)
                graphics.text(
                        font,
                        setting.unit(),
                        control.getRight() + 4,
                        control.getY() + 5,
                        MUTED,
                        false);
            // The tooltip adds what the row does not already show: never the label again.
            List<String> details = new ArrayList<>();
            // A summary the compact layout has no room for moves into the tooltip.
            if (description.isEmpty()
                    && setting.kind() != Setting.Kind.TEXT
                    && !setting.summary().isBlank()) details.add(setting.summary());
            String explanation = setting.description();
            if (!explanation.isBlank() && !explanation.equals(setting.summary()))
                details.add(explanation);
            if (setting.kind() == Setting.Kind.NUMBER)
                details.add(
                        UiText.format(
                                        setting.integral()
                                                ? "Allowed: whole numbers from %s to %s"
                                                : "Allowed: %s to %s",
                                        number(setting.min()),
                                        number(setting.max()))
                                + (setting.unit().isEmpty() ? "" : " " + setting.unit()));
            if (!valid) details.add(UiText.format("Using %s.", setting.displayValue()));
            if (!prerequisite.isEmpty())
                details.add(UiText.format("Turn on %s for this to apply.", prerequisite));
            String tooltip = String.join("\n", details);
            if (!tooltip.equals(tooltipState)) {
                control.setTooltip(
                        tooltip.isEmpty() ? null : Tooltip.create(UiText.component(tooltip)));
                tooltipState = tooltip;
            }
            controls.forEach(widget -> widget.extractRenderState(graphics, mouseX, mouseY, delta));
            if (hovered
                    && !tooltip.isEmpty()
                    && controls.stream().noneMatch(widget -> widget.isMouseOver(mouseX, mouseY))) {
                graphics.setTooltipForNextFrame(
                        font,
                        font.split(UiText.component(tooltip), Math.min(300, screen.width - 24)),
                        mouseX,
                        mouseY);
            }
        }

        @Override
        protected List<? extends AbstractWidget> widgets() {
            return controls;
        }
    }
}
