package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.waypoint.MarkerIcons;
import io.github.oqydhygf.pocket.client.waypoint.Waypoint;
import io.github.oqydhygf.pocket.client.waypoint.WaypointClientService;
import io.github.oqydhygf.pocket.client.waypoint.WaypointShare;
import io.github.oqydhygf.pocket.client.waypoint.WaypointStore;
import io.github.oqydhygf.pocket.text.UiText;
import io.github.oqydhygf.pocket.waypoint.SharedWaypoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * Every waypoint of the current world, those in the player's dimension first and nearest first.
 * Each row can be shown or hidden in game, found on the map, edited, shared in chat, teleported to
 * or deleted, with the mouse or the keyboard.
 */
public final class WaypointsScreen extends ModalOverlayScreen {
    private static final int ROW = 26;

    /** Where a row's text starts, after its marker (up to three characters wide). */
    private static final int TEXT_INDENT = 32;

    private static final long CONFIRM_MILLIS = 3000L;

    /** The order follows the player's distance, so it is checked about once a second. */
    private static final int RESORT_TICKS = 20;

    private final MapScreen map;
    private final Map<Waypoint, Button> teleportButtons = new HashMap<>();
    private PocketList list;
    private List<Waypoint> rows = List.of();
    private int seenRevision = -1;
    private int ticksSinceSort;
    private int listTop, listHeight;
    private double scroll;
    private String armedDelete;
    private long armedAtMillis;

    public WaypointsScreen(MapScreen map) {
        super(map, UiText.component("Waypoints"));
        this.map = map;
    }

    @Override
    protected void init() {
        if (list != null) scroll = list.scrollAmount();
        layoutPanel(Math.min(width - 20, 460), Math.min(height - 20, 320));
        listTop = panelY + 26;
        listHeight = panelHeight - 26 - PocketStyle.CONTROL_HEIGHT - 14;
        list =
                addRenderableWidget(
                        new PocketList(minecraft, panelX + 2, listTop, panelWidth - 4, listHeight)
                                .unframed());
        int buttonsY = panelY + panelHeight - PocketStyle.CONTROL_HEIGHT - 8;
        addRenderableWidget(
                PocketStyle.button(UiText.component("Add at my position"), button -> addHere())
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Create a waypoint where you stand. Right-click the map to add one anywhere.")))
                        .bounds(panelX + 8, buttonsY, 120, PocketStyle.CONTROL_HEIGHT)
                        .build());
        addRenderableWidget(
                PocketStyle.button(UiText.component("Done"), button -> onClose())
                        .primary()
                        .bounds(
                                panelX + panelWidth - 8 - 64,
                                buttonsY,
                                64,
                                PocketStyle.CONTROL_HEIGHT)
                        .build());
        populate();
        list.setScrollAmount(scroll);
    }

    private void addHere() {
        WaypointStore store = PocketClient.waypoints();
        if (store == null || minecraft.player == null || minecraft.level == null) return;
        Waypoint waypoint =
                Waypoint.create(
                        store.nextName(),
                        minecraft.level.dimension().identifier().toString(),
                        minecraft.player.getBlockX(),
                        minecraft.player.getBlockY(),
                        minecraft.player.getBlockZ(),
                        store.nextColor());
        minecraft.gui.setScreen(new WaypointEditScreen(this, waypoint, true));
    }

    private List<Waypoint> currentRows() {
        WaypointStore store = PocketClient.waypoints();
        if (store == null || minecraft.player == null || minecraft.level == null) return List.of();
        return store.sorted(
                minecraft.level.dimension().identifier().toString(),
                minecraft.player.getX(),
                minecraft.player.getY(),
                minecraft.player.getZ());
    }

    /** Rebuilds the rows in the current order; keyboard focus stays on the same control. */
    private void populate() {
        WaypointStore store = PocketClient.waypoints();
        seenRevision = store == null ? -1 : store.revision();
        ticksSinceSort = 0;
        rows = currentRows();
        teleportButtons.clear();
        List<PocketList.Row> entries = new ArrayList<>();
        for (Waypoint waypoint : rows) entries.add(row(waypoint));
        double kept = list.scrollAmount();
        list.populate(entries);
        list.setScrollAmount(kept);
    }

    @Override
    public void tick() {
        if (armedDelete != null && !deleteArmed(armedDelete)) {
            armedDelete = null;
            populate();
            return;
        }
        WaypointStore store = PocketClient.waypoints();
        int revision = store == null ? -1 : store.revision();
        if (revision == seenRevision && ++ticksSinceSort < RESORT_TICKS) return;
        // Permissions can change even when every waypoint still looks identical.
        if (revision != seenRevision || !currentRows().equals(rows)) {
            populate();
            return;
        }
        seenRevision = revision;
        ticksSinceSort = 0;
        teleportButtons.forEach(this::updateTeleport);
    }

    private PocketList.Row row(Waypoint w) {
        String name = w.name();
        WaypointStore store = PocketClient.waypoints();
        WaypointClientService sync = PocketClient.waypointSync();
        SharedWaypoint shared = store == null ? null : store.sharedById(w.id()).orElse(null);
        boolean canModify = shared == null || (sync != null && sync.canModify(w.id()));
        SwitchButton show =
                new SwitchButton(
                                w.visible()
                                        ? UiText.component("Shown in game")
                                        : UiText.component("Hidden in game"),
                                null,
                                w::visible,
                                button -> toggle(w))
                        .named(Component.literal(name));
        show.setTooltip(
                Tooltip.create(
                        shared != null
                                ? w.visible()
                                        ? UiText.component(
                                                "Shown in game for you. Click to hide locally.")
                                        : UiText.component(
                                                "Hidden in game for you. Click to show locally.")
                                : w.visible()
                                        ? UiText.component("Shown in game. Click to hide.")
                                        : UiText.component("Hidden in game. Click to show.")));
        Button onMap =
                action(
                        UiText.component("Map"),
                        UiText.component("Show %s on the map.", name),
                        button -> {
                            map.focusOn(w);
                            onClose();
                        });
        Button edit =
                action(
                        UiText.component("Edit"),
                        canModify
                                ? UiText.component("Edit %s.", name)
                                : UiText.component("View %s.", name),
                        button -> minecraft.gui.setScreen(new WaypointEditScreen(this, w, false)));
        Button share =
                action(
                        UiText.component("Share"),
                        UiText.component("Type %s into chat to share it.", name),
                        button -> WaypointShare.openChat(minecraft, w));
        Button teleport =
                action(
                        UiText.component("TP"),
                        UiText.component("Teleport to %s.", name),
                        button -> teleport(w));
        updateTeleport(w, teleport);
        teleportButtons.put(w, teleport);
        boolean armed = canModify && deleteArmed(w.id());
        Component deleteHint =
                !canModify
                        ? UiText.component(
                                "Only the owner or an operator can delete this shared waypoint.")
                        : armed
                                ? UiText.component("Click again to delete %s.", name)
                                : UiText.component("Delete %s. Asks for a second click.", name);
        Button delete =
                PocketStyle.button(
                                armed ? UiText.component("Confirm") : UiText.component("Delete"),
                                button -> delete(w))
                        .danger()
                        .armed(() -> deleteArmed(w.id()))
                        .tooltip(Tooltip.create(deleteHint))
                        .createNarration(ignored -> deleteHint.copy())
                        .build();
        delete.active = canModify;
        List<Button> actions = List.of(onMap, edit, share, teleport, delete);
        List<AbstractWidget> widgets = new ArrayList<>();
        widgets.add(show);
        widgets.addAll(actions);
        return new PocketList.Row(
                        ROW,
                        widgets,
                        row -> {
                            int y = row.getY() + (ROW - 2 - PocketStyle.CONTROL_HEIGHT) / 2;
                            int right = row.getX() + row.getWidth() - 2;
                            for (Button button : actions.reversed()) {
                                right -= button.getWidth();
                                button.setPosition(right, y);
                                right -= 3;
                            }
                            show.setPosition(right - show.getWidth() - 3, y);
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) ->
                                drawRow(graphics, w, row, show.getX() - 8, hovered))
                .withFocusKey(w.id());
    }

    /** A small row action whose narration and tooltip name the waypoint. */
    private static Button action(Component label, Component description, Button.OnPress press) {
        return PocketStyle.button(label, press)
                .tooltip(Tooltip.create(description))
                .createNarration(ignored -> description.copy())
                .build();
    }

    private void updateTeleport(Waypoint w, Button teleport) {
        Component problem = MapActions.teleportProblem(minecraft, w.dimension());
        teleport.active = problem == null;
        teleport.setTooltip(
                Tooltip.create(
                        problem == null ? UiText.component("Teleport to %s.", w.name()) : problem));
    }

    private void toggle(Waypoint w) {
        WaypointStore store = PocketClient.waypoints();
        if (store == null) return;
        store.byId(w.id()).ifPresent(current -> store.update(current.withVisible(!w.visible())));
        populate();
    }

    private void teleport(Waypoint w) {
        if (MapActions.teleportProblem(minecraft, w.dimension()) != null) return;
        MapActions.teleport(minecraft, w.dimension(), w.x() + 0.5, w.y(), w.z() + 0.5);
        minecraft.gui.setScreen(null);
    }

    private boolean deleteArmed(String id) {
        return id.equals(armedDelete)
                && System.currentTimeMillis() - armedAtMillis < CONFIRM_MILLIS;
    }

    /** The first click arms the delete button; a second one within a few seconds deletes. */
    private void delete(Waypoint w) {
        WaypointStore store = PocketClient.waypoints();
        if (store == null) return;
        boolean isShared = store.isShared(w.id());
        WaypointClientService sync = PocketClient.waypointSync();
        if (isShared && (sync == null || !sync.canModify(w.id()))) return;
        if (deleteArmed(w.id())) {
            armedDelete = null;
            if (isShared) sync.delete(w.id());
            else store.remove(w.id());
        } else {
            armedDelete = w.id();
            armedAtMillis = System.currentTimeMillis();
        }
        populate();
    }

    private void drawRow(
            GuiGraphicsExtractor graphics,
            Waypoint w,
            PocketList.Row row,
            int textRight,
            boolean hovered) {
        int x = row.getX(), y = row.getY();
        PocketStyle.row(graphics, x, y, row.getWidth(), ROW - 2, hovered, false);
        MarkerIcons.drawWaypoint(
                graphics,
                font,
                w.symbol(),
                w.color() & 0xFFFFFF,
                x + 16,
                y + 12,
                false,
                false,
                1.0F);
        int availWidth = Math.max(0, textRight - x - TEXT_INDENT);
        WaypointStore store = PocketClient.waypoints();
        SharedWaypoint shared = store == null ? null : store.sharedById(w.id()).orElse(null);
        String name = w.name();
        if (shared != null) {
            boolean own =
                    minecraft.player != null && shared.ownerId().equals(minecraft.player.getUUID());
            String badge =
                    UiText.format("Shared · %s", own ? UiText.text("you") : shared.ownerName());
            int badgeWidth = font.width(badge);
            if (availWidth > badgeWidth + 32) {
                String fittedName = PocketStyle.fit(font, name, availWidth - badgeWidth - 6);
                graphics.text(font, fittedName, x + TEXT_INDENT, y + 3, PocketStyle.TEXT, false);
                graphics.text(
                        font,
                        badge,
                        x + TEXT_INDENT + font.width(fittedName) + 6,
                        y + 3,
                        PocketStyle.MUTED,
                        false);
            } else {
                graphics.text(
                        font,
                        PocketStyle.fit(font, name, availWidth),
                        x + TEXT_INDENT,
                        y + 3,
                        PocketStyle.TEXT,
                        false);
            }
        } else {
            graphics.text(
                    font,
                    PocketStyle.fit(font, name, availWidth),
                    x + TEXT_INDENT,
                    y + 3,
                    PocketStyle.TEXT,
                    false);
        }
        String here =
                minecraft.level == null ? "" : minecraft.level.dimension().identifier().toString();
        String where = UiText.format("%s, %s, %s", w.x(), w.y(), w.z());
        String detail;
        if (w.dimension().equals(here) && minecraft.player != null) {
            double distance =
                    Math.sqrt(
                            w.distanceSq(
                                    minecraft.player.getX(),
                                    minecraft.player.getY(),
                                    minecraft.player.getZ()));
            detail = UiText.format("%s · %s", where, distanceLabel(distance));
        } else {
            detail = UiText.format("%s · %s", where, MapScreen.dimensionName(w.dimension()));
        }
        graphics.text(
                font,
                PocketStyle.fit(font, detail, availWidth),
                x + TEXT_INDENT,
                y + 13,
                PocketStyle.MUTED,
                false);
    }

    private static String distanceLabel(double blocks) {
        return blocks >= 1000
                ? UiText.format("%s km away", String.format(Locale.ROOT, "%.1f", blocks / 1000.0))
                : UiText.format("%s m away", (int) Math.round(blocks));
    }

    @Override
    protected void drawPanelHeader(GuiGraphicsExtractor graphics) {
        super.drawPanelHeader(graphics);
        WaypointStore store = PocketClient.waypoints();
        if (store != null && store.serverSharedAllowed()) {
            String count =
                    UiText.format(
                            "Shared: %s/%s",
                            store.sharedAll().size(), store.sharedAccess().maxCount());
            graphics.text(
                    font,
                    count,
                    panelX + panelWidth - 10 - font.width(count),
                    panelY + 7,
                    PocketStyle.MUTED,
                    false);
        }
    }

    @Override
    protected void drawPanelContent(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (rows.isEmpty()) {
            graphics.centeredText(
                    font,
                    UiText.component("No waypoints yet. Right-click the map or add one here."),
                    panelX + panelWidth / 2,
                    listTop + listHeight / 2 - 4,
                    PocketStyle.MUTED);
        }
    }
}
