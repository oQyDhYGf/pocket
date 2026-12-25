package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import io.github.oqydhygf.pocket.text.TextLimit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.IMEPreeditOverlay;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * A text field that wraps onto as many lines as it needs instead of scrolling sideways. It can
 * color its text (such as command arguments) and offer Tab completion in a popup under the cursor.
 */
class WrappedTextField extends AbstractWidget {
    static final int LINE = 10, PAD = 4;
    private static final int SELECTION = 0xFF4E4E55;
    private static final int POPUP_ROWS = 8;

    /** Colors per character, or null for plain text. */
    interface Colorizer {
        int[] colors(String text);
    }

    interface Completer {
        CompletableFuture<Suggestions> complete(String text, int cursor);
    }

    private record Line(int start, int end) {}

    private final Font font;
    private String value = "";
    private int cursor, anchor;
    private int maxLength = 32500;
    private int minLines = 1, maxLines = 6;
    private int firstLine;
    private String prefix = "";
    private Component hint = Component.empty();
    private Colorizer colorizer;
    private Completer completer;
    private Consumer<String> responder = value -> {};
    private Runnable onEnter;
    private List<Line> lines;
    private int linesWidth = -1;
    private int[] colors;
    private boolean dragging;
    private boolean readOnly;
    // What an input method, such as one for Chinese or Japanese, is composing at the cursor.
    private @Nullable IMEPreeditOverlay preedit;

    // Completion popup state.
    private CompletableFuture<Suggestions> pending;
    private Suggestions suggestions;
    private int selected, popupFirst;
    private boolean popupOpen;
    private String completedFor;
    private int popupX, popupY, popupWidth;

    WrappedTextField(Font font, Component message) {
        super(0, 0, 100, LINE + PAD * 2, message);
        this.font = font;
    }

    WrappedTextField lines(int min, int max) {
        minLines = min;
        maxLines = Math.max(min, max);
        return this;
    }

    WrappedTextField prefix(String prefix) {
        this.prefix = prefix;
        lines = null;
        return this;
    }

    WrappedTextField hint(Component hint) {
        this.hint = hint;
        return this;
    }

    WrappedTextField colorizer(Colorizer colorizer) {
        this.colorizer = colorizer;
        colors = null;
        return this;
    }

    WrappedTextField completer(Completer completer) {
        this.completer = completer;
        return this;
    }

    WrappedTextField responder(Consumer<String> responder) {
        this.responder = responder;
        return this;
    }

    WrappedTextField onEnter(Runnable onEnter) {
        this.onEnter = onEnter;
        return this;
    }

    /** Shows text that can be selected and copied but not changed. */
    WrappedTextField readOnly() {
        readOnly = true;
        return this;
    }

    WrappedTextField maxLength(int maxLength) {
        this.maxLength = maxLength;
        return this;
    }

    String value() {
        return value;
    }

    int cursor() {
        return cursor;
    }

    /** Replaces the text without notifying the responder, keeping the cursor where it fits. */
    void setValue(String text) {
        text = TextLimit.cut(text, maxLength);
        if (text.equals(value)) return;
        value = text;
        cursor = Math.min(cursor, value.length());
        anchor = Math.min(anchor, value.length());
        invalidate();
    }

    /** Replaces all text as if typed, notifying the responder. */
    void type(String text) {
        anchor = 0;
        cursor = value.length();
        replaceSelection(text);
    }

    void setCursor(int position, boolean select) {
        cursor = Math.clamp(position, 0, value.length());
        // Never between the two halves of a character such as an emoji.
        if (cursor > 0
                && cursor < value.length()
                && Character.isLowSurrogate(value.charAt(cursor))
                && Character.isHighSurrogate(value.charAt(cursor - 1))) cursor--;
        if (!select) anchor = cursor;
        reveal();
    }

    /** The position a whole character away, so an emoji is never split. */
    private int step(int from, int direction) {
        return Util.offsetByCodepoints(value, from, direction);
    }

    private void invalidate() {
        lines = null;
        colors = null;
        completedFor = null;
    }

    /** Height for showing all lines up to the maximum, at a given width. */
    int preferredHeight(int width) {
        int count = Math.clamp(layout(width).size(), minLines, maxLines);
        return count * LINE + PAD * 2;
    }

    private int gutter() {
        return prefix.isEmpty() ? 0 : font.width(prefix) + 3;
    }

    private int textWidth(int width) {
        return Math.max(20, width - PAD * 2 - gutter() - 2);
    }

    private List<Line> layout(int width) {
        if (lines != null && linesWidth == width) return lines;
        List<Line> result = new ArrayList<>();
        for (int[] span : WrappedLines.split(font, value, textWidth(width)))
            result.add(new Line(span[0], span[1]));
        lines = result;
        linesWidth = width;
        return result;
    }

    private int[] colors() {
        if (colors == null || colors.length != value.length())
            colors = colorizer == null ? null : colorizer.colors(value);
        return colors;
    }

    private int lineOf(int position) {
        var lines = layout(getWidth());
        for (int i = lines.size() - 1; i >= 0; i--) if (position >= lines.get(i).start()) return i;
        return 0;
    }

    private int visibleLines() {
        return Math.max(1, (getHeight() - PAD * 2) / LINE);
    }

    private void reveal() {
        int line = lineOf(cursor);
        if (line < firstLine) firstLine = line;
        else if (line >= firstLine + visibleLines()) firstLine = line - visibleLines() + 1;
        firstLine =
                Math.clamp(firstLine, 0, Math.max(0, layout(getWidth()).size() - visibleLines()));
    }

    /** Top of the first text line; a field taller than its text centers it. */
    private int top() {
        int shown = Math.min(layout(getWidth()).size(), visibleLines());
        return getY() + PAD + Math.max(0, (getHeight() - PAD * 2 - shown * LINE) / 2);
    }

    private int textLeft() {
        return getX() + PAD + gutter();
    }

    private int positionAt(double mouseX, double mouseY) {
        var lines = layout(getWidth());
        int line =
                Math.clamp(
                        firstLine + (int) Math.floor((mouseY - top()) / LINE), 0, lines.size() - 1);
        Line view = lines.get(line);
        int x = (int) mouseX - textLeft();
        int best = view.start();
        for (int i = view.start(); i <= view.end(); i++) {
            int width = font.width(value.substring(view.start(), i));
            if (width - x > 0) {
                int previous =
                        i == view.start() ? 0 : font.width(value.substring(view.start(), i - 1));
                best = x - previous < width - x ? i - 1 : i;
                return Math.max(view.start(), best);
            }
            best = i;
        }
        // Past the end of a wrapped line, stay before its trailing space.
        if (line < lines.size() - 1 && best > view.start() && best == view.end()) best--;
        return best;
    }

    // ---- Editing ----

    private void replaceSelection(String text) {
        int start = Math.min(cursor, anchor), end = Math.max(cursor, anchor);
        int room = maxLength - (value.length() - (end - start));
        if (room <= 0 && !text.isEmpty()) return;
        text = TextLimit.cut(text, room);
        value = value.substring(0, start) + text + value.substring(end);
        cursor = anchor = start + text.length();
        changed();
    }

    private void changed() {
        invalidate();
        reveal();
        responder.accept(value);
        popupOpen = true;
        requestCompletions();
    }

    private int wordLeft(int from) {
        int i = from;
        while (i > 0 && value.charAt(i - 1) == ' ') i--;
        while (i > 0 && value.charAt(i - 1) != ' ') i--;
        return i;
    }

    private int wordRight(int from) {
        int i = from;
        while (i < value.length() && value.charAt(i) != ' ') i++;
        while (i < value.length() && value.charAt(i) == ' ') i++;
        return i;
    }

    private String selectedText() {
        return value.substring(Math.min(cursor, anchor), Math.max(cursor, anchor));
    }

    private void moveVertical(int direction, boolean select) {
        var lines = layout(getWidth());
        int line = lineOf(cursor);
        int target = line + direction;
        if (target < 0) {
            setCursor(0, select);
            return;
        }
        if (target >= lines.size()) {
            setCursor(value.length(), select);
            return;
        }
        int x = font.width(value.substring(lines.get(line).start(), cursor));
        setCursor(positionAt(textLeft() + x, top() + (target - firstLine) * LINE + 1), select);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (!isFocused() || readOnly || !event.isAllowedChatCharacter()) return false;
        replaceSelection(event.codepointAsString());
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isFocused()) return false;
        if (popupVisible()) {
            switch (event.key()) {
                case GLFW.GLFW_KEY_UP -> {
                    moveSelection(-1);
                    return true;
                }
                case GLFW.GLFW_KEY_DOWN -> {
                    moveSelection(1);
                    return true;
                }
                case GLFW.GLFW_KEY_TAB, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    accept(suggestions.getList().get(selected));
                    return true;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    popupOpen = false;
                    return true;
                }
                default -> {}
            }
        } else if (event.key() == GLFW.GLFW_KEY_TAB
                && !event.hasShiftDown()
                && completer != null
                && !popupOpen) {
            // A second Tab with nothing to complete moves focus on, so keyboard users never get
            // stuck here; Shift+Tab always does.
            popupOpen = true;
            requestCompletions();
            return true;
        }
        boolean select = event.hasShiftDown();
        boolean word = event.hasControlDownWithQuirk();
        if (event.isSelectAll()) {
            anchor = 0;
            cursor = value.length();
            return true;
        }
        if (event.isCopy()) {
            Minecraft.getInstance().keyboardHandler.setClipboard(selectedText());
            return true;
        }
        if (readOnly
                && (event.isCut()
                        || event.isPaste()
                        || event.key() == GLFW.GLFW_KEY_BACKSPACE
                        || event.key() == GLFW.GLFW_KEY_DELETE)) return false;
        if (event.isCut()) {
            Minecraft.getInstance().keyboardHandler.setClipboard(selectedText());
            replaceSelection("");
            return true;
        }
        if (event.isPaste()) {
            // Line breaks and tabs become spaces; anything else typing refuses, such as section
            // signs, is dropped, since sending it gets the player kicked.
            replaceSelection(
                    StringUtil.filterText(
                            Minecraft.getInstance()
                                    .keyboardHandler
                                    .getClipboard()
                                    .replace("\r", "")
                                    .replace('\n', ' ')
                                    .replace('\t', ' ')));
            return true;
        }
        switch (event.key()) {
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (cursor == anchor) anchor = word ? wordLeft(cursor) : step(cursor, -1);
                replaceSelection("");
            }
            case GLFW.GLFW_KEY_DELETE -> {
                if (cursor == anchor) anchor = word ? wordRight(cursor) : step(cursor, 1);
                replaceSelection("");
            }
            case GLFW.GLFW_KEY_LEFT -> {
                if (!select && cursor != anchor) setCursor(Math.min(cursor, anchor), false);
                else setCursor(word ? wordLeft(cursor) : step(cursor, -1), select);
            }
            case GLFW.GLFW_KEY_RIGHT -> {
                if (!select && cursor != anchor) setCursor(Math.max(cursor, anchor), false);
                else setCursor(word ? wordRight(cursor) : step(cursor, 1), select);
            }
            case GLFW.GLFW_KEY_UP -> {
                if (lineOf(cursor) == 0 && !select) return false;
                moveVertical(-1, select);
            }
            case GLFW.GLFW_KEY_DOWN -> {
                if (lineOf(cursor) == layout(getWidth()).size() - 1 && !select) return false;
                moveVertical(1, select);
            }
            case GLFW.GLFW_KEY_HOME -> {
                Line line = layout(getWidth()).get(lineOf(cursor));
                setCursor(word ? 0 : line.start(), select);
            }
            case GLFW.GLFW_KEY_END -> {
                var lines = layout(getWidth());
                int index = lineOf(cursor);
                Line line = lines.get(index);
                int end =
                        index < lines.size() - 1 && line.end() > line.start()
                                ? line.end() - 1
                                : line.end();
                setCursor(word ? value.length() : end, select);
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (onEnter == null) return false;
                onEnter.run();
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        int position = positionAt(event.x(), event.y());
        if (doubleClick) {
            anchor = wordLeft(Math.min(value.length(), position + 1));
            int end = position;
            while (end < value.length() && value.charAt(end) != ' ') end++;
            cursor = end;
        } else setCursor(position, event.hasShiftDown());
        dragging = true;
        popupOpen = false;
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        if (dragging) setCursor(positionAt(event.x(), event.y()), true);
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        dragging = false;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (popupVisible() && insidePopup(x, y)) {
            popupFirst =
                    Math.clamp(
                            popupFirst - (int) Math.signum(vertical),
                            0,
                            Math.max(0, suggestions.getList().size() - POPUP_ROWS));
            return true;
        }
        if (!isMouseOver(x, y)) return false;
        int max = Math.max(0, layout(getWidth()).size() - visibleLines());
        if (max == 0) return false;
        firstLine = Math.clamp(firstLine - (int) Math.signum(vertical), 0, max);
        return true;
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (!focused) popupOpen = false;
        // Lets the system's input method run while this field has focus, as vanilla's do.
        if (!readOnly) Minecraft.getInstance().onTextInputFocusChange(this, focused);
    }

    @Override
    public boolean preeditUpdated(@Nullable PreeditEvent event) {
        preedit = event == null ? null : new IMEPreeditOverlay(event, font, LINE);
        return true;
    }

    // ---- Completion ----

    private void requestCompletions() {
        if (completer == null) return;
        String text = value;
        int at = cursor;
        completedFor = text + "\u0000" + at;
        // The last ones are for other text; a server can take a while to answer with new ones.
        suggestions = null;
        pending = completer.complete(text, at);
        pending.thenAccept(
                found ->
                        Minecraft.getInstance()
                                .execute(
                                        () -> {
                                            if (!(text + "\u0000" + at).equals(completedFor))
                                                return;
                                            suggestions = filtered(found, text);
                                            selected = 0;
                                            popupFirst = 0;
                                        }));
    }

    /** Hides a suggestion that only repeats what is already typed. */
    private static Suggestions filtered(Suggestions found, String text) {
        List<Suggestion> kept = new ArrayList<>();
        for (Suggestion suggestion : found.getList()) {
            var range = suggestion.getRange();
            if (range.getEnd() <= text.length()
                    && text.substring(range.getStart(), range.getEnd())
                            .equals(suggestion.getText())) continue;
            kept.add(suggestion);
        }
        return new Suggestions(found.getRange(), kept);
    }

    boolean popupVisible() {
        return isFocused()
                && popupOpen
                && suggestions != null
                && !suggestions.getList().isEmpty()
                && (value + "\u0000" + cursor).equals(completedFor);
    }

    private void moveSelection(int direction) {
        int size = suggestions.getList().size();
        selected = Math.floorMod(selected + direction, size);
        if (selected < popupFirst) popupFirst = selected;
        else if (selected >= popupFirst + POPUP_ROWS) popupFirst = selected - POPUP_ROWS + 1;
    }

    private void accept(Suggestion suggestion) {
        var range = suggestion.getRange();
        int end = Math.min(range.getEnd(), value.length());
        String completed =
                value.substring(0, range.getStart()) + suggestion.getText() + value.substring(end);
        if (completed.length() > maxLength) {
            popupOpen = false;
            return;
        }
        value = completed;
        cursor = anchor = range.getStart() + suggestion.getText().length();
        invalidate();
        reveal();
        responder.accept(value);
        popupOpen = false;
        requestCompletions();
    }

    private boolean insidePopup(double x, double y) {
        int rows = Math.min(POPUP_ROWS, suggestions.getList().size());
        return x >= popupX && x < popupX + popupWidth && y >= popupY && y < popupY + rows * 12 + 2;
    }

    /** Clicks on the popup are handled before anything drawn underneath it. */
    boolean popupClicked(MouseButtonEvent event) {
        if (!popupVisible() || !insidePopup(event.x(), event.y())) return false;
        int row = (int) ((event.y() - popupY - 1) / 12);
        int index = popupFirst + row;
        if (index >= 0 && index < suggestions.getList().size())
            accept(suggestions.getList().get(index));
        return true;
    }

    // ---- Rendering ----

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        boolean focused = isFocused();
        graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.WELL);
        graphics.outline(
                getX(),
                getY(),
                getWidth(),
                getHeight(),
                focused && !readOnly
                        ? PocketStyle.SIGNAL
                        : isHovered() && !readOnly ? PocketStyle.LINE_STRONG : PocketStyle.LINE);
        var lines = layout(getWidth());
        firstLine = Math.clamp(firstLine, 0, Math.max(0, lines.size() - visibleLines()));
        int left = textLeft();
        if (!prefix.isEmpty())
            graphics.text(font, prefix, getX() + PAD, top() + 1, PocketStyle.MUTED, false);
        if (value.isEmpty()) {
            graphics.text(
                    font,
                    PocketStyle.fit(font, hint.getString(), textWidth(getWidth()) - 3),
                    left + (focused ? 3 : 0),
                    top() + 1,
                    PocketStyle.MUTED,
                    false);
        }
        int[] colors = colors();
        int selStart = Math.min(cursor, anchor), selEnd = Math.max(cursor, anchor);
        graphics.enableScissor(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1);
        for (int i = firstLine; i < Math.min(lines.size(), firstLine + visibleLines()); i++) {
            Line line = lines.get(i);
            int y = top() + (i - firstLine) * LINE + 1;
            int from = Math.max(selStart, line.start()), to = Math.min(selEnd, line.end());
            if (focused && from < to)
                graphics.fill(
                        left + font.width(value.substring(line.start(), from)),
                        y - 1,
                        left + font.width(value.substring(line.start(), to)),
                        y + 9,
                        SELECTION);
            int x = left;
            int run = line.start();
            while (run < line.end()) {
                int color = colors == null ? PocketStyle.TEXT : colors[run];
                int runEnd = run + 1;
                while (runEnd < line.end()
                        && (colors == null ? PocketStyle.TEXT : colors[runEnd]) == color) runEnd++;
                String piece = value.substring(run, runEnd);
                graphics.text(font, piece, x, y, color, false);
                x += font.width(piece);
                run = runEnd;
            }
        }
        if (focused && !readOnly) {
            int line = lineOf(cursor);
            if (line >= firstLine && line < firstLine + visibleLines()) {
                int x = left + font.width(value.substring(lines.get(line).start(), cursor));
                int y = top() + (line - firstLine) * LINE;
                if (Util.getMillis() / 300 % 2 == 0)
                    graphics.fill(x, y, x + 1, y + 10, PocketStyle.TEXT);
                if (preedit != null) {
                    preedit.updateInputPosition(x, y);
                    graphics.setPreeditOverlay(preedit);
                }
            }
        }
        graphics.disableScissor();
        if (lines.size() > visibleLines()) {
            int track = getHeight() - 4;
            int thumb = Math.max(6, track * visibleLines() / lines.size());
            int top =
                    getY()
                            + 2
                            + (track - thumb)
                                    * firstLine
                                    / Math.max(1, lines.size() - visibleLines());
            graphics.fill(getRight() - 3, top, getRight() - 1, top + thumb, PocketStyle.LINE);
        }
    }

    /** Draws the completion popup; screens call this last so it sits above other widgets. */
    void extractPopup(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (!popupVisible()) return;
        var list = suggestions.getList();
        int start = Math.min(list.get(0).getRange().getStart(), value.length());
        var lines = layout(getWidth());
        int line = lineOf(start);
        int width = 0;
        for (Suggestion suggestion : list)
            width = Math.max(width, font.width(suggestion.getText()));
        popupWidth = width + 6;
        int x = textLeft() + font.width(value.substring(lines.get(line).start(), start)) - 3;
        var screen = Minecraft.getInstance().gui.screen();
        int screenWidth = screen == null ? Integer.MAX_VALUE : screen.width;
        int screenHeight = screen == null ? Integer.MAX_VALUE : screen.height;
        popupX = Math.clamp(x, 2, Math.max(2, screenWidth - popupWidth - 2));
        int rows = Math.min(POPUP_ROWS, list.size());
        int cursorLine = Math.clamp(lineOf(cursor) - firstLine, 0, visibleLines() - 1);
        int popupHeight = rows * 12 + 2;
        popupY = top() + (cursorLine + 1) * LINE + 2;
        // Above the field when it does not fit below; never off either edge of the screen.
        if (popupY + popupHeight > screenHeight && getY() - popupHeight >= 0)
            popupY = getY() - popupHeight;
        popupY = Math.clamp(popupY, 0, Math.max(0, screenHeight - popupHeight));
        graphics.nextStratum();
        graphics.fill(popupX, popupY, popupX + popupWidth, popupY + rows * 12 + 2, 0xF8161617);
        graphics.outline(popupX, popupY, popupWidth, rows * 12 + 2, PocketStyle.LINE_STRONG);
        for (int i = 0; i < rows; i++) {
            int index = popupFirst + i;
            Suggestion suggestion = list.get(index);
            int y = popupY + 1 + i * 12;
            boolean hover =
                    mouseX >= popupX
                            && mouseX < popupX + popupWidth
                            && mouseY >= y
                            && mouseY < y + 12;
            if (index == selected)
                graphics.fill(
                        popupX + 1, y, popupX + popupWidth - 1, y + 12, PocketStyle.SIGNAL_TINT);
            graphics.text(
                    font,
                    suggestion.getText(),
                    popupX + 3,
                    y + 2,
                    index == selected
                            ? PocketStyle.TEXT
                            : hover ? PocketStyle.TEXT : PocketStyle.MUTED,
                    false);
        }
        if (list.size() > POPUP_ROWS) {
            String count = (popupFirst + 1) + "–" + (popupFirst + rows) + "/" + list.size();
            int countX = popupX + popupWidth + 3;
            // Left of the popup when the right edge has no room.
            if (countX + font.width(count) > screenWidth) countX = popupX - 3 - font.width(count);
            graphics.text(font, count, countX, popupY + 2, PocketStyle.MUTED, false);
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(
                NarratedElementType.TITLE,
                Component.translatable("narration.edit_box", getMessage())
                        .append(" ")
                        .append(value));
    }

    @Override
    public void playDownSound(SoundManager sounds) {}
}
