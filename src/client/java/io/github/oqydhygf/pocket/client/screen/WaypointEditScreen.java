package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.waypoint.MarkerIcons;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointClientService;
import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.waypoint.SharedWaypoint;
import java.util.function.BooleanSupplier;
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
    private SwitchButton showSwitch;
    private int color;
    private boolean hexValid = true;
    private boolean visible;
    private boolean shareWithServer;
    private boolean isShared;
    private boolean canEdit = true;
    private boolean showServerRow;
    private String serverStatus = "";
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
        WaypointStore store = PocketClient.waypoints();
        WaypointClientService sync = PocketClient.waypointSync();
        SharedWaypoint shared =
                creating || store == null ? null : store.sharedById(original.id()).orElse(null);
        isShared = shared != null;
        canEdit = !isShared || (sync != null && sync.canModify(original.id()));
        boolean serverAllowed = store != null && store.serverSharedAllowed();
        showServerRow = isShared || serverAllowed;

        layoutPanel(Math.min(width - 20, 300), showServerRow ? 222 : 196);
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
        name.active = canEdit;
        row += PocketStyle.CONTROL_HEIGHT + 6;

        int coordWidth = (inner - 52 - 8) / 3;
        x = coordinate(left + 52, row, coordWidth, x, original.x(), "X");
        y = coordinate(left + 52 + coordWidth + 4, row, coordWidth, y, original.y(), "Y");
        z = coordinate(left + 52 + (coordWidth + 4) * 2, row, coordWidth, z, original.z(), "Z");
        x.active = canEdit;
        y.active = canEdit;
        z.active = canEdit;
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
            button.active = canEdit;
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
        hex.active = canEdit;
        row += PocketStyle.CONTROL_HEIGHT + 6;

        showSwitch =
                addRenderableWidget(
                        toggle(
                                UiText.component("Show in game"),
                                () -> visible,
                                () -> visible = !visible));
        showSwitch.setPosition(left, row);
        showSwitch.setWidth(inner);
        showSwitch.setTooltip(
                Tooltip.create(
                        isShared
                                ? UiText.component(
                                        "Draw this shared waypoint's beam and label in the world for you only. It always shows on the map.")
                                : UiText.component(
                                        "Draw this waypoint's beam and label in the world. It always shows on the map.")));
        row += PocketStyle.CONTROL_HEIGHT + 6;

        serverStatus = "";
        if (showServerRow) {
            if (creating) {
                boolean canShare = store != null && store.canShareToServer();
                SwitchButton shareServer =
                        addRenderableWidget(
                                toggle(
                                        UiText.component("Share with server"),
                                        () -> shareWithServer,
                                        () -> shareWithServer = !shareWithServer));
                shareServer.setPosition(left, row);
                shareServer.setWidth(inner);
                shareServer.active = canShare;
                shareServer.setTooltip(
                        Tooltip.create(
                                canShare
                                        ? UiText.component(
                                                "Save this waypoint on the server so other Pocket players see it.")
                                        : UiText.component(
                                                "The server has reached its shared waypoint limit.")));
            } else if (isShared) {
                boolean own =
                        minecraft.player != null
                                && shared.ownerId().equals(minecraft.player.getUUID());
                serverStatus =
                        UiText.format(
                                "Shared by %s", own ? UiText.text("you") : shared.ownerName());
                if (canEdit) {
                    Component label = UiText.component("Make local");
                    int bw = PocketStyle.buttonWidth(font, label);
                    addRenderableWidget(
                            PocketStyle.button(label, button -> makeLocal())
                                    .tooltip(
                                            Tooltip.create(
                                                    UiText.component(
                                                            "Remove this waypoint from the server and keep a local copy.")))
                                    .bounds(left + inner - bw, row, bw, PocketStyle.CONTROL_HEIGHT)
                                    .build());
                }
            } else {
                boolean canShare = store != null && store.canShareToServer();
                serverStatus = UiText.text("Local waypoint");
                Component label = UiText.component("Share to server");
                int bw = PocketStyle.buttonWidth(font, label);
                Button publishButton =
                        addRenderableWidget(
                                PocketStyle.button(label, button -> publishToServer())
                                        .tooltip(
                                                Tooltip.create(
                                                        canShare
                                                                ? UiText.component(
                                                                        "Save your changes and move this waypoint to the server.")
                                                                : UiText.component(
                                                                        "The server has reached its shared waypoint limit.")))
                                        .bounds(
                                                left + inner - bw,
                                                row,
                                                bw,
                                                PocketStyle.CONTROL_HEIGHT)
                                        .build());
                publishButton.active = canShare;
            }
        }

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
            deleteButton.active = canEdit;
            deleteButton.setTooltip(
                    Tooltip.create(
                            canEdit
                                    ? UiText.component("Click twice to delete this waypoint.")
                                    : UiText.component(
                                            "Only the owner or an operator can delete this shared waypoint.")));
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
        setInitialFocus(canEdit ? name : showSwitch);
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

    /** A switch narrated by its label and whether it is on. */
    private static SwitchButton toggle(Component label, BooleanSupplier on, Runnable flip) {
        return new SwitchButton(
                        onOff(on),
                        label,
                        on,
                        button -> {
                            flip.run();
                            button.setMessage(onOff(on));
                        })
                .named(label);
    }

    private static Component onOff(BooleanSupplier on) {
        return UiText.component(on.getAsBoolean() ? "On" : "Off");
    }

    private void save() {
        WaypointStore store = PocketClient.waypoints();
        WaypointClientService sync = PocketClient.waypointSync();
        if (isShared) {
            if (canEdit) {
                Waypoint next = edited();
                if (next == null || sync == null) return;
                sync.update(original, next);
            } else if (store != null) {
                store.setSharedVisible(original.id(), visible);
            }
            onClose();
            return;
        }
        Waypoint next = edited();
        if (next == null || store == null) return;
        if (creating && shareWithServer) {
            if (sync == null || !sync.create(next)) {
                error = UiText.text("Could not share this waypoint with the server.");
                return;
            }
        } else if (creating) {
            store.add(next);
        } else {
            store.update(next);
        }
        onClose();
    }

    private void publishToServer() {
        Waypoint next = edited();
        WaypointStore store = PocketClient.waypoints();
        WaypointClientService sync = PocketClient.waypointSync();
        if (next == null || store == null) return;
        store.update(next);
        if (sync == null || !sync.publishLocal(next)) {
            error = UiText.text("Could not share this waypoint with the server.");
            return;
        }
        onClose();
    }

    private void makeLocal() {
        WaypointClientService sync = PocketClient.waypointSync();
        Waypoint next = edited();
        if (next == null) return;
        if (sync == null || !sync.unshare(next)) {
            error = UiText.text("You can no longer change this waypoint.");
            return;
        }
        onClose();
    }

    /** Shares the waypoint as saved: changes are saved first, as the button's tooltip says. */
    private void share() {
        WaypointStore store = PocketClient.waypoints();
        WaypointClientService sync = PocketClient.waypointSync();
        if (isShared) {
            if (canEdit) {
                Waypoint next = edited();
                if (next == null) return;
                if (sync != null) sync.update(original, next);
                WaypointShare.openChat(minecraft, next);
            } else {
                if (store != null) store.setSharedVisible(original.id(), visible);
                WaypointShare.openChat(minecraft, original.withVisible(visible));
            }
            return;
        }
        Waypoint next = edited();
        if (next == null) return;
        if (store != null) store.update(next);
        WaypointShare.openChat(minecraft, next);
    }

    /** Whether the form differs from the waypoint it opened with. */
    private boolean changed() {
        if (!canEdit) return visible != original.visible();
        return !name.getValue().equals(original.name())
                || !x.getValue().strip().equals(Integer.toString(original.x()))
                || !y.getValue().strip().equals(Integer.toString(original.y()))
                || !z.getValue().strip().equals(Integer.toString(original.z()))
                || (color | 0xFF000000) != original.color()
                || visible != original.visible()
                || (creating && shareWithServer);
    }

    private boolean deleteArmed() {
        return deleteArmedAt != 0L && System.currentTimeMillis() - deleteArmedAt < CONFIRM_MILLIS;
    }

    private void delete() {
        if (!canEdit) return;
        if (!deleteArmed()) {
            deleteArmedAt = System.currentTimeMillis();
            return;
        }
        if (isShared) {
            WaypointClientService sync = PocketClient.waypointSync();
            if (sync == null || !sync.delete(original.id())) {
                error = UiText.text("You can no longer change this waypoint.");
                return;
            }
        } else {
            WaypointStore store = PocketClient.waypoints();
            if (store != null) store.remove(original.id());
        }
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
        if (showServerRow && !creating && !serverStatus.isEmpty()) {
            int statusY = labelY + (PocketStyle.CONTROL_HEIGHT + 6) * 4;
            int statusMax = canEdit ? panelWidth - 24 - 110 : panelWidth - 24;
            graphics.text(
                    font,
                    PocketStyle.fit(font, serverStatus, statusMax),
                    left,
                    statusY,
                    PocketStyle.MUTED,
                    false);
        }
        int infoY = panelY + 30 + (PocketStyle.CONTROL_HEIGHT + 6) * (showServerRow ? 5 : 4) + 2;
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
