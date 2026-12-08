package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.waypoint.MarkerIcons;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Creates or edits one waypoint: name, position, color and in-game visibility. */
public final class WaypointEditScreen extends ModalOverlayScreen {
    private static final long CONFIRM_MILLIS = 3000L;
    private long deleteArmedAt;
    private static final int SWATCH = PocketStyle.CONTROL_HEIGHT, SWATCH_GAP = 2;

    /** Names of {@link Waypoint#PALETTE}'s colors, for narration. */
    private static final String[] PALETTE_NAMES = {
        UiText.mark("Red"),
        UiText.mark("Blue"),
        UiText.mark("Green"),
        UiText.mark("Yellow"),
        UiText.mark("Purple"),
        UiText.mark("Teal"),
        UiText.mark("Orange"),
        UiText.mark("White")
    };

    private static final String HEX_ERROR =
            UiText.mark("Colors must be 6 hex digits, such as #FF8800.");

    private final Waypoint original;
    private final boolean creating;
    private EditBox name;
    private EditBox x;
    private EditBox y;
    private EditBox z;
    private EditBox hex;
    private int color;
    private boolean hexValid = true;
    private boolean visible;
    private String error = "";

    public WaypointEditScreen(Screen parent, Waypoint waypoint, boolean creating) {
        super(
                parent,
                creating ? UiText.component("New waypoint") : UiText.component("Edit waypoint"));
        this.original = waypoint;
        this.creating = creating;
        this.color = waypoint.color();
        this.visible = waypoint.visible();
    }

    @Override
    protected void init() {
        layoutPanel(Math.min(width - 20, 300), 196);
        int left = panelX + 12;
        int inner = panelWidth - 24;
        int row = panelY + 30;

        String nameDraft = name == null ? original.name() : name.getValue();
        name =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 52,
                                row,
                                inner - 52,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Name")));
        name.setMaxLength(48);
        name.setValue(nameDraft);
        row += PocketStyle.CONTROL_HEIGHT + 6;

        int coordWidth = (inner - 52 - 8) / 3;
        x = coordinate(left + 52, row, coordWidth, x, original.x(), "X");
        y = coordinate(left + 52 + coordWidth + 4, row, coordWidth, y, original.y(), "Y");
        z = coordinate(left + 52 + (coordWidth + 4) * 2, row, coordWidth, z, original.z(), "Z");
        row += PocketStyle.CONTROL_HEIGHT + 6;

        String hexDraft = hex == null ? String.format("%06X", color & 0xFFFFFF) : hex.getValue();
        for (int i = 0; i < Waypoint.PALETTE.length; i++) {
            int swatch = Waypoint.PALETTE[i];
            String colorName = UiText.text(PALETTE_NAMES[i]);
            ColorSwatchButton button =
                    addRenderableWidget(
                            new ColorSwatchButton(
                                    UiText.component("Color: %s", colorName),
                                    () -> swatch,
                                    SWATCH,
                                    false,
                                    ignored -> {
                                        color = swatch;
                                        hex.setValue(String.format("%06X", color & 0xFFFFFF));
                                    }));
            button.setPosition(left + 52 + i * (SWATCH + SWATCH_GAP), row);
            button.setSelected(() -> (swatch | 0xFF000000) == (color | 0xFF000000));
            button.setTooltip(Tooltip.create(Component.literal(colorName)));
        }
        int swatchesWidth = Waypoint.PALETTE.length * (SWATCH + SWATCH_GAP) - SWATCH_GAP;
        hex =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 52 + swatchesWidth + 4,
                                row,
                                Math.max(48, inner - 52 - swatchesWidth - 4),
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Color")));
        hex.setMaxLength(7);
        hex.setValue(hexDraft);
        hex.setResponder(this::hexChanged);
        hexChanged(hexDraft);
        row += PocketStyle.CONTROL_HEIGHT + 6;

        SwitchButton show =
                addRenderableWidget(
                        new SwitchButton(
                                UiText.component("Show in game"),
                                UiText.component("Show in game"),
                                () -> visible,
                                button -> visible = !visible));
        show.setPosition(left, row);
        show.setWidth(inner);
        show.setTooltip(
                Tooltip.create(
                        UiText.component(
                                "Draw this waypoint's beam and label in the world. It always shows on the map.")));

        int buttonsY = panelY + panelHeight - PocketStyle.CONTROL_HEIGHT - 10;
        int bx = panelX + panelWidth - 12;
        bx -= 64;
        addRenderableWidget(
                PocketStyle.button(UiText.component("Save"), button -> save())
                        .primary()
                        .bounds(bx, buttonsY, 64, PocketStyle.CONTROL_HEIGHT)
                        .build());
        bx -= 64 + 4;
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(bx, buttonsY, 64, PocketStyle.CONTROL_HEIGHT)
                        .build());
        if (!creating) {
            addRenderableWidget(
                    PocketStyle.button(UiText.component("Share"), button -> share())
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    "Save your changes and type this waypoint into chat. Other players with Pocket can click it to add it.")))
                            .bounds(left, buttonsY, 56, PocketStyle.CONTROL_HEIGHT)
                            .build());
            // Deleting takes a second click within a few seconds, like the waypoint list.
            Button deleteButton =
                    addRenderableWidget(
                            PocketStyle.button(UiText.component("Delete"), button -> delete())
                                    .danger()
                                    .armed(this::deleteArmed)
                                    .bounds(left + 60, buttonsY, 56, PocketStyle.CONTROL_HEIGHT)
                                    .build());
            deleteButton.setTooltip(
                    Tooltip.create(UiText.component("Click twice to delete this waypoint.")));
        }
    }

    private EditBox coordinate(int bx, int by, int w, EditBox previous, int value, String label) {
        String draft = previous == null ? Integer.toString(value) : previous.getValue();
        EditBox box =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                bx,
                                by,
                                w,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component(label)));
        box.setMaxLength(9);
        box.setValue(draft);
        box.setHint(UiText.component(label));
        return box;
    }

    /** Takes a valid hex color as typed; an invalid one turns red and blocks saving. */
    private void hexChanged(String text) {
        String digits = text.startsWith("#") ? text.substring(1) : text;
        hexValid = digits.matches("[0-9a-fA-F]{6}");
        if (hexValid) color = 0xFF000000 | Integer.parseInt(digits, 16);
        hex.setTextColor(hexValid ? PocketStyle.TEXT : PocketStyle.RED);
        hex.setTooltip(hexValid ? null : Tooltip.create(UiText.component(HEX_ERROR)));
    }

    @Override
    protected void setInitialFocus() {
        setInitialFocus(name);
    }

    private Waypoint edited() {
        int nx, ny, nz;
        try {
            nx = Integer.parseInt(x.getValue().strip());
            ny = Integer.parseInt(y.getValue().strip());
            nz = Integer.parseInt(z.getValue().strip());
        } catch (NumberFormatException exception) {
            error = UiText.text("Coordinates must be whole numbers.");
            return null;
        }
        if (!Waypoint.inWorld(nx, ny, nz)) {
            error = UiText.text("Coordinates are outside the world.");
            return null;
        }
        error = "";
        if (!hexValid) return null;
        return original.withName(name.getValue())
                .withPosition(original.dimension(), nx, ny, nz)
                .withColor(color)
                .withVisible(visible);
    }

    private void save() {
        Waypoint next = edited();
        WaypointStore store = PocketClient.waypoints();
        if (next == null || store == null) return;
        if (creating) store.add(next);
        else store.update(next);
        onClose();
    }

    /** Shares the waypoint as saved: changes are saved first, as the button's tooltip says. */
    private void share() {
        Waypoint next = edited();
        if (next == null) return;
        WaypointStore store = PocketClient.waypoints();
        if (store != null) store.update(next);
        WaypointShare.openChat(minecraft, next);
    }

    /** Whether the form differs from the waypoint it opened with. */
    private boolean changed() {
        return !name.getValue().equals(original.name())
                || !x.getValue().strip().equals(Integer.toString(original.x()))
                || !y.getValue().strip().equals(Integer.toString(original.y()))
                || !z.getValue().strip().equals(Integer.toString(original.z()))
                || (color | 0xFF000000) != original.color()
                || visible != original.visible();
    }

    private boolean deleteArmed() {
        return deleteArmedAt != 0L && System.currentTimeMillis() - deleteArmedAt < CONFIRM_MILLIS;
    }

    private void delete() {
        if (!deleteArmed()) {
            deleteArmedAt = System.currentTimeMillis();
            return;
        }
        WaypointStore store = PocketClient.waypoints();
        if (store != null) store.remove(original.id());
        onClose();
    }

    /** Enter saves from the text fields; on a button or switch it presses that control. */
    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && (getFocused() == null || getFocused() instanceof EditBox)) {
            save();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    protected void onOutsideClick() {
        // Only an unchanged existing waypoint closes this way; anything else would be lost
        // without a word (Cancel and Escape still discard on purpose).
        if (!creating && !changed()) onClose();
    }

    @Override
    protected void drawPanelHeader(GuiGraphicsExtractor graphics) {
        // The marker as it will look, its symbol following the name being typed.
        String symbol = Waypoint.symbolOf(name == null ? original.name() : name.getValue());
        int plate = MarkerIcons.tileWidth(font, symbol);
        MarkerIcons.drawWaypoint(
                graphics,
                font,
                symbol,
                color & 0xFFFFFF,
                panelX + 8 + plate / 2,
                panelY + 12,
                false,
                false,
                1.0F);
        int titleX = panelX + plate + 4;
        PocketStyle.title(
                graphics, font, title, titleX, panelY, panelWidth - (titleX - panelX) - 10);
        graphics.fill(
                panelX + 1, panelY + 22, panelX + panelWidth - 1, panelY + 23, PocketStyle.LINE);
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int left = panelX + 12;
        int labelY = panelY + 30 + (PocketStyle.CONTROL_HEIGHT - 8) / 2;
        graphics.text(font, UiText.text("Name"), left, labelY, PocketStyle.MUTED, false);
        graphics.text(
                font,
                UiText.text("Position"),
                left,
                labelY + PocketStyle.CONTROL_HEIGHT + 6,
                PocketStyle.MUTED,
                false);
        graphics.text(
                font,
                UiText.text("Color"),
                left,
                labelY + (PocketStyle.CONTROL_HEIGHT + 6) * 2,
                PocketStyle.MUTED,
                false);
        int infoY = panelY + 30 + (PocketStyle.CONTROL_HEIGHT + 6) * 4 + 2;
        graphics.text(
                font,
                PocketStyle.fit(
                        font,
                        UiText.format(
                                "Dimension: %s", MapScreen.dimensionName(original.dimension())),
                        panelWidth - 24),
                left,
                infoY,
                PocketStyle.MUTED,
                false);
        String problem = !error.isEmpty() ? error : hexValid ? "" : UiText.text(HEX_ERROR);
        if (!problem.isEmpty()) {
            graphics.text(
                    font,
                    PocketStyle.fit(font, problem, panelWidth - 24),
                    left,
                    infoY + 12,
                    PocketStyle.RED,
                    false);
        }
    }
}
