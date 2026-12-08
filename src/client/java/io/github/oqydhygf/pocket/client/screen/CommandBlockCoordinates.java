package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.command.CommandCoordinates;
import io.github.oqydhygf.pocket.client.command.CommandCoordinates.Style;
import io.github.oqydhygf.pocket.client.mixin.CommandBlockEditScreenAccessor;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * Additions to the command block screen, drawn in vanilla style: the command box wraps and grows so
 * a long command is readable without scrolling sideways (the rest of the screen moves down to make
 * room; past that it scrolls with the wheel or Up/Down), and when the command has coordinates that
 * can be converted, a switch beside the box turns them between relative ({@code ~}) and absolute
 * for this block's position.
 */
public final class CommandBlockCoordinates {

    /** Vanilla's command box: 300 wide, centered, its first line at this height. */
    private static final int BOX_WIDTH = 300, BOX_TOP = 50, GAP = 4;

    private final Minecraft client;
    private final CommandBlockEditScreen screen;
    private final EditBox command;
    private final BlockPos block;
    private final Button toggle;
    private final Map<AbstractWidget, Integer> below = new IdentityHashMap<>();
    private String checked;
    private List<CommandCoordinates.Span> spans = List.of();
    private Style style = Style.NONE;
    private int grown = -1;

    private CommandBlockCoordinates(
            Minecraft client, CommandBlockEditScreen screen, EditBox command) {
        this.client = client;
        this.screen = screen;
        this.command = command;
        block = ((CommandBlockEditScreenAccessor) screen).pocket$commandBlock().getBlockPos();
        // One vanilla toggle, like the mode buttons below it: it shows the current style and
        // switches to the other one.
        int labels =
                Stream.of("Relative", "Absolute", "Mixed")
                        .mapToInt(label -> client.font.width(UiText.text(label)))
                        .max()
                        .orElse(50);
        toggle =
                Button.builder(Component.empty(), button -> convert(style == Style.RELATIVE))
                        .width(labels + 16)
                        .build();
        for (var child : screen.children())
            if (child instanceof AbstractWidget widget
                    && widget != command
                    && widget.getY() > command.getY()) below.put(widget, widget.getY());
    }

    public static void attach(Minecraft client, CommandBlockEditScreen screen) {
        if (client.player == null) return;
        EditBox command =
                screen.children().stream()
                        .filter(EditBox.class::isInstance)
                        .map(EditBox.class::cast)
                        .findFirst()
                        .orElse(null);
        if (command == null) return;
        var controls = new CommandBlockCoordinates(client, screen, command);
        if (command instanceof WrapsLines wraps) wraps.pocket$setWrapped(true);
        Screens.getWidgets(screen).add(controls.toggle);
        controls.refresh();
        ScreenEvents.beforeExtract(screen)
                .register((ignored, graphics, mouseX, mouseY, delta) -> controls.layout());
        ScreenEvents.afterTick(screen).register(ignored -> controls.refresh());
    }

    /**
     * Grows the command box to fit its text, as far as the screen allows, and moves everything
     * under it down by the same amount.
     */
    private void layout() {
        refresh();
        int room = Math.max(0, screen.height * 3 / 4 - 160);
        int maxLines = 1 + room / WrappedLines.LINE;
        int lines = 1;
        if (command instanceof WrapsLines wraps) {
            lines = Math.clamp(wraps.pocket$neededLines(), 1, maxLines);
        }
        int extra = (lines - 1) * WrappedLines.LINE;
        if (extra != grown) {
            grown = extra;
            command.setHeight(20 + extra);
            below.forEach((widget, y) -> widget.setY(y + extra));
        }
        // Beside the box's first line, where the eye already is; on a screen too narrow for
        // that, right-aligned just above the box, across from its "Console Command" label.
        int boxRight = screen.width / 2 + BOX_WIDTH / 2;
        if (boxRight + GAP + toggle.getWidth() <= screen.width - GAP) {
            toggle.setHeight(20);
            toggle.setPosition(boxRight + GAP, BOX_TOP);
        } else {
            toggle.setHeight(14);
            toggle.setPosition(boxRight - toggle.getWidth(), BOX_TOP - 14 - 2);
        }
    }

    private void refresh() {
        String value = command.getValue();
        if (value.equals(checked) || client.player == null) return;
        checked = value;
        spans =
                CommandCoordinates.find(
                        client.player.connection.getCommands(),
                        value,
                        client.player.connection.getSuggestionsProvider());
        style = CommandCoordinates.style(value, spans);
        toggle.visible = style != Style.NONE;
        toggle.setMessage(
                switch (style) {
                    case ABSOLUTE -> UiText.component("Absolute");
                    case MIXED -> UiText.component("Mixed");
                    default -> UiText.component("Relative");
                });
        String at = UiText.format("%s, %s, %s", block.getX(), block.getY(), block.getZ());
        toggle.setTooltip(
                Tooltip.create(
                        switch (style) {
                            case RELATIVE ->
                                    UiText.component(
                                            "Coordinates are relative (~) to this block. Click for absolute positions from %s.",
                                            at);
                            case MIXED ->
                                    UiText.component(
                                            "Some coordinates are absolute, some relative (~). Click for ~ offsets from this block at %s.",
                                            at);
                            default ->
                                    UiText.component(
                                            "Coordinates are absolute. Click for ~ offsets from this block at %s.",
                                            at);
                        }));
    }

    private void convert(boolean toAbsolute) {
        checked = null;
        refresh();
        if (spans.isEmpty()) return;
        String value = command.getValue();
        command.setValue(
                toAbsolute
                        ? CommandCoordinates.toAbsolute(
                                value, spans, block.getX(), block.getY(), block.getZ())
                        : CommandCoordinates.toRelative(
                                value, spans, block.getX(), block.getY(), block.getZ()));
        refresh();
    }
}
