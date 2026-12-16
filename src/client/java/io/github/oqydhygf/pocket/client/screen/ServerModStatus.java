package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;

/** Shows whether displays use the server's exact values or the client's estimates. */
class ServerModStatus extends ReadableText {
    enum State {
        INSTALLED(
                UiText.mark("Server mod: yes"),
                UiText.mark("Server: yes"),
                UiText.mark(
                        "Server data is available for explosion sources, exposure rays, tracker hitboxes, entity data and mob follow ranges."),
                PocketStyle.GREEN),
        SINGLEPLAYER(
                UiText.mark("Server mod: yes"),
                UiText.mark("Server: yes"),
                UiText.mark(
                        "The built-in server supplies explosion sources, exposure rays, tracker hitboxes, entity data and mob follow ranges."),
                PocketStyle.GREEN),
        LIMITED(
                UiText.mark("Server mod: limited"),
                UiText.mark("Server: limited"),
                UiText.mark(
                        "The server's settings keep some of its data from you: explosions, entity data or mob drops may use client estimates or be missing."),
                PocketStyle.AMBER),
        MISSING(
                UiText.mark("Server mod: no"),
                UiText.mark("Server: no"),
                UiText.mark(
                        "Explosion sources, exposure rays, tracker hitboxes and some entity data use client estimates. Mob follow ranges use client-known values."),
                PocketStyle.AMBER),
        DISCONNECTED(
                UiText.mark("Server mod: no world"),
                UiText.mark("No world"),
                UiText.mark("Join a world to check for server data."),
                PocketStyle.MUTED);

        final String label;
        final String shortLabel;
        final String description;
        final int color;

        State(String label, String shortLabel, String description, int color) {
            this.label = label;
            this.shortLabel = shortLabel;
            this.description = description;
            this.color = color;
        }

        static State current(Minecraft client) {
            if (client.level == null || client.getConnection() == null) return DISCONNECTED;
            var data = PocketClient.serverData();
            if (data == null || !data.active()) return MISSING;
            if (!data.access().equals(SyncPayloads.Access.ALL)) return LIMITED;
            return client.hasSingleplayerServer() ? SINGLEPLAYER : INSTALLED;
        }
    }

    private static final int DOT = 5;
    private final Font font;
    private State state;
    private int maxWidth = Integer.MAX_VALUE;

    ServerModStatus(Font font) {
        super(UiText.component(State.DISCONNECTED.label));
        setHeight(PocketStyle.CONTROL_HEIGHT);
        this.font = font;
        refresh();
    }

    /**
     * Sizes the status to the text it shows, never wider than {@code maxWidth}: the full label,
     * else the short one, else the dot alone. The widget, and so its tooltip, covers only that.
     */
    void fitWithin(int maxWidth) {
        this.maxWidth = maxWidth;
        setWidth(width(shownText()));
        visible = maxWidth >= dotOnlyWidth();
    }

    private static int dotOnlyWidth() {
        return 5 + DOT + 3;
    }

    private int width(String text) {
        return text.isEmpty() ? dotOnlyWidth() : 4 + DOT + 5 + font.width(text) + 4;
    }

    private String shownText() {
        String full = UiText.text(state.label);
        if (width(full) <= maxWidth) return full;
        String brief = UiText.text(state.shortLabel);
        return width(brief) <= maxWidth ? brief : "";
    }

    State state() {
        return state;
    }

    private void refresh() {
        State next = State.current(Minecraft.getInstance());
        if (next == state) return;
        state = next;
        setMessage(UiText.component(state.label));
        setTooltip(Tooltip.create(UiText.component(state.description)));
        if (maxWidth != Integer.MAX_VALUE) setWidth(width(shownText()));
    }

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        refresh();
        // The footer sits on the world or panorama, so give the text its own dark backing.
        int textX = getX() + 4 + DOT + 5;
        // Narrow footers use a shorter label, then the dot alone; the tooltip keeps the details.
        String text = shownText();
        PocketStyle.panel(graphics, getX(), getY(), getWidth(), getHeight());
        int top = getY() + (getHeight() - DOT) / 2;
        graphics.fill(getX() + 3, top - 1, getX() + 5 + DOT, top + DOT + 1, 0xFF000000);
        graphics.fill(getX() + 4, top, getX() + 4 + DOT, top + DOT, state.color);
        graphics.text(font, text, textX, getY() + (getHeight() - 8) / 2, PocketStyle.TEXT);
        super.extractWidgetRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
        output.add(NarratedElementType.HINT, UiText.component(state.description));
    }
}
