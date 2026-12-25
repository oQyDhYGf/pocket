package io.github.oqydhygf.pocket.client.mixin;

import io.github.oqydhygf.pocket.client.screen.WrappedLines;
import io.github.oqydhygf.pocket.client.screen.WrapsLines;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.TextCursorUtils;
import net.minecraft.client.gui.components.WidgetSprites;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lets a vanilla text field wrap its text over several lines. Editing stays vanilla; drawing,
 * clicking, the caret's screen position, Up/Down and the mouse wheel follow the wrapped layout.
 * Fields that are not marked wrapped are untouched.
 */
@Mixin(EditBox.class)
public abstract class EditBoxMixin extends AbstractWidget implements WrapsLines {
    @Shadow @Final private static WidgetSprites SPRITES;
    @Shadow @Final private Font font;
    @Shadow private String value;
    @Shadow private int cursorPos;
    @Shadow private int highlightPos;
    @Shadow private boolean isEditable;
    @Shadow private boolean textShadow;
    @Shadow private boolean invertHighlightedTextColor;
    @Shadow private int textColor;
    @Shadow private int textColorUneditable;
    @Shadow private long focusedTime;
    @Shadow private String suggestion;

    @Unique private boolean pocket$wrapped;
    @Unique private int pocket$firstLine;

    /** The caret and text last brought into view; the wheel may scroll away until they change. */
    @Unique private int pocket$revealedCursor = -1;

    @Unique private String pocket$revealedValue;

    /** Up/Down keep the column they started from, as long as nothing else moved the caret. */
    @Unique private int pocket$columnX = -1;

    @Unique private int pocket$columnCursor = -1;

    private EditBoxMixin() {
        super(0, 0, 0, 0, Component.empty());
    }

    @Shadow
    private FormattedCharSequence applyFormat(String text, int offset) {
        throw new AssertionError();
    }

    @Shadow
    public abstract void moveCursorTo(int pos, boolean extendSelection);

    @Override
    public void pocket$setWrapped(boolean wrapped) {
        pocket$wrapped = wrapped;
    }

    @Override
    public boolean pocket$wrapped() {
        return pocket$wrapped;
    }

    @Override
    public int pocket$neededLines() {
        return pocket$lines().size();
    }

    /** The last wrapped layout, kept while the text and width stay the same. */
    @Unique private List<int[]> pocket$cachedLines;

    @Unique private String pocket$cachedValue;
    @Unique private int pocket$cachedWidth;

    @Unique
    private List<int[]> pocket$lines() {
        int width = getWidth() - 8;
        // Every edit replaces the string, so the same instance means the same text.
        if (pocket$cachedLines == null
                || value != pocket$cachedValue
                || width != pocket$cachedWidth) {
            pocket$cachedLines = WrappedLines.split(font, value, width);
            pocket$cachedValue = value;
            pocket$cachedWidth = width;
        }
        return pocket$cachedLines;
    }

    @Unique
    private int pocket$visibleLines() {
        return Math.max(1, (getHeight() - 10) / WrappedLines.LINE);
    }

    /**
     * Keeps the caret's line in view when the text needs more lines than are shown. Only a moved
     * caret or changed text scrolls, so lines scrolled to with the wheel stay put.
     */
    @Unique
    private void pocket$reveal(List<int[]> lines) {
        int visible = pocket$visibleLines();
        if (cursorPos != pocket$revealedCursor || !value.equals(pocket$revealedValue)) {
            pocket$revealedCursor = cursorPos;
            pocket$revealedValue = value;
            int caret = WrappedLines.lineOf(lines, cursorPos);
            if (caret < pocket$firstLine) pocket$firstLine = caret;
            else if (caret >= pocket$firstLine + visible) pocket$firstLine = caret - visible + 1;
        }
        pocket$firstLine = Mth.clamp(pocket$firstLine, 0, Math.max(0, lines.size() - visible));
    }

    /** The wheel scrolls a command too long to show whole, one line per notch. */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!pocket$wrapped || !visible || !isMouseOver(mouseX, mouseY) || scrollY == 0)
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        List<int[]> lines = pocket$lines();
        int visible = pocket$visibleLines();
        if (lines.size() <= visible) return false;
        pocket$reveal(lines);
        pocket$firstLine =
                Mth.clamp(pocket$firstLine - (int) Math.signum(scrollY), 0, lines.size() - visible);
        return true;
    }

    /**
     * Up and Down move the caret to the line above or below, keeping its column; past the first or
     * last line they go to the start or end. Shift extends the selection, as with Left/Right.
     */
    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void pocket$verticalKeys(KeyEvent event, CallbackInfoReturnable<Boolean> info) {
        if (!pocket$wrapped || !isActive() || !isFocused()) return;
        boolean up = event.key() == GLFW.GLFW_KEY_UP;
        if (!up && event.key() != GLFW.GLFW_KEY_DOWN) return;
        List<int[]> lines = pocket$lines();
        int line = WrappedLines.lineOf(lines, cursorPos);
        if (cursorPos != pocket$columnCursor)
            pocket$columnX = font.width(value.substring(lines.get(line)[0], cursorPos));
        int target = line + (up ? -1 : 1);
        int position;
        if (target < 0) position = 0;
        else if (target >= lines.size()) position = value.length();
        else {
            int start = lines.get(target)[0], end = lines.get(target)[1];
            String text = value.substring(start, end);
            int fit = font.plainSubstrByWidth(text, pocket$columnX).length();
            // Land on whichever side of the character under the column is nearer.
            if (fit < text.length()) {
                int left = font.width(text.substring(0, fit));
                int right = font.width(text.substring(0, fit + 1));
                if (pocket$columnX - left > right - pocket$columnX) fit++;
            }
            position = start + fit;
            // The end of a wrapped line is the next line's start; stay on this one.
            if (target < lines.size() - 1 && position == end && end > start) position--;
        }
        moveCursorTo(position, event.hasShiftDown());
        pocket$columnCursor = cursorPos;
        info.setReturnValue(true);
    }

    @Inject(method = "extractWidgetRenderState", at = @At("HEAD"), cancellable = true)
    private void pocket$drawWrapped(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a, CallbackInfo info) {
        if (!pocket$wrapped) return;
        info.cancel();
        if (!visible) return;
        graphics.blitSprite(
                RenderPipelines.GUI_TEXTURED,
                SPRITES.get(isActive(), isFocused()),
                getX(),
                getY(),
                getWidth(),
                getHeight());
        List<int[]> lines = pocket$lines();
        pocket$reveal(lines);
        int color = isEditable ? textColor : textColorUneditable;
        int visible = pocket$visibleLines();
        int caretLine = WrappedLines.lineOf(lines, cursorPos);
        int from = Math.min(cursorPos, highlightPos), to = Math.max(cursorPos, highlightPos);
        boolean insert = cursorPos < value.length();
        for (int i = pocket$firstLine;
                i < Math.min(lines.size(), pocket$firstLine + visible);
                i++) {
            int start = lines.get(i)[0], end = lines.get(i)[1];
            int x = getX() + 4;
            int y = getY() + 6 + (i - pocket$firstLine) * WrappedLines.LINE;
            if (end > start)
                graphics.text(
                        font,
                        applyFormat(value.substring(start, end), start),
                        x,
                        y,
                        color,
                        textShadow);
            int selStart = Math.max(from, start), selEnd = Math.min(to, end);
            if (from != to && selStart < selEnd)
                graphics.textHighlight(
                        x + font.width(value.substring(start, selStart)),
                        y - 1,
                        x + font.width(value.substring(start, selEnd)),
                        y + 10,
                        invertHighlightedTextColor);
            // What a completion would add, as the field shows it on one line.
            if (i == caretLine && !insert && suggestion != null) {
                int endX = x + font.width(value.substring(start, end));
                graphics.text(
                        font,
                        font.plainSubstrByWidth(suggestion, getRight() - 4 - endX),
                        endX - 1,
                        y,
                        0xFF808080,
                        textShadow);
            }
            if (i == caretLine
                    && isFocused()
                    && TextCursorUtils.isCursorVisible(Util.getMillis() - focusedTime)) {
                int caretX = x + font.width(value.substring(start, Math.min(cursorPos, end)));
                if (insert) TextCursorUtils.extractInsertCursor(graphics, caretX - 1, y, color, 10);
                else
                    TextCursorUtils.extractAppendCursor(
                            graphics, font, caretX, y, color, textShadow);
            }
        }
        if (lines.size() > visible) {
            // A thin bar shows where the visible lines sit in a command too long to show whole.
            int track = getHeight() - 4;
            int thumb = Math.max(4, track * visible / lines.size());
            int top =
                    getY()
                            + 2
                            + (track - thumb)
                                    * pocket$firstLine
                                    / Math.max(1, lines.size() - visible);
            graphics.fill(getRight() - 3, top, getRight() - 2, top + thumb, 0xFFA0A0A0);
        }
    }

    @Inject(method = "findClickedPositionInText", at = @At("HEAD"), cancellable = true)
    private void pocket$clickWrapped(MouseButtonEvent event, CallbackInfoReturnable<Integer> info) {
        if (!pocket$wrapped) return;
        List<int[]> lines = pocket$lines();
        int line =
                Mth.clamp(
                        pocket$firstLine + Mth.floor((event.y() - getY() - 5) / WrappedLines.LINE),
                        0,
                        lines.size() - 1);
        int start = lines.get(line)[0], end = lines.get(line)[1];
        String text = value.substring(start, end);
        int fit =
                font.plainSubstrByWidth(text, Math.max(0, Mth.floor(event.x()) - getX() - 4))
                        .length();
        // Clicking past the end of a wrapped line puts the caret before the break.
        if (line < lines.size() - 1 && start + fit == end && end > start) fit--;
        info.setReturnValue(start + Math.max(0, fit));
    }

    @Inject(method = "getScreenX", at = @At("HEAD"), cancellable = true)
    private void pocket$screenX(int index, CallbackInfoReturnable<Integer> info) {
        if (!pocket$wrapped) return;
        List<int[]> lines = pocket$lines();
        int[] line = lines.get(WrappedLines.lineOf(lines, Math.min(index, value.length())));
        info.setReturnValue(
                getX()
                        + 4
                        + font.width(
                                value.substring(line[0], Math.clamp(index, line[0], line[1]))));
    }
}
