package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * Form rows for attribute editors: a label column on the left and 18-pixel controls on the right.
 * Sections are collapsible headers; {@link #visible} drops the rows of collapsed sections.
 */
final class FormRows {
    static final int CONTROL = PocketStyle.CONTROL_HEIGHT, ROW = CONTROL + 2;

    private final Font font;
    private final Runnable changed;
    private final Set<String> collapsed;
    private final Runnable rebuild;
    private final Map<PocketList.Row, String> headers = new IdentityHashMap<>();

    /** The widest set of controls any row needs, so every row's label column can match. */
    private int widestControls;

    /** With collapsible sections: {@code collapsed} holds closed section keys. */
    FormRows(Font font, Runnable changed, Set<String> collapsed, Runnable rebuild) {
        this.font = font;
        this.changed = changed;
        this.collapsed = collapsed;
        this.rebuild = rebuild;
    }

    static int labelWidth(int rowWidth) {
        return Math.clamp(rowWidth * 2 / 5, 56, 130);
    }

    /**
     * The label column for this form: the usual width, narrowed for every row alike when some row's
     * controls need the room, so controls always line up.
     */
    int labelColumn(int rowWidth) {
        return Math.max(40, Math.min(labelWidth(rowWidth), rowWidth - widestControls));
    }

    /** The rows to show: everything except the contents of collapsed sections. */
    List<PocketList.Row> visible(List<PocketList.Row> rows) {
        if (collapsed == null) return rows;
        List<PocketList.Row> shown = new ArrayList<>();
        boolean hidden = false;
        for (var row : rows) {
            String key = headers.get(row);
            if (key != null) {
                hidden = collapsed.contains(key);
                shown.add(row);
            } else if (!hidden) shown.add(row);
        }
        return shown;
    }

    /** A collapsible section header, with optional action buttons on its right. */
    PocketList.Row section(String key, Component title, List<Button> actions) {
        return section(key, title, actions, Component::empty);
    }

    /**
     * A collapsible section header. Its actions show while it is open; {@code summary} (such as "2
     * set") shows on the right, so a closed section still says what it holds.
     */
    PocketList.Row section(
            String key, Component title, List<Button> actions, Supplier<Component> summary) {
        boolean collapsible = collapsed != null;
        boolean open = !collapsible || !collapsed.contains(key);
        List<Button> shownActions = open ? actions : List.of();
        int reserved = 0;
        for (Button action : shownActions) reserved += action.getWidth() + PocketStyle.GAP;
        int actionsWidth = reserved;
        Button header =
                new PocketButton(
                        0,
                        0,
                        100,
                        CONTROL,
                        title,
                        button -> {
                            if (!collapsible) return;
                            if (!collapsed.remove(key)) collapsed.add(key);
                            rebuild.run();
                        },
                        narration ->
                                collapsible
                                        ? UiText.component(
                                                collapsed.contains(key)
                                                        ? "Expand %s"
                                                        : "Collapse %s",
                                                title)
                                        : title.copy()) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        if (collapsible && (isHovered() || keyboardFocused()))
                            graphics.fill(
                                    getX(),
                                    getY(),
                                    getRight(),
                                    getBottom(),
                                    PocketStyle.HOVER_WASH);
                        if (keyboardFocused())
                            graphics.outline(
                                    getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
                        int x = getX() + 2;
                        if (collapsible) {
                            PocketStyle.chevron(
                                    graphics,
                                    x + 3,
                                    getY() + getHeight() / 2,
                                    open,
                                    isHovered() ? PocketStyle.TEXT : PocketStyle.MUTED);
                            x += 12;
                        }
                        String note = summary.get().getString();
                        int noteWidth = note.isEmpty() ? 0 : font.width(note) + 8;
                        String text =
                                PocketStyle.fit(
                                        font,
                                        getMessage().getString(),
                                        getRight() - x - 6 - noteWidth);
                        graphics.text(
                                font,
                                text,
                                x,
                                getY() + (getHeight() - 8) / 2,
                                PocketStyle.TEXT,
                                false);
                        if (!note.isEmpty())
                            graphics.text(
                                    font,
                                    note,
                                    getRight() - font.width(note) - 4,
                                    getY() + (getHeight() - 8) / 2,
                                    PocketStyle.SIGNAL,
                                    false);
                    }
                };
        List<AbstractWidget> widgets = new ArrayList<>();
        widgets.add(header);
        widgets.addAll(shownActions);
        var row =
                new PocketList.Row(
                                CONTROL + 7,
                                widgets,
                                r -> {
                                    header.setRectangle(
                                            r.getWidth() - actionsWidth,
                                            CONTROL,
                                            r.getX(),
                                            r.getY() + 5);
                                    int x = r.getX() + r.getWidth();
                                    for (int i = shownActions.size() - 1; i >= 0; i--) {
                                        Button action = shownActions.get(i);
                                        x -= action.getWidth();
                                        action.setRectangle(
                                                action.getWidth(), CONTROL, x, r.getY() + 5);
                                        x -= PocketStyle.GAP;
                                    }
                                },
                                // A rule above every section separates the groups.
                                (r, graphics, mouseX, mouseY, hovered, delta) ->
                                        graphics.fill(
                                                r.getX(),
                                                r.getY() + 1,
                                                r.getX() + r.getWidth(),
                                                r.getY() + 2,
                                                PocketStyle.LINE))
                        .withFocusKey("section:" + key);
        headers.put(row, key);
        return row;
    }

    /** A quiet row that shows or hides more rows below it, such as rarely used options. */
    PocketList.Row disclosure(
            String key, Component label, Component tooltip, BooleanSupplier open, Runnable toggle) {
        Button button =
                new PocketButton(
                        0,
                        0,
                        100,
                        CONTROL,
                        label,
                        ignored -> toggle.run(),
                        narration ->
                                UiText.component(
                                        open.getAsBoolean() ? "Hide %s" : "Show %s", label)) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        boolean hover = isHovered() || keyboardFocused();
                        if (hover)
                            graphics.fill(
                                    getX(),
                                    getY(),
                                    getRight(),
                                    getBottom(),
                                    PocketStyle.HOVER_WASH);
                        if (keyboardFocused())
                            graphics.outline(
                                    getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
                        int color = hover ? PocketStyle.TEXT : PocketStyle.MUTED;
                        PocketStyle.chevron(
                                graphics,
                                getX() + 5,
                                getY() + getHeight() / 2,
                                open.getAsBoolean(),
                                color);
                        graphics.text(
                                font,
                                PocketStyle.fit(font, getMessage().getString(), getWidth() - 20),
                                getX() + 14,
                                getY() + (getHeight() - 8) / 2,
                                color,
                                false);
                    }
                };
        if (tooltip != null) button.setTooltip(Tooltip.create(tooltip));
        return new PocketList.Row(
                        ROW,
                        List.of(button),
                        row -> button.setRectangle(row.getWidth(), CONTROL, row.getX(), row.getY()),
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                .withFocusKey(key);
    }

    /**
     * A field showing an item or entity with its icon; clicking opens a picker. When {@code
     * clearable} holds, a {@code ×} beside it goes back to the default.
     */
    PocketList.Row entry(
            String key,
            Component label,
            Component tooltip,
            Supplier<ItemStack> icon,
            Supplier<Component> name,
            Runnable choose,
            BooleanSupplier clearable,
            Runnable clear) {
        Button field = entryButton(icon, name, button -> choose.run());
        List<Control> controls = new ArrayList<>();
        controls.add(Control.flex(field));
        if (clearable.getAsBoolean()) {
            Button reset =
                    PocketStyle.button(
                                    Component.literal("×"),
                                    button -> {
                                        clear.run();
                                        changed.run();
                                        // Rebuilt without the ×, until something is chosen again.
                                        rebuild.run();
                                    })
                            .quiet()
                            .createNarration(n -> UiText.component("Reset %s", label))
                            .build();
            controls.add(new Control(reset, CONTROL));
        }
        return labeled(key, label, tooltip, controls);
    }

    /** A dropdown-like button that shows an icon and a name. */
    static Button entryButton(
            Supplier<ItemStack> icon, Supplier<Component> name, Button.OnPress press) {
        return new PocketButton(0, 0, 60, CONTROL, name.get(), press, n -> n.get()) {
            @Override
            public Component getMessage() {
                return name.get();
            }

            @Override
            protected void extractContents(
                    GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                var font = Minecraft.getInstance().font;
                boolean hover = isHovered() || keyboardFocused();
                PocketStyle.dropdown(
                        graphics,
                        font,
                        getMessage(),
                        icon.get(),
                        getX(),
                        getY(),
                        getWidth(),
                        getHeight(),
                        false,
                        hover,
                        active);
                if (keyboardFocused())
                    graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
            }
        };
    }

    /**
     * A section header without actions. {@code key} is a stable English ID, so which sections are
     * closed does not depend on the language.
     */
    PocketList.Row heading(String key, Component title) {
        return section(key, title, List.of());
    }

    PocketList.Row note(Component text, int color, int width) {
        return PocketList.text(font, width, text, color);
    }

    PocketList.Row toggle(
            String key, Component label, Component tooltip, BooleanSupplier value, Runnable flip) {
        Button toggle =
                new PocketButton(
                        0,
                        0,
                        100,
                        CONTROL,
                        label,
                        button -> {
                            flip.run();
                            changed.run();
                        },
                        narration ->
                                UiText.component(
                                        "%s: %s",
                                        label, UiText.text(value.getAsBoolean() ? "On" : "Off"))) {
                    @Override
                    protected void extractContents(
                            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                        boolean on = value.getAsBoolean();
                        boolean keyboard = keyboardFocused();
                        if (active && (isHovered() || keyboard))
                            graphics.fill(
                                    getX(),
                                    getY(),
                                    getRight(),
                                    getBottom(),
                                    PocketStyle.HOVER_WASH);
                        if (keyboard)
                            graphics.outline(
                                    getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
                        // The switch sits in the control column, in line with the other rows'
                        // controls.
                        int trackX = getX() + labelColumn(getWidth());
                        graphics.text(
                                font,
                                PocketStyle.fit(
                                        font, getMessage().getString(), trackX - getX() - 8),
                                getX() + 2,
                                getY() + (getHeight() - 8) / 2,
                                !active
                                        ? PocketStyle.FAINT
                                        : on || isHovered() ? PocketStyle.TEXT : PocketStyle.MUTED,
                                false);
                        PocketStyle.switchTrack(
                                graphics,
                                trackX,
                                getY() + (getHeight() - PocketStyle.SWITCH_HEIGHT) / 2,
                                on,
                                active,
                                isHovered());
                    }
                };
        if (tooltip != null) toggle.setTooltip(Tooltip.create(tooltip));
        return new PocketList.Row(
                        CONTROL + 1,
                        List.of(toggle),
                        row -> toggle.setRectangle(row.getWidth(), CONTROL, row.getX(), row.getY()),
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                .withFocusKey(key);
    }

    /** A control with its fixed width; zero shares what is left. */
    record Control(AbstractWidget widget, int width) {
        static Control flex(AbstractWidget widget) {
            return new Control(widget, 0);
        }
    }

    /** A muted label on the left, then controls laid out left to right. */
    PocketList.Row labeled(
            String key,
            Component label,
            IntSupplier labelColor,
            Component tooltip,
            List<Control> controls) {
        return labeled(key, label, labelColor, tooltip, controls, 0);
    }

    /**
     * {@code controlsWidth} is the room the controls need to show their labels in full; the label
     * column gives way to it on narrow panes.
     */
    PocketList.Row labeled(
            String key,
            Component label,
            IntSupplier labelColor,
            Component tooltip,
            List<Control> controls,
            int controlsWidth) {
        List<AbstractWidget> widgets =
                new ArrayList<>(controls.stream().map(Control::widget).toList());
        int height = CONTROL;
        for (AbstractWidget widget : widgets)
            if (widget instanceof WrappedTextField) height = Math.max(height, widget.getHeight());
        int rowHeight = height + 3;
        widestControls = Math.max(widestControls, controlsWidth);
        return new PocketList.Row(
                        rowHeight,
                        widgets,
                        row -> {
                            int labelWidth = labelColumn(row.getWidth());
                            layoutControls(
                                    controls,
                                    row.getX() + labelWidth,
                                    row.getX() + row.getWidth(),
                                    row.getY() + 1,
                                    3,
                                    12,
                                    true);
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int labelWidth = labelColumn(row.getWidth());
                            String text = PocketStyle.fit(font, label.getString(), labelWidth - 6);
                            graphics.text(
                                    font,
                                    text,
                                    row.getX() + 2,
                                    row.getY() + 5,
                                    labelColor.getAsInt(),
                                    false);
                            if (hovered
                                    && useful(label, tooltip)
                                    && mouseX >= row.getX()
                                    && mouseX < row.getX() + labelWidth
                                    && mouseY >= row.getY()
                                    && mouseY < row.getY() + rowHeight)
                                // The label is right there; the tooltip only adds to it.
                                graphics.setTooltipForNextFrame(
                                        font, font.split(tooltip, 220), mouseX, mouseY);
                        })
                .withFocusKey(key);
    }

    /** A tooltip that only repeats its label (or the label's ID) adds nothing, so none shows. */
    static boolean useful(Component label, Component tooltip) {
        if (tooltip == null) return false;
        String text = tooltip.getString().strip();
        if (text.isEmpty()) return false;
        String plain = plain(text);
        // Text without letters or digits (only symbols) is compared as written.
        return plain.isEmpty()
                ? !text.equals(label.getString().strip())
                : !plain.equals(plain(label.getString()));
    }

    /** Letters and digits of any script, lowercased, for comparing labels with tooltips. */
    private static String plain(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static void layoutControls(
            List<Control> controls,
            int startX,
            int rightX,
            int y,
            int gap,
            int minFlex,
            boolean stretchFixedSegment) {
        int available = rightX - startX;
        int fixed = 0, flexible = 0;
        for (Control control : controls) {
            if (control.width() > 0) fixed += control.width();
            else flexible++;
        }
        available -= fixed + Math.max(0, controls.size() - 1) * gap;
        int share = flexible == 0 ? 0 : Math.max(minFlex, available / flexible);
        int x = startX;
        AbstractWidget previous = null;
        for (Control control : controls) {
            int width = control.width() > 0 ? control.width() : share;
            var widget = control.widget();
            // Segments of one group share their edge.
            if (segment(previous) && segment(widget)) x -= gap + 1;
            widget.setRectangle(
                    width, widget instanceof WrappedTextField ? widget.getHeight() : CONTROL, x, y);
            x += width + gap;
            previous = widget;
        }
        if (segment(previous) && (stretchFixedSegment || controls.getLast().width() == 0))
            previous.setWidth(rightX - previous.getX());
    }

    /** A typed number, or null when blank or not a finite number (NaN would break the SNBT). */
    static Double parseDouble(String text) {
        try {
            double value = text.isBlank() ? Double.NaN : Double.parseDouble(text.strip());
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static boolean segment(AbstractWidget widget) {
        return widget instanceof PocketButton button && button.kind() == PocketButton.Kind.SEGMENT;
    }

    PocketList.Row labeled(String key, Component label, Component tooltip, List<Control> controls) {
        return labeled(key, label, () -> PocketStyle.MUTED, tooltip, controls);
    }

    EditBox textBox(Component name, String value, int maxLength, Consumer<String> set) {
        EditBox box = new PocketEditBox(font, 0, 0, 60, CONTROL, name);
        box.setMaxLength(maxLength);
        box.setValue(value);
        box.setResponder(
                text -> {
                    set.accept(text);
                    changed.run();
                });
        return box;
    }

    PocketList.Row text(
            String key,
            Component label,
            Component tooltip,
            Component hint,
            String value,
            int maxLength,
            Consumer<String> set) {
        EditBox box = textBox(label, value, maxLength, set);
        box.setHint(hint);
        return labeled(key, label, tooltip, List.of(Control.flex(box)));
    }

    /**
     * {@code [−] number [+]}: blank or zero means "not set" and shows the hint instead. Typing any
     * number in range applies it; the buttons step by one.
     */
    PocketList.Row stepper(
            String key,
            Component label,
            IntSupplier labelColor,
            Component tooltip,
            IntSupplier value,
            IntConsumer set,
            int min,
            int max,
            Component hint) {
        EditBox box = new PocketEditBox(font, 0, 0, 30, CONTROL, label);
        box.setMaxLength(Integer.toString(max).length() + 1);
        box.setHint(hint);
        box.setValue(value.getAsInt() == 0 ? "" : Integer.toString(value.getAsInt()));
        box.setResponder(
                text -> {
                    String digits = text.strip();
                    if (digits.isEmpty()) {
                        set.accept(0);
                        changed.run();
                        return;
                    }
                    try {
                        int parsed = Integer.parseInt(digits);
                        if (parsed >= min && parsed <= max) {
                            set.accept(parsed);
                            changed.run();
                        }
                    } catch (NumberFormatException ignored) {
                        // Keep the last valid value until the text is a number again.
                    }
                });
        Button minus =
                PocketStyle.button(Component.literal("−"), button -> step(box, value, -1, min, max))
                        .createNarration(n -> UiText.component("Decrease %s", label))
                        .build();
        Button plus =
                PocketStyle.button(Component.literal("+"), button -> step(box, value, 1, min, max))
                        .createNarration(n -> UiText.component("Increase %s", label))
                        .build();
        // A compact number: wide enough for its hint, not the whole row.
        int field = Math.max(40, font.width(hint) + 14);
        return labeled(
                key,
                label,
                labelColor,
                tooltip,
                List.of(
                        new Control(minus, CONTROL),
                        new Control(box, field),
                        new Control(plus, CONTROL)));
    }

    private static void step(EditBox box, IntSupplier value, int direction, int min, int max) {
        int next = Math.clamp((long) value.getAsInt() + direction, Math.min(0, min), max);
        box.setValue(next == 0 ? "" : Integer.toString(next));
    }

    /** One button per option; the chosen one uses the selected style. */
    PocketList.Row segmented(
            String key,
            Component label,
            Component tooltip,
            List<Component> options,
            IntSupplier selected,
            IntConsumer choose) {
        List<Control> controls = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            int index = i;
            Button button =
                    PocketStyle.button(
                                    options.get(i),
                                    ignored -> {
                                        choose.accept(index);
                                        changed.run();
                                    })
                            .segment()
                            .build();
            PocketStyle.selected(button, () -> selected.getAsInt() == index);
            controls.add(Control.flex(button));
        }
        // Equal segments, each wide enough for the longest option.
        int widest = 0;
        for (Component option : options) widest = Math.max(widest, font.width(option) + 12);
        int needed = widest * options.size() + 3 * (options.size() - 1);
        return labeled(key, label, () -> PocketStyle.MUTED, tooltip, controls, needed);
    }

    /** A dropdown of named values; choosing one applies it and refreshes the form. */
    PocketList.Row cycle(
            String key,
            Component label,
            Component tooltip,
            int count,
            IntSupplier selected,
            IntConsumer choose,
            IntFunction<Component> name) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < count; i++) values.add(name.apply(i).getString());
        // Rebuilt while a dropdown is open (a resize), the form belongs to the screen beneath.
        var screen = Minecraft.getInstance().gui.screen();
        while (screen instanceof CategoryDropdownScreen dropdown) screen = dropdown.parent();
        Button button =
                CategoryDropdownScreen.button(
                        screen,
                        label.getString(),
                        values,
                        values.get(Math.clamp(selected.getAsInt(), 0, count - 1)),
                        chosen -> {
                            int index = values.indexOf(chosen);
                            if (index >= 0) choose.accept(index);
                            changed.run();
                        },
                        0,
                        0,
                        60);
        return labeled(key, label, tooltip, List.of(Control.flex(button)));
    }
}
