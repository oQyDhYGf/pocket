package io.github.oqydhygf.pocket.client.waypoint;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.screen.MapScreen;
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
 * z:-200, dim:minecraft:overworld]}, which reads fine without any mod. With it, incoming messages
 * show that text as a compact flag, name and position ({@code [⚑ Base · 100, 64, -200 · The
 * Nether]}) that adds the waypoint when clicked.
 */
public final class WaypointShare {
    /** Click payload id: handled on the client, never sent to the server. */
    public static final Identifier CLICK_ID = Pocket.id("add_waypoint");

    private static final Pattern SHARED =
            Pattern.compile(
                    "\\[(?:name:\"([^\"]{0,64})\",\\s*)?x:\\s*(-?\\d{1,8}),\\s*y:\\s*(-?\\d{1,5}),\\s*z:\\s*(-?\\d{1,8})"
                            + "(?:,\\s*dim:\\s*([a-z0-9_.\\-]+:[a-z0-9_.\\-/]+))?\\]");

    // How a shared waypoint shows in chat: a flag and name in the accent color, its position in
    // light gray, and brackets and the rest in gray.
    private static final String FLAG = "\u2691";
    private static final int ACCENT = 0x5AB0F0;
    private static final int POSITION = 0xD4D7DC;
    private static final int MUTED = 0x8A8F98;

    /**
     * A waypoint found in a message, and where its text is. {@code named} is whether it was shared
     * with a name, rather than as a bare position.
     */
    record Found(
            int start,
            int end,
            String name,
            boolean named,
            int x,
            int y,
            int z,
            @Nullable String dimension) {}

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
                boolean named = name != null && !name.isBlank();
                found.add(
                        new Found(
                                m.start(),
                                m.end(),
                                named ? name : UiText.text("Shared waypoint"),
                                named,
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
     * Returns the message with every shared waypoint shown as a link that adds it ({@link #chip}),
     * keeping the rest of the message and its styles as they were. Returns the same instance when
     * there are none.
     */
    public static Component decorate(Component message) {
        if (PocketClient.settings() == null || !PocketClient.settings().waypointChatLinks.get()) {
            return message;
        }
        return link(message);
    }

    /** {@link #decorate} regardless of the setting. */
    static Component link(Component message) {
        // Waypoints are found in the text the message is drawn from, so that their offsets match
        // its segments. getString() would not do: it spells an icon such as a player head out as
        // its fallback text ("[Steve head]"), where the drawn text has one placeholder character.
        List<Style> styles = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        StringBuilder drawn = new StringBuilder();
        message.visit(
                (style, text) -> {
                    styles.add(style);
                    texts.add(text);
                    drawn.append(text);
                    return Optional.empty();
                },
                Style.EMPTY);
        String plain = drawn.toString();
        if (plain.indexOf("x:") < 0) return message;
        List<Found> found = find(plain);
        if (found.isEmpty()) return message;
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
                if (f == null || f.start() >= segEnd) {
                    out.append(part(text, segStart, cursor, segEnd, style));
                    cursor = segEnd;
                } else if (cursor < f.start()) {
                    out.append(part(text, segStart, cursor, f.start(), style));
                    cursor = f.start();
                } else {
                    // The whole shared text shows as one chip where it starts, styled as the
                    // message was there; the rest of it, in this segment or the next, is skipped.
                    if (cursor == f.start()) out.append(chip(f, style));
                    cursor = Math.min(segEnd, f.end());
                }
            }
            pos = segEnd;
        }
        return out;
    }

    private static Component part(String text, int segStart, int from, int to, Style style) {
        return Component.literal(text.substring(from - segStart, to - segStart)).setStyle(style);
    }

    /**
     * How a shared waypoint shows in chat: {@code [⚑ Base · 100, 64, -200 · The Nether]}, or {@code
     * [⚑ 100, 64, -200]} for a bare position. Every part adds the waypoint when clicked and shows
     * what it adds when hovered. It keeps the message's font, bold and italics there, not its
     * colors.
     */
    static Component chip(Found f, Style base) {
        CompoundTag payload = new CompoundTag();
        payload.putString("name", f.name());
        payload.putInt("x", f.x());
        payload.putInt("y", f.y());
        payload.putInt("z", f.z());
        if (f.dimension() != null) payload.putString("dim", f.dimension());
        String position = UiText.format("%s, %s, %s", f.x(), f.y(), f.z());
        Style link =
                base.withUnderlined(false)
                        .withStrikethrough(false)
                        .withObfuscated(false)
                        .withClickEvent(new ClickEvent.Custom(CLICK_ID, Optional.of(payload)))
                        .withHoverEvent(new HoverEvent.ShowText(hover(f, position)));
        Style muted = link.withColor(MUTED);
        Style accent = link.withColor(ACCENT);
        MutableComponent chip = Component.literal("[").setStyle(muted);
        chip.append(Component.literal(FLAG + " ").setStyle(accent));
        if (f.named()) {
            chip.append(Component.literal(f.name()).setStyle(accent));
            chip.append(Component.literal(" \u00B7 ").setStyle(muted));
            chip.append(Component.literal(position).setStyle(link.withColor(POSITION)));
        } else {
            chip.append(Component.literal(position).setStyle(accent));
        }
        if (f.dimension() != null) {
            chip.append(Component.literal(" \u00B7 ").setStyle(muted));
            chip.append(Component.literal(MapScreen.dimensionName(f.dimension())).setStyle(muted));
        }
        chip.append(Component.literal("]").setStyle(muted));
        return chip;
    }

    /** What a shared waypoint's chip shows when hovered: what clicking it adds. */
    private static Component hover(Found f, String position) {
        MutableComponent text =
                Component.literal(f.name()).withStyle(style -> style.withColor(ACCENT));
        text.append(Component.literal("\n" + position).withColor(POSITION));
        if (f.dimension() != null) {
            text.append(
                    Component.literal("\n" + MapScreen.dimensionName(f.dimension()))
                            .withColor(MUTED));
        }
        text.append(Component.literal("\n"));
        text.append(UiText.component("Click to add it to your waypoints.").withColor(MUTED));
        return text;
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
