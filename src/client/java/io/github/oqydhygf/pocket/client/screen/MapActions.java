package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Actions shared by the map, its context menu and the waypoint list. */
final class MapActions {
    private MapActions() {}

    /**
     * Why the player cannot teleport to {@code dimension} with a command, or {@code null} when they
     * can. The client only knows the commands the server lets it run.
     */
    static @Nullable Component teleportProblem(Minecraft client, String dimension) {
        if (client.player == null || client.level == null)
            return UiText.component("Not in a world.");
        if (teleportName(client) == null) {
            return UiText.component("Teleporting needs cheats or operator permission.");
        }
        // Waypoints can come from chat, so their dimension is checked before it reaches a command.
        if (Identifier.tryParse(dimension) == null) {
            return UiText.component("This waypoint's dimension is not valid.");
        }
        boolean sameDimension = dimension.equals(client.level.dimension().identifier().toString());
        if (!sameDimension
                && client.player.connection.getCommands().getRoot().getChild("execute") == null) {
            return UiText.component("Teleporting to another dimension needs /execute.");
        }
        return null;
    }

    /** Teleports the player with /tp, through /execute in another dimension. */
    static void teleport(Minecraft client, String dimension, double x, double y, double z) {
        if (client.player == null || client.level == null) return;
        String name = teleportName(client);
        if (name == null) return;
        boolean sameDimension = dimension.equals(client.level.dimension().identifier().toString());
        String command = teleportCommand(name, sameDimension ? null : dimension, x, y, z);
        if (command != null) client.player.connection.sendCommand(command);
    }

    /** The teleport command the server lets this player run ({@code tp} or {@code teleport}). */
    private static @Nullable String teleportName(Minecraft client) {
        if (client.player == null) return null;
        var root = client.player.connection.getCommands().getRoot();
        if (root.getChild("tp") != null) return "tp";
        return root.getChild("teleport") != null ? "teleport" : null;
    }

    /**
     * The command that teleports the player to a point, in {@code dimension} when it is not {@code
     * null}; {@code null} when the dimension is not a valid id.
     */
    static @Nullable String teleportCommand(
            String name, @Nullable String dimension, double x, double y, double z) {
        String target = String.format(Locale.ROOT, "%s @s %.1f %.1f %.1f", name, x, y, z);
        if (dimension == null) return target;
        Identifier id = Identifier.tryParse(dimension);
        return id == null ? null : "execute in " + id + " run " + target;
    }

    /** Block coordinates as commands take them; an unknown height stays where the player is. */
    static String coordinates(int x, @Nullable Integer y, int z) {
        return x + " " + (y == null ? "~" : y.toString()) + " " + z;
    }

    /** Copies text to the clipboard. */
    static void copy(Minecraft client, String text) {
        client.keyboardHandler.setClipboard(text);
    }
}
