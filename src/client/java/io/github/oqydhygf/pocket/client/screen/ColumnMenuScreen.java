package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;

import io.github.oqydhygf.pocket.client.encyclopedia.EncyclopediaProperty;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** A column header's right-click menu: sort, hide and move. */
final class ColumnMenuScreen extends ModalOverlayScreen {
    private static final int WIDTH = 120;
    private final EncyclopediaScreen<?> encyclopedia;
    private final EncyclopediaProperty<?> property;
    private final int anchorX, anchorY;

    ColumnMenuScreen(
            EncyclopediaScreen<?> encyclopedia,
            EncyclopediaProperty<?> property,
            int anchorX,
            int anchorY) {
        super(encyclopedia, Component.literal(property.label()));
        this.encyclopedia = encyclopedia;
        this.property = property;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
    }

    private record Option(String label, Runnable action) {}

    @Override
    protected void init() {
        List<Option> options =
                List.of(
                        new Option(
                                UiText.mark("Sort ascending"),
                                () -> encyclopedia.setSort(property, false)),
                        new Option(
                                UiText.mark("Sort descending"),
                                () -> encyclopedia.setSort(property, true)),
                        new Option(
                                UiText.mark("Hide column"),
                                () -> encyclopedia.showColumn(property, false)),
                        new Option(
                                UiText.mark("Move left"),
                                () -> encyclopedia.moveColumn(property, -1)),
                        new Option(
                                UiText.mark("Move right"),
                                () -> encyclopedia.moveColumn(property, 1)));
        if (encyclopedia.width != width || encyclopedia.height != height)
            encyclopedia.resize(width, height);
        panelWidth = WIDTH;
        panelHeight = 26 + options.size() * (CONTROL_HEIGHT + 2) + 4;
        panelX = Math.clamp(anchorX, 4, Math.max(4, width - WIDTH - 4));
        panelY = Math.clamp(anchorY, 4, Math.max(4, height - panelHeight - 4));
        int y = panelY + 26;
        for (Option option : options) {
            addRenderableWidget(
                    PocketStyle.button(
                                    UiText.component(option.label()),
                                    ignored -> {
                                        onClose();
                                        option.action().run();
                                    })
                            .quiet()
                            .bounds(panelX + 4, y, WIDTH - 8, CONTROL_HEIGHT)
                            .build());
            y += CONTROL_HEIGHT + 2;
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {}
}
