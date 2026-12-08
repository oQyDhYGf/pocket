package io.github.oqydhygf.pocket.client.waypoint;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Sharing waypoints through chat. Waypoints are written as {@code [name:"Base", x:100, y:64,
 * z:-200, dim:minecraft:overworld]}, which reads fine without any mod. Incoming messages containing
 * that format get a clickable link that adds the waypoint.
 */
public final class WaypointShare {
    /** Click payload id: handled on the client, never sent to the server. */
    public static final Identifier CLICK_ID = Pocket.id("add_waypoint");

    private static final Pattern SHARED =
            Pattern.compile(
                    "\\[(?:name:\"([^\"]{0,64})\",\\s*)?x:\\s*(-?\\d{1,8}),\\s*y:\\s*(-?\\d{1,5}),\\s*z:\\s*(-?\\d{1,8})"
                            + "(?:,\\s*dim:\\s*([a-z0-9_.\\-]+:[a-z0-9_.\\-/]+))?\\]");

    /** A waypoint found in a message, and where its text is. */
    record Found(
            int start, int end, String name, int x, int y, int z, @Nullable String dimension) {}

    private WaypointShare() {}

    /** The chat text that shares a waypoint. */
    public static String format(Waypoint waypoint) {
        String name = waypoint.name().replace("\"", "'").replace("]", ")");
        return String.format(
                Locale.ROOT,
                "[name:\"%s\", x:%d, y:%d, z:%d, dim:%s]",
                name,
                waypoint.x(),
                waypoint.y(),
                waypoint.z(),
                waypoint.dimension());
    }

    /** Opens chat with the share text typed in, so it can be sent or prefixed with /msg. */
    public static void openChat(Minecraft client, Waypoint waypoint) {
        client.gui.setScreen(new ChatScreen(format(waypoint), false));
    }

    /**
     * Every shared waypoint in a plain message. Positions outside the world and malformed dimension
     * ids stay plain text.
     */
    static List<Found> find(String text) {
        List<Found> found = new ArrayList<>();
        if (text.indexOf("x:") < 0) return found;
        Matcher m = SHARED.matcher(text);
        while (m.find()) {
            try {
                String name = m.group(1);
                int x = Integer.parseInt(m.group(2));
                int y = Integer.parseInt(m.group(3));
                int z = Integer.parseInt(m.group(4));
                String dimension = m.group(5) == null ? null : Waypoint.dimensionId(m.group(5));
                if (!Waypoint.inWorld(x, y, z) || (m.group(5) != null && dimension == null)) {
                    continue;
                }
                found.add(
                        new Found(
                                m.start(),
                                m.end(),
                                name == null || name.isBlank()
                                        ? UiText.text("Shared waypoint")
                                        : name,
                                x,
                                y,
                                z,
                                dimension));
            } catch (NumberFormatException ignored) {
            }
        }
        return found;
    }

    /**
     * Returns the message with every shared waypoint turned into a link that adds it, keeping the
     * rest of the message and its styles as they were. Returns the same instance when there are
     * none.
     */
    public static Component decorate(Component message) {
        if (PocketClient.settings() == null || !PocketClient.settings().waypointChatLinks.get()) {
            return message;
        }
        return link(message);
    }

    /** {@link #decorate} regardless of the setting. */
    static Component link(Component message) {
        String plain = message.getString();
        if (plain.indexOf("x:") < 0) return message;
        List<Found> found = find(plain);
        if (found.isEmpty()) return message;
        List<Style> styles = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        message.visit(
                (style, text) -> {
                    styles.add(style);
                    texts.add(text);
                    return Optional.empty();
                },
                Style.EMPTY);
        MutableComponent out = Component.empty();
        int pos = 0;
        int next = 0;
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            Style style = styles.get(i);
            int segStart = pos;
            int segEnd = pos + text.length();
            int cursor = segStart;
            while (cursor < segEnd) {
                while (next < found.size() && found.get(next).end() <= cursor) next++;
                Found f = next < found.size() ? found.get(next) : null;
                int stop;
                Style partStyle = style;
                if (f == null || f.start() >= segEnd) {
                    stop = segEnd;
                } else if (cursor < f.start()) {
                    stop = f.start();
                } else {
                    stop = Math.min(segEnd, f.end());
                    partStyle = linkStyle(style, f);
                }
                out.append(
                        Component.literal(text.substring(cursor - segStart, stop - segStart))
                                .setStyle(partStyle));
                cursor = stop;
            }
            pos = segEnd;
        }
        return out;
    }

    private static Style linkStyle(Style base, Found f) {
        CompoundTag payload = new CompoundTag();
        payload.putString("name", f.name());
        payload.putInt("x", f.x());
        payload.putInt("y", f.y());
        payload.putInt("z", f.z());
        if (f.dimension() != null) payload.putString("dim", f.dimension());
        Component hover =
                UiText.component(
                        "Click to add waypoint \"%s\" (%s)",
                        f.name(), UiText.format("%s, %s, %s", f.x(), f.y(), f.z()));
        return base.withUnderlined(true)
                .withColor(0x55FFFF)
                .withClickEvent(new ClickEvent.Custom(CLICK_ID, Optional.of(payload)))
                .withHoverEvent(new HoverEvent.ShowText(hover));
    }

    /**
     * Handles a click on a waypoint link: adds the waypoint and confirms in chat. Returns {@code
     * false} for any other click. A click on a link with this id is never passed on to the server,
     * even while clickable shared waypoints are turned off.
     */
    public static boolean handleClick(@Nullable ClickEvent event) {
        if (!(event instanceof ClickEvent.Custom custom) || !custom.id().equals(CLICK_ID)) {
            return false;
        }
        if (PocketClient.settings() == null || !PocketClient.settings().waypointChatLinks.get()) {
            return true;
        }
        Minecraft client = Minecraft.getInstance();
        WaypointStore store = PocketClient.waypoints();
        if (client.player == null || client.level == null || store == null) return true;
        if (!(custom.payload().orElse(null) instanceof CompoundTag payload)) return true;
        Waypoint parsed =
                fromPayload(
                        payload,
                        client.level.dimension().identifier().toString(),
                        (int) Math.floor(client.player.getY()),
                        store.nextColor());
        if (parsed == null) return true;
        Waypoint added = store.add(parsed);
        client.gui
                .hud
                .getChat()
                .addClientSystemMessage(
                        UiText.component(
                                "Added waypoint \"%s\" at %s, %s, %s.",
                                added.name(), added.x(), added.y(), added.z()));
        return true;
    }

    /**
     * The waypoint a link's payload adds, or null when it is not a usable one. Any message can
     * carry such a link (servers can send their own), so nothing in it is trusted: the dimension
     * must be a valid id, the position is kept inside the world, and {@link Waypoint} bounds the
     * name and makes the color opaque. A missing height or color uses the given one.
     */
    static @Nullable Waypoint fromPayload(
            CompoundTag payload, String currentDimension, int currentY, int nextColor) {
        Optional<Integer> x = payload.getInt("x");
        Optional<Integer> z = payload.getInt("z");
        if (x.isEmpty() || z.isEmpty()) return null;
        String dimension = currentDimension;
        if (payload.contains("dim")) {
            dimension = Waypoint.dimensionId(payload.getString("dim").orElse(null));
            if (dimension == null) return null;
        }
        int color = payload.getIntOr("color", 0);
        return Waypoint.create(
                payload.getStringOr("name", UiText.text("Shared waypoint")),
                dimension,
                Math.clamp(x.get(), -Waypoint.MAX_HORIZONTAL, Waypoint.MAX_HORIZONTAL),
                Math.clamp(
                        payload.getIntOr("y", currentY),
                        -Waypoint.MAX_VERTICAL,
                        Waypoint.MAX_VERTICAL),
                Math.clamp(z.get(), -Waypoint.MAX_HORIZONTAL, Waypoint.MAX_HORIZONTAL),
                color == 0 ? nextColor : color);
    }
}
