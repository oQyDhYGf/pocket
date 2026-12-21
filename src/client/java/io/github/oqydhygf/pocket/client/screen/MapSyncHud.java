package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.map.MapClientService;
import io.github.oqydhygf.pocket.client.map.MapSync;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.text.UiText;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/**
 * Shows a map sync away from the map screen: a progress line in the top right corner while it runs
 * (under the scan progress, when there is any), and a toast when it ends by itself.
 */
public final class MapSyncHud {
    private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(8000L);
    private static final int BAR_HEIGHT = 2;
    private static int hudBottom;

    private MapSyncHud() {}

    /** Where the map sync line drawn this frame ends, or 0 when hidden. */
    static int hudBottom() {
        return hudBottom;
    }

    /** What the sync is doing, in a few words, with its progress; {@code fast} for a fast one. */
    static String status(MapSync sync, boolean fast, long nowNanos) {
        if (sync.phase() == MapSync.Phase.LISTING) {
            return UiText.text("Syncing map: listing saved regions");
        }
        int percent = (int) Math.floor(sync.progress() * 100.0);
        long left = sync.secondsLeft(nowNanos);
        if (fast) {
            return left < 0
                    ? UiText.format("Syncing map fast: %s%%", percent)
                    : UiText.format(
                            "Syncing map fast: %s%%, about %s left", percent, duration(left));
        }
        return left < 0
                ? UiText.format("Syncing map: %s%%", percent)
                : UiText.format("Syncing map: %s%%, about %s left", percent, duration(left));
    }

    private static String duration(long seconds) {
        if (seconds < 60) return UiText.format("%s s", Math.max(1, seconds));
        long minutes = (seconds + 59) / 60;
        if (minutes < 60) return UiText.format("%s min", minutes);
        return UiText.format("%s h %s min", minutes / 60, minutes % 60);
    }

    public static void extractHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        hudBottom = 0;
        Minecraft client = Minecraft.getInstance();
        MapClientService map = PocketClient.map();
        if (map == null
                || client.level == null
                || client.gui.screen() != null
                || client.gui.hud.isHidden()
                || !map.sync().running()) return;
        MapSync sync = map.sync();
        String text = status(sync, map.syncingFast(), map.syncNanos());
        int textWidth = client.font.width(text);
        int x = graphics.guiWidth() - textWidth - 10;
        BlockScanner scans = PocketClient.scans();
        int top = BlockScanner.effectRowsBottom(client);
        if (scans != null) top = Math.max(top, scans.hudBottom());
        int bottom = top + 9 + 11 + BAR_HEIGHT + 2;
        hudBottom = bottom;
        // Like the scan progress: opaque text on a backdrop dark enough for snow and sky.
        graphics.fill(x - 4, top + 6, x + textWidth + 4, bottom, 0x90000000);
        graphics.text(client.font, text, x, top + 10, 0xFFE6E6E8, false);
        int barY = top + 10 + 10;
        graphics.fill(x, barY, x + textWidth, barY + BAR_HEIGHT, 0x60FFFFFF);
        graphics.fill(
                x,
                barY,
                x + (int) Math.round(textWidth * sync.progress()),
                barY + BAR_HEIGHT,
                PocketStyle.SIGNAL);
    }

    /** Says how a sync that ended by itself went. */
    public static void announce(MapSync sync) {
        Component title;
        Component message;
        if (sync.phase() == MapSync.Phase.DONE) {
            title = UiText.component("Map synced");
            long failed = sync.failedChunks();
            message =
                    failed > 0 || sync.failedRegions() > 0
                            ? UiText.component(
                                    "%s new and %s updated chunks; some could not be read",
                                    sync.newChunks(), sync.updatedChunks())
                            : UiText.component(
                                    "%s new and %s updated chunks",
                                    sync.newChunks(), sync.updatedChunks());
        } else {
            title = UiText.component("Map sync stopped");
            message =
                    switch (sync.failure()) {
                        case OPERATORS_ONLY ->
                                UiText.component("Only operators may sync the map on this server");
                        case NO_ANSWER -> UiText.component("The server stopped answering");
                        default -> UiText.component("This server does not allow map sync");
                    };
        }
        SystemToast.addOrUpdate(Minecraft.getInstance().gui.toastManager(), TOAST, title, message);
    }
}
