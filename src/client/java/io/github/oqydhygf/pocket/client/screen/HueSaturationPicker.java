package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

/**
 * Pick a color by eye: a square of saturation (left to right) and brightness (bottom to top) for
 * the current hue, and a hue strip beside it. Arrow keys nudge saturation and brightness; Page Up
 * and Page Down change the hue.
 */
final class HueSaturationPicker extends AbstractWidget {
    private static final int STRIP = 10, GAP = 4, HUE_STOPS = 6;
    private final IntSupplier color;
    private final IntConsumer setRgb;
    private float hue, saturation, value;
    private int lastRgb = -1;
    private boolean draggingStrip, dragging;

    HueSaturationPicker(IntSupplier color, IntConsumer setRgb) {
        super(0, 0, 100, 100, UiText.component("Color field"));
        this.color = color;
        this.setRgb = setRgb;
    }

    private int squareSize() {
        return Math.max(16, Math.min(getHeight(), getWidth() - STRIP - GAP));
    }

    /** Follows color changes made elsewhere, keeping the hue for grays. */
    private void sync() {
        int rgb = color.getAsInt() & 0xFFFFFF;
        if (rgb == lastRgb) return;
        lastRgb = rgb;
        float r = (rgb >> 16 & 255) / 255F, g = (rgb >> 8 & 255) / 255F, b = (rgb & 255) / 255F;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        value = max;
        saturation = max == 0 ? 0 : (max - min) / max;
        if (max != min) {
            float delta = max - min;
            float h;
            if (max == r) h = (g - b) / delta + (g < b ? 6 : 0);
            else if (max == g) h = (b - r) / delta + 2;
            else h = (r - g) / delta + 4;
            hue = h / 6;
        }
    }

    private void apply() {
        int rgb = Mth.hsvToRgb(hue, saturation, value) & 0xFFFFFF;
        lastRgb = rgb;
        setRgb.accept(rgb);
    }

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        sync();
        int size = squareSize(), x = getX(), y = getY();
        // At a fixed hue, HSV is white blended toward the hue by saturation, then darkened by
        // value: a gradient from white to the hue across, under one from clear to black down.
        graphics.pose().pushMatrix();
        // A quarter turn makes the gradient (top to bottom) run left to right.
        graphics.pose().translate(x, y + size).rotate(-Mth.HALF_PI);
        graphics.fillGradient(0, 0, size, size, 0xFFFFFFFF, 0xFF000000 | Mth.hsvToRgb(hue, 1, 1));
        graphics.pose().popMatrix();
        graphics.fillGradient(x, y, x + size, y + size, 0x00000000, 0xFF000000);
        graphics.outline(x - 1, y - 1, size + 2, size + 2, PocketStyle.LINE);
        int markX = x + Math.round(saturation * (size - 1));
        int markY = y + Math.round((1 - value) * (size - 1));
        graphics.outline(markX - 2, markY - 2, 5, 5, 0xFF000000);
        graphics.outline(markX - 1, markY - 1, 3, 3, 0xFFFFFFFF);
        int stripX = x + size + GAP;
        // Between the six primaries and secondaries, hues change linearly: a gradient each.
        for (int k = 0; k < HUE_STOPS; k++)
            graphics.fillGradient(
                    stripX,
                    y + k * size / HUE_STOPS,
                    stripX + STRIP,
                    y + (k + 1) * size / HUE_STOPS,
                    0xFF000000 | Mth.hsvToRgb(k / (float) HUE_STOPS, 1, 1),
                    // The last stop is red again as hue 0: hsvToRgb does not wrap hue 1 around.
                    0xFF000000 | Mth.hsvToRgb((k + 1) % HUE_STOPS / (float) HUE_STOPS, 1, 1));
        graphics.outline(stripX - 1, y - 1, STRIP + 2, size + 2, PocketStyle.LINE);
        int hueY = y + Math.round(hue * (size - 1));
        graphics.fill(stripX - 2, hueY - 1, stripX + STRIP + 2, hueY + 2, 0xFF000000);
        graphics.fill(stripX - 1, hueY, stripX + STRIP + 1, hueY + 1, 0xFFFFFFFF);
        if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
            graphics.outline(x - 2, y - 2, getWidth() + 4, size + 4, PocketStyle.TEXT);
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        draggingStrip = event.x() >= getX() + squareSize() + GAP / 2.0;
        dragging = true;
        pick(event.x(), event.y());
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        if (dragging) pick(event.x(), event.y());
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        dragging = false;
    }

    private void pick(double mouseX, double mouseY) {
        int size = squareSize();
        float fy = Mth.clamp((float) (mouseY - getY()) / (size - 1), 0, 1);
        if (draggingStrip) hue = Math.min(0.999F, fy);
        else {
            saturation = Mth.clamp((float) (mouseX - getX()) / (size - 1), 0, 1);
            value = 1 - fy;
        }
        apply();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isFocused()) return false;
        float step = event.hasShiftDown() ? 0.1F : 0.02F;
        switch (event.key()) {
            case GLFW.GLFW_KEY_LEFT -> saturation = Mth.clamp(saturation - step, 0, 1);
            case GLFW.GLFW_KEY_RIGHT -> saturation = Mth.clamp(saturation + step, 0, 1);
            case GLFW.GLFW_KEY_UP -> value = Mth.clamp(value + step, 0, 1);
            case GLFW.GLFW_KEY_DOWN -> value = Mth.clamp(value - step, 0, 1);
            case GLFW.GLFW_KEY_PAGE_UP -> hue = (hue + 1 - step) % 1;
            case GLFW.GLFW_KEY_PAGE_DOWN -> hue = (hue + step) % 1;
            default -> {
                return false;
            }
        }
        apply();
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(
                NarratedElementType.TITLE,
                UiText.component(
                        "Color field: hue %s, saturation %s%%, brightness %s%%. Arrow keys and Page Up or Down adjust.",
                        Math.round(hue * 360),
                        Math.round(saturation * 100),
                        Math.round(value * 100)));
    }

    @Override
    public void playDownSound(SoundManager sounds) {}
}
