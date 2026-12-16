package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.command.ArgumentKind;
import io.github.oqydhygf.pocket.client.command.CommandSlot;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.SnbtPrinterTagVisitor;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;

/**
 * A large editor for NBT, text components and messages. Line breaks are only for reading: values
 * that parse as SNBT are compacted, and other text is joined onto one line. Messages are plain
 * text, so they are never read as SNBT, even when they look like it.
 */
final class CommandTextScreen extends Screen {
    private final Screen parent;
    private final Function<String, Component> check;
    private final Consumer<String> accept;
    private final boolean message;
    private String value;
    private MultiLineEditBox editor;
    private ValidationFeedback feedback;
    private Button use, format;
    private int left, panelWidth;

    CommandTextScreen(Screen parent, CommandSlot slot, String value, Consumer<String> accept) {
        super(UiText.component("Edit %s", slot.name()));
        this.parent = parent;
        this.check = slot::check;
        this.accept = accept;
        this.message = ArgumentKind.message(slot.type());
        this.value = message ? value : pretty(value);
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 20, 680);
        left = (width - panelWidth) / 2;
        editor =
                addRenderableWidget(
                        MultiLineEditBox.builder()
                                .setX(left + 8)
                                .setY(30)
                                .setPlaceholder(UiText.component("Type a value…"))
                                .build(
                                        font,
                                        panelWidth - 16,
                                        Math.max(40, height - 112),
                                        getTitle()));
        editor.setCharacterLimit(32500);
        editor.setValue(value, true);
        editor.setValueListener(
                text -> {
                    value = text;
                    validate();
                });
        feedback = addRenderableWidget(new ValidationFeedback(font));
        feedback.setRectangle(panelWidth - 16, 32, left + 8, height - 69);
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(left + 8, height - 31, 80, PocketStyle.CONTROL_HEIGHT)
                        .build());
        format =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Format"),
                                        button -> {
                                            value = pretty(singleLine(value, message));
                                            editor.setValue(value, true);
                                            validate();
                                        })
                                .bounds(left + 94, height - 31, 80, PocketStyle.CONTROL_HEIGHT)
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        "Spread NBT over several lines with indentation.")))
                                .build());
        use =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Use value"), button -> finish())
                                .primary()
                                .bounds(
                                        left + panelWidth - 108,
                                        height - 31,
                                        100,
                                        PocketStyle.CONTROL_HEIGHT)
                                .build());
        validate();
        setInitialFocus(editor);
    }

    /** SNBT pretty printing; other text is left alone. */
    static String pretty(String text) {
        Tag tag = snbt(text);
        return tag == null ? text : new SnbtPrinterTagVisitor().visit(tag);
    }

    /** Commands are one line: SNBT is compacted and other text has its line breaks joined. */
    static String singleLine(String text, boolean message) {
        if (text.indexOf('\n') < 0) return text.strip();
        Tag tag = message ? null : snbt(text);
        if (tag != null) return tag.toString();
        return String.join(
                " ", text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList());
    }

    private static Tag snbt(String text) {
        String trimmed = text.strip();
        if (trimmed.isEmpty() || "{[".indexOf(trimmed.charAt(0)) < 0) return null;
        try {
            return TagParser.create(NbtOps.INSTANCE).parseFully(trimmed);
        } catch (CommandSyntaxException | RuntimeException exception) {
            return null;
        }
    }

    private void validate() {
        Component error = check.apply(singleLine(value, message));
        use.active = error == null;
        format.active = !message && snbt(value) != null;
        feedback.setMessage(error == null ? Component.empty() : error);
        feedback.visible = error != null;
        editor.setHeight(Math.max(40, height - (feedback.visible ? 76 : 39) - 4 - editor.getY()));
    }

    private void finish() {
        validate();
        if (!use.active) return;
        accept.accept(singleLine(value, message));
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left, 6, panelWidth);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (!use.active || feedback.visible) return;
        String hint = UiText.text("Line breaks are removed when the value is used.");
        int x = format.getRight() + 8;
        int space = use.getX() - 8 - x;
        if (space > 20)
            graphics.text(
                    font,
                    PocketStyle.fit(font, hint, space),
                    x,
                    height - 25,
                    PocketStyle.MUTED,
                    false);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
