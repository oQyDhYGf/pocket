package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The bar across the top of every tool: one tab per tool, the current one underlined. Tools opened
 * from it return to the settings screen when closed, so Escape always walks back the same way. The
 * map is the exception: like its own key, Escape closes it straight back to the game.
 */
final class AppTabs {
    enum Tab {
        SETTINGS(UiText.mark("Settings"), UiText.mark("Overlays, ranges and rendering.")),
        SCANS(UiText.mark("Scans"), UiText.mark("Saved block scans, presets and new searches.")),
        BLOCKS(UiText.mark("Blocks"), UiText.mark("Block properties and collision shapes.")),
        ENTITIES(
                UiText.mark("Entities"),
                UiText.mark("Entity hitbox sizes, attributes and spawning rules.")),
        COMMANDS(
                UiText.mark("Commands"),
                UiText.mark("Build any command with completion and pickers.")),
        GIVE(
                UiText.mark("Give & summon"),
                UiText.mark("Every item and entity, with all their attributes.")),
        MAP(UiText.mark("Map"), UiText.mark("World map with 2D and 3D views."));
        final String label, description;

        Tab(String label, String description) {
            this.label = label;
            this.description = description;
        }

        boolean needsWorld() {
            return this == COMMANDS || this == GIVE || this == MAP;
        }
    }

    private AppTabs() {}

    /**
     * Adds the tabs at the top-left; returns the x just past the last tab. {@code owner} is the
     * screen's settings hub (itself, or its parent), so tabs keep one menu session.
     */
    static int add(Consumer<AbstractWidget> add, Tab active, Screen owner) {
        PocketSettingsScreen hub =
                owner instanceof PocketSettingsScreen settings
                        ? settings
                        : PocketClient.settingsHub();
        var font = Minecraft.getInstance().font;
        Tab[] tabs = Tab.values();
        int available = Minecraft.getInstance().getWindow().getGuiScaledWidth() - 12;
        String[] shown = new String[tabs.length];
        for (int i = 0; i < tabs.length; i++) shown[i] = UiText.text(tabs[i].label);
        int labels = 0;
        for (String text : shown) labels += font.width(text);
        int gap = 2;
        int padding =
                Math.clamp((available - labels - gap * (tabs.length - 1)) / tabs.length, 4, 14);
        // Very narrow windows (e.g. 640×480 at GUI scale 2 = 320 px) tighten spacing and shorten
        // "Give & summon" before clipping the last tab off the right edge.
        if (labels + padding * tabs.length + gap * (tabs.length - 1) > available) {
            for (int i = 0; i < tabs.length; i++)
                if (tabs[i] == Tab.GIVE) shown[i] = UiText.text("Give");
            labels = 0;
            for (String text : shown) labels += font.width(text);
            gap = 1;
            padding =
                    Math.clamp((available - labels - gap * (tabs.length - 1)) / tabs.length, 2, 14);
        }
        int totalWidth = labels + padding * tabs.length + gap * (tabs.length - 1);
        int[] widths = new int[tabs.length];
        for (int i = 0; i < tabs.length; i++) widths[i] = font.width(shown[i]) + padding;
        while (totalWidth > available) {
            int widest = 0;
            for (int i = 1; i < widths.length; i++) if (widths[i] > widths[widest]) widest = i;
            if (widths[widest] <= 18) break;
            widths[widest]--;
            totalWidth--;
        }
        int x = 6;
        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            Component label = Component.literal(shown[i]);
            Component full = UiText.component(tab.label);
            TabButton button = new TabButton(label, full, tab == active, ignored -> open(tab, hub));
            button.setRectangle(widths[i], PocketStyle.BAR, x, 0);
            button.active = !tab.needsWorld() || Minecraft.getInstance().player != null;
            String tipPrefix =
                    shown[i].equals(UiText.text(tab.label)) ? "" : full.getString() + " — ";
            button.setTooltip(
                    Tooltip.create(
                            button.active
                                    ? Component.literal(tipPrefix + UiText.text(tab.description))
                                    : UiText.component("Join a world to use %s.", full)));
            add.accept(button);
            x += button.getWidth() + gap;
        }
        return x;
    }

    /** The bar's surface; screens draw it first so the tabs sit on it. */
    static void extractBar(GuiGraphicsExtractor graphics, int width) {
        graphics.fill(0, 0, width, PocketStyle.BAR, 0xF0181819);
        graphics.fill(0, PocketStyle.BAR - 1, width, PocketStyle.BAR, PocketStyle.LINE);
    }

    static void open(Tab tab, PocketSettingsScreen hub) {
        Minecraft client = Minecraft.getInstance();
        switch (tab) {
            case SETTINGS -> client.gui.setScreen(hub);
            case SCANS -> hub.openSavedScans();
            case BLOCKS -> hub.openBlocks();
            case ENTITIES -> hub.openEntities();
            case COMMANDS -> {
                if (!(client.gui.screen() instanceof CommandEditorScreen))
                    CommandEditorScreen.open(client, hub, "");
            }
            case GIVE -> {
                if (!(client.gui.screen() instanceof GiveSummonScreen))
                    GiveSummonScreen.open(client, hub, null);
            }
            case MAP -> {
                if (!(client.gui.screen() instanceof MapScreen)) MapScreen.open(client, hub);
            }
        }
    }

    private static final class TabButton extends PocketButton {
        private final boolean current;

        TabButton(Component label, Component fullLabel, boolean current, OnPress press) {
            // Said as a tab: screens have their own buttons with the same names, such as the
            // give & summon menu's Entities switch.
            super(
                    0,
                    0,
                    40,
                    PocketStyle.BAR,
                    label,
                    press,
                    narration -> UiText.component("%s tab", fullLabel));
            this.current = current;
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            var font = Minecraft.getInstance().font;
            boolean hover = active && (isHovered() || keyboardFocused());
            if (hover && !current)
                graphics.fill(
                        getX(), getY() + 3, getRight(), getBottom() - 3, PocketStyle.HOVER_WASH);
            if (current)
                graphics.fill(
                        getX() + 4,
                        getBottom() - 3,
                        getRight() - 4,
                        getBottom() - 1,
                        PocketStyle.SIGNAL);
            if (keyboardFocused())
                graphics.outline(
                        getX(), getY() + 3, getWidth(), getHeight() - 6, PocketStyle.SIGNAL);
            int color =
                    !active
                            ? PocketStyle.FAINT
                            : current || hover ? PocketStyle.TEXT : PocketStyle.MUTED;
            String text =
                    PocketStyle.fit(font, getMessage().getString(), Math.max(4, getWidth() - 2));
            graphics.text(
                    font,
                    text,
                    getX() + (getWidth() - font.width(text)) / 2,
                    getY() + (getHeight() - 8) / 2,
                    color,
                    false);
        }
    }
}
