package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/** Joined dark selector and striped menu, with native scrolling, input and narration. */
public final class CategoryDropdownScreen extends Screen implements OverlayScreen {
    private final Screen parent;
    private final Button anchor;
    private final List<String> values;
    private final String selected;
    private final Consumer<String> choose;
    private final @Nullable Function<String, ItemStack> icons;
    private DropdownList list;
    private int menuX, menuWidth, headerY;

    private CategoryDropdownScreen(
            Screen parent,
            Button anchor,
            String label,
            List<String> values,
            String selected,
            Consumer<String> choose,
            @Nullable Function<String, ItemStack> icons) {
        super(UiText.component(label));
        this.parent = parent;
        this.anchor = anchor;
        this.values = List.copyOf(values);
        this.selected = selected;
        this.choose = choose;
        this.icons = icons;
    }

    static Button button(
            Screen parent,
            String label,
            List<String> values,
            String selected,
            Consumer<String> choose,
            int x,
            int y,
            int width) {
        return button(parent, label, values, selected, choose, x, y, width, null);
    }

    /**
     * A dropdown whose choices each show an item icon (such as a dimension's block) before their
     * name, in the field and in the list.
     */
    static Button button(
            Screen parent,
            String label,
            List<String> values,
            String selected,
            Consumer<String> choose,
            int x,
            int y,
            int width,
            @Nullable Function<String, ItemStack> icons) {
        ItemStack icon = icons == null ? null : icons.apply(selected);
        return new Button(
                x,
                y,
                width,
                PocketStyle.CONTROL_HEIGHT,
                UiText.component(selected),
                anchor ->
                        Minecraft.getInstance()
                                .gui
                                .setScreen(
                                        new CategoryDropdownScreen(
                                                parent, anchor, label, values, selected, choose,
                                                icons)),
                narration ->
                        UiText.component("%s: %s", UiText.text(label), UiText.text(selected))) {
            @Override
            protected void extractContents(
                    GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
                PocketStyle.dropdown(
                        graphics,
                        Minecraft.getInstance().font,
                        getMessage(),
                        icon,
                        getX(),
                        getY(),
                        getWidth(),
                        getHeight(),
                        false,
                        isHoveredOrFocused(),
                        active);
            }
        };
    }

    /**
     * Opens a list under any button, such as a menu of actions; {@code selected} may be blank when
     * nothing is current.
     */
    static void open(
            Screen parent,
            Button anchor,
            String label,
            List<String> values,
            String selected,
            Consumer<String> choose) {
        Minecraft.getInstance()
                .gui
                .setScreen(
                        new CategoryDropdownScreen(
                                parent, anchor, label, values, selected, choose, null));
    }

    /** The screen this dropdown opened over. */
    Screen parent() {
        return parent;
    }

    @Override
    public Screen underlay() {
        return parent;
    }

    private Button currentAnchor() {
        return parent.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(
                        button ->
                                button.getMessage().equals(anchor.getMessage())
                                        || button.getX() == anchor.getX()
                                                && button.getY() == anchor.getY()
                                                && button.getWidth() == anchor.getWidth())
                .findFirst()
                .orElse(anchor);
    }

    @Override
    protected void init() {
        if (parent.width != width || parent.height != height) parent.resize(width, height);
        Button currentAnchor = currentAnchor();
        menuWidth =
                Math.min(
                        width - 20,
                        Math.max(
                                currentAnchor.getWidth(),
                                values.stream()
                                        .mapToInt(
                                                value ->
                                                        font.width(UiText.text(value))
                                                                + 24
                                                                + (icons == null ? 0 : 18))
                                        .max()
                                        .orElse(100)));
        menuX = Math.clamp(currentAnchor.getX(), 10, width - menuWidth - 10);
        headerY = currentAnchor.getY();
        int below = height - currentAnchor.getBottom() - 9;
        int above = currentAnchor.getY() - 9;
        int desiredHeight = values.size() * PocketStyle.CONTROL_HEIGHT + 6;
        boolean openBelow = desiredHeight <= below || below >= above;
        int menuHeight = Math.min(desiredHeight, Math.max(26, openBelow ? below : above));
        int y = openBelow ? currentAnchor.getBottom() - 1 : currentAnchor.getY() - menuHeight + 1;
        list =
                addRenderableWidget(
                        new DropdownList(menuX + 1, y + 1, menuWidth - 2, menuHeight - 2));
        for (String value : values) list.addOption(new OptionRow(value));
        setFocused(list);
        if (!values.isEmpty()) {
            int index = values.indexOf(selected);
            var row = list.children().get(Math.max(0, index));
            list.setFocused(row);
            row.setFocused(row.option);
            if (index >= 0) list.setSelected(row);
            list.reveal(row);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (!list.isMouseOver(event.x(), event.y())) {
            onClose();
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        parent.extractBackground(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        parent.extractRenderState(graphics, -1, -1, delta);
        Button current = currentAnchor();
        PocketStyle.dropdown(
                graphics,
                font,
                anchor.getMessage(),
                icons == null ? null : icons.apply(selected),
                current.getX(),
                headerY,
                current.getWidth(),
                current.getHeight(),
                true,
                true,
                true);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() {
        return parent.isPauseScreen();
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
        Button currentAnchor = currentAnchor();
        if (parent.children().contains(currentAnchor)) parent.setFocused(currentAnchor);
    }

    @Override
    public void removed() {
        if (OverlayScreen.root(this) instanceof MapScreen map) map.coverRemoved();
        super.removed();
    }

    private final class DropdownList extends StyledList<OptionRow> {
        @Override
        protected void extractListBackground(GuiGraphicsExtractor graphics) {
            graphics.fill(getX(), getY(), getRight(), getBottom(), 0xF51A1A1C);
            graphics.outline(
                    getX() - 1,
                    getY() - 1,
                    getWidth() + 2,
                    getHeight() + 2,
                    PocketStyle.LINE_STRONG);
        }

        DropdownList(int x, int y, int width, int height) {
            super(
                    CategoryDropdownScreen.this.minecraft,
                    width,
                    height,
                    y,
                    PocketStyle.CONTROL_HEIGHT);
            updateSizeAndPosition(width, height, x, y);
        }

        void addOption(OptionRow row) {
            addEntry(row);
        }

        void reveal(OptionRow row) {
            scrollToEntry(row);
        }

        @Override
        public int getRowLeft() {
            return getX();
        }

        @Override
        public int getRowWidth() {
            return getWidth() - scrollbarWidth() - 1;
        }

        @Override
        public int scrollbarWidth() {
            return 4;
        }

        @Override
        protected int scrollBarX() {
            return getRight() - scrollbarWidth();
        }

        @Override
        protected int scrollerHeight() {
            return Math.clamp(
                    (int) ((double) getHeight() * getHeight() / contentHeight()),
                    Math.min(12, getHeight()),
                    getHeight());
        }
    }

    private final class OptionRow extends WidgetRow<OptionRow> {
        private final Button option;
        private final Tooltip fullText;
        private boolean clipped;

        OptionRow(String value) {
            option =
                    new Button(
                            0,
                            0,
                            100,
                            PocketStyle.CONTROL_HEIGHT,
                            UiText.component(value),
                            ignored -> {
                                choose.accept(value);
                                onClose();
                            },
                            narration -> narration.get()) {
                        @Override
                        protected void extractContents(
                                GuiGraphicsExtractor graphics,
                                int mouseX,
                                int mouseY,
                                float delta) {
                            boolean highlighted =
                                    isHovered()
                                            || isFocused()
                                                    && minecraft.getLastInputType().isKeyboard();
                            if (highlighted)
                                graphics.fill(
                                        getX(),
                                        getY(),
                                        getRight(),
                                        getBottom(),
                                        PocketStyle.RAISED);
                            boolean chosen = value.equals(selected);
                            if (chosen)
                                graphics.fill(
                                        getX(),
                                        getY(),
                                        getX() + 2,
                                        getBottom(),
                                        PocketStyle.SIGNAL);
                            int textX = getX() + 7;
                            if (icons != null) {
                                ItemStack icon = icons.apply(value);
                                if (icon != null && !icon.isEmpty()) {
                                    graphics.item(icon, getX() + 4, getY() + 1);
                                }
                                textX += 18;
                            }
                            graphics.text(
                                    font,
                                    PocketStyle.fit(
                                            font, getMessage().getString(), getRight() - textX - 5),
                                    textX,
                                    getY() + (getHeight() - 8) / 2,
                                    chosen ? PocketStyle.SIGNAL : PocketStyle.TEXT,
                                    false);
                        }
                    };
            fullText = Tooltip.create(UiText.component(value));
        }

        @Override
        protected void position() {
            option.setRectangle(getWidth(), getHeight(), getX(), getY());
            boolean needsTooltip = font.width(option.getMessage()) > getWidth() - 8;
            if (needsTooltip != clipped) {
                option.setTooltip(needsTooltip ? fullText : null);
                clipped = needsTooltip;
            }
        }

        @Override
        protected List<? extends AbstractWidget> widgets() {
            return List.of(option);
        }

        @Override
        public void extractContent(
                GuiGraphicsExtractor graphics,
                int mouseX,
                int mouseY,
                boolean hovered,
                float delta) {
            position();
            option.extractRenderState(graphics, mouseX, mouseY, delta);
        }
    }
}
