package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;

/**
 * One icon of the map's tool group: a white pixel icon tinted for its state, named by its tooltip
 * and narration. Tools that stay on (the heatmap, the cut roof) light up green while on, like the
 * mod's other on/off buttons, and say "On" or "Off" in their tooltip and narration, so the state
 * does not rely on color; actions only show a hover wash. The group draws the shared panel and
 * dividers around its tools.
 */
final class MapToolButton extends PocketButton {
    static final int WIDTH = 21;
    static final int ICON = 11;

    // Icons, white so they can be tinted; resource packs can replace them.
    static final Identifier LOCATE = Pocket.id("map/locate");
    static final Identifier WAYPOINTS = Pocket.id("map/waypoints");
    static final Identifier HEATMAP = Pocket.id("map/heatmap");
    static final Identifier ROOF = Pocket.id("map/roof");
    static final Identifier NIGHT = Pocket.id("map/night");
    static final Identifier SYNC = Pocket.id("map/sync");

    private final Identifier icon;
    private final boolean toggles;
    private final Component name;
    private final Component description;

    /** The state the tooltip describes, so it is rebuilt only when the state changes. */
    private Boolean described;

    private MapToolButton(
            int x,
            int y,
            Identifier icon,
            Component name,
            Component description,
            boolean toggles,
            OnPress press) {
        super(x, y, WIDTH, PocketStyle.CONTROL_HEIGHT, name, press, DEFAULT_NARRATION);
        this.icon = icon;
        this.toggles = toggles;
        this.name = name;
        this.description = description;
        updateTooltip();
    }

    /** The name, with "On" or "Off" for a tool that stays on. */
    private Component stateName() {
        if (!toggles) return name;
        return UiText.component(
                "%s: %s", name, isSelected() ? UiText.component("On") : UiText.component("Off"));
    }

    private void updateTooltip() {
        Boolean state = toggles ? isSelected() : null;
        if (described != null && described.equals(state)) return;
        described = state;
        setTooltip(Tooltip.create(stateName().copy().append("\n").append(description)));
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return toggles ? stateName().copy() : super.createNarrationMessage();
    }

    /** A tool that does something once (center the map, open a list). */
    static MapToolButton action(
            int x, int y, Identifier icon, Component name, Component description, OnPress press) {
        return new MapToolButton(x, y, icon, name, description, false, press);
    }

    /** A tool that stays on until pressed again; give it its state with {@link #setSelected}. */
    static MapToolButton toggle(
            int x, int y, Identifier icon, Component name, Component description, OnPress press) {
        return new MapToolButton(x, y, icon, name, description, true, press);
    }

    @Override
    protected void extractContents(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (toggles) updateTooltip();
        boolean hover = active && (isHovered() || keyboardFocused());
        boolean on = toggles && isSelected();
        if (on) {
            graphics.fill(
                    getX(),
                    getY(),
                    getRight(),
                    getBottom(),
                    hover ? PocketStyle.ON_FILL_GREEN_HOVER : PocketStyle.ON_FILL_GREEN);
        } else if (hover) {
            graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.RAISED_HOVER);
        }
        int color =
                !active ? PocketStyle.FAINT : on || hover ? PocketStyle.TEXT : PocketStyle.TEXT_OFF;
        graphics.blitSprite(
                RenderPipelines.GUI_TEXTURED,
                icon,
                getX() + (getWidth() - ICON) / 2,
                getY() + (getHeight() - ICON + 1) / 2,
                ICON,
                ICON,
                color);
        if (keyboardFocused()) {
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        }
    }

    /**
     * The panel behind a row of tools, drawn before them: one surface, so the tools read as a
     * single instrument.
     */
    static void groupBackground(GuiGraphicsExtractor graphics, int x, int y, int count) {
        graphics.fill(x, y, x + count * WIDTH, y + PocketStyle.CONTROL_HEIGHT, PocketStyle.SURFACE);
    }

    /** The edge and dividers of a tool row, drawn over the tools. */
    static void groupEdges(GuiGraphicsExtractor graphics, int x, int y, int count) {
        int h = PocketStyle.CONTROL_HEIGHT;
        for (int i = 1; i < count; i++) {
            int dx = x + i * WIDTH;
            graphics.fill(dx, y + 1, dx + 1, y + h - 1, PocketStyle.LINE);
        }
        graphics.outline(x, y, count * WIDTH, h, PocketStyle.LINE_STRONG);
    }
}
