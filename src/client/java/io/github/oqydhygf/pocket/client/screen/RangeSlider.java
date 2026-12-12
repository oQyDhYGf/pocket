package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.text.UiText;
import java.math.BigDecimal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.sounds.SoundManager;
import org.lwjgl.glfw.GLFW;

/**
 * Edits a range setting (see {@link Setting#withPowerOfTwoSlider}) with two handles on one track
 * that stop at each power of two, and the chosen range written beside it. The arrow keys move one
 * handle; Enter or Space switches to the other.
 */
final class RangeSlider extends AbstractWidget {
    private static final int TRACK = 72, HANDLE_WIDTH = 5, HANDLE_HEIGHT = 12, PAD = 4;
    private final Setting<Double> low;
    private final Setting<Double> high;
    private final String label;
    // Steps are powers of two, by their exponent: the low end's from lowMin to lowMax, the high
    // end's from highMin to highMax, which starts at or after lowMax.
    private final int lowMin, lowMax, highMin, highMax;
    // Which handle the arrow keys move; while dragging, the one that follows the mouse.
    private boolean highSelected;
    private boolean dragging;
    // Both handles on one step: the handle to drag is the one the mouse first moves toward.
    private boolean undecided;

    RangeSlider(Setting<Double> low, String label) {
        super(0, 0, 0, PocketStyle.CONTROL_HEIGHT, UiText.component(label));
        this.low = low;
        this.high = low.rangeEnd();
        this.label = label;
        lowMin = exponent(low.min());
        lowMax = exponent(low.max());
        highMin = exponent(high.min());
        highMax = exponent(high.max());
        var font = Minecraft.getInstance().font;
        // Room for the widest range text, so the track stays put as the values change, and for
        // the values saved now, which may lie between two steps.
        int widest = font.width(valueText());
        for (int from = lowMin; from <= lowMax; from++)
            for (int to = highMin; to <= highMax; to++)
                widest = Math.max(widest, font.width(rangeText(from, to)));
        setWidth(TRACK + PAD + widest);
    }

    private static int exponent(double value) {
        return Math.getExponent(value);
    }

    /** The step a setting's value sits on, the nearest power of two for any other saved value. */
    private static int step(Setting<Double> setting, int min, int max) {
        double log = Math.log(setting.get()) / Math.log(2);
        return Math.clamp(Math.round(log), min, max);
    }

    private int lowStep() {
        return step(low, lowMin, lowMax);
    }

    private int highStep() {
        return step(high, highMin, highMax);
    }

    private String rangeText(int from, int to) {
        return low.format(Math.scalb(1.0, from))
                + " – "
                + high.format(Math.scalb(1.0, to))
                + (high.unit().isEmpty() ? "" : " " + high.unit());
    }

    private String valueText() {
        String text = low.displayValue() + " – " + high.displayValue();
        return high.unit().isEmpty() ? text : text + " " + high.unit();
    }

    private int trackLeft() {
        return getX() + HANDLE_WIDTH / 2 + 1;
    }

    private int trackRight() {
        return getX() + TRACK - HANDLE_WIDTH / 2 - 1;
    }

    private int stepX(int step) {
        return trackLeft()
                + Math.round(
                        (step - lowMin)
                                * (trackRight() - trackLeft())
                                / (float) (highMax - lowMin));
    }

    private int stepAt(double mouseX) {
        double fraction = (mouseX - trackLeft()) / (double) (trackRight() - trackLeft());
        return Math.clamp(Math.round(lowMin + fraction * (highMax - lowMin)), lowMin, highMax);
    }

    /**
     * Puts a setting on a step. A value saved between two steps (which the number field took) moves
     * onto the step its handle is drawn on too.
     */
    private static void set(Setting<Double> setting, int step) {
        double value = Math.scalb(1.0, step);
        if (setting.get() != value) setting.edit(BigDecimal.valueOf(value).toPlainString());
    }

    /** Moves the selected handle to {@code step}, as far as its end of the range allows. */
    private void moveTo(int step) {
        if (highSelected) set(high, Math.clamp(step, highMin, highMax));
        else set(low, Math.clamp(step, lowMin, lowMax));
    }

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        var font = Minecraft.getInstance().font;
        // Lit only over the track, the part a click moves (see isMouseOver), not its text.
        boolean hover = (isHovered() && mouseX < getX() + TRACK) || dragging;
        boolean keyboard = isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
        int mid = getY() + getHeight() / 2;
        int from = stepX(lowStep()), to = stepX(highStep());
        // Notches at every step, a longer one where both ends meet (1 block per pixel).
        for (int step = lowMin; step <= highMax; step++) {
            int x = stepX(step);
            int reach = step == 0 ? 5 : 3;
            graphics.fill(x, mid - reach, x + 1, mid + reach + 1, PocketStyle.LINE_STRONG);
        }
        graphics.fill(trackLeft(), mid - 1, trackRight() + 1, mid + 1, PocketStyle.LINE_STRONG);
        graphics.fill(
                from,
                mid - 1,
                to + 1,
                mid + 1,
                hover ? PocketStyle.SIGNAL : PocketStyle.SIGNAL_DEEP);
        handle(graphics, from, mid, hover, keyboard && !highSelected);
        handle(graphics, to, mid, hover, keyboard && highSelected);
        String value = valueText();
        graphics.text(
                font,
                value,
                getRight() - font.width(value),
                getY() + (getHeight() - 8) / 2,
                PocketStyle.TEXT,
                false);
    }

    private static void handle(
            GuiGraphicsExtractor graphics, int x, int mid, boolean hover, boolean selected) {
        int left = x - HANDLE_WIDTH / 2, top = mid - HANDLE_HEIGHT / 2;
        graphics.fill(
                left - 1,
                top - 1,
                left + HANDLE_WIDTH + 1,
                top + HANDLE_HEIGHT + 1,
                PocketStyle.WELL);
        graphics.fill(
                left,
                top,
                left + HANDLE_WIDTH,
                top + HANDLE_HEIGHT,
                hover ? PocketStyle.SIGNAL_HOVER : PocketStyle.SIGNAL);
        if (selected)
            graphics.outline(
                    left - 2, top - 2, HANDLE_WIDTH + 4, HANDLE_HEIGHT + 4, PocketStyle.TEXT);
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return super.isMouseOver(mouseX, mouseY) && mouseX < getX() + TRACK;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        int step = stepAt(event.x());
        int lowStep = lowStep(), highStep = highStep();
        dragging = true;
        undecided = false;
        if (lowStep == highStep) {
            // Stacked handles: the click's side picks one, a click on them waits for the drag.
            if (step == lowStep) undecided = true;
            else highSelected = step > highStep;
        } else {
            highSelected = Math.abs(step - highStep) < Math.abs(step - lowStep);
        }
        if (!undecided) moveTo(step);
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        if (!dragging) return;
        int step = stepAt(event.x());
        if (undecided) {
            if (step == lowStep()) return;
            highSelected = step > highStep();
            undecided = false;
        }
        moveTo(step);
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        dragging = false;
        undecided = false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isFocused()) return false;
        int current = highSelected ? highStep() : lowStep();
        switch (event.key()) {
            case GLFW.GLFW_KEY_LEFT -> moveTo(current - 1);
            case GLFW.GLFW_KEY_RIGHT -> moveTo(current + 1);
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE ->
                    highSelected = !highSelected;
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(
                NarratedElementType.TITLE,
                UiText.component(
                        highSelected
                                ? "%s: %s. Left and right move the high end; Enter switches to the low end."
                                : "%s: %s. Left and right move the low end; Enter switches to the high end.",
                        label,
                        valueText()));
    }

    @Override
    public void playDownSound(SoundManager sounds) {}
}
