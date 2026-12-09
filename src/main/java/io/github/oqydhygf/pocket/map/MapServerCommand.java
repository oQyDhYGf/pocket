package io.github.oqydhygf.pocket.map;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.github.oqydhygf.pocket.map.MapServerConfig.Amount;
import io.github.oqydhygf.pocket.map.MapServerConfig.Option;
import io.github.oqydhygf.pocket.map.MapServerConfig.Toggle;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code /pocketserver}: shows and changes the server's map settings ({@code
 * config/pocket/server.json}) in game. Changes are saved to the file and apply at once, like edits
 * of the file. Admins (and the host of a singleplayer or LAN world, who owns it) may use it, and
 * the server console. Its own name, since {@code /pocket} is a client command of players with
 * Pocket, which would take it over. Messages are in English: players without Pocket have no
 * translations of them.
 */
public final class MapServerCommand {
    private static final String VALUE = "value";

    private MapServerCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registries, environment) -> dispatcher.register(command()));
    }

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        LiteralArgumentBuilder<CommandSourceStack> root =
                Commands.literal("pocketserver")
                        .requires(MapServerCommand::mayChange)
                        .executes(context -> list(context.getSource()));
        for (Option option : MapServerConfig.OPTIONS) {
            root.then(
                    Commands.literal(option.key())
                            .executes(context -> show(context.getSource(), option))
                            .then(value(option)));
        }
        return root;
    }

    /** {@code <value>}, which changes the setting to it. */
    private static ArgumentBuilder<CommandSourceStack, ?> value(Option option) {
        return switch (option) {
            case Toggle toggle ->
                    Commands.argument(VALUE, BoolArgumentType.bool())
                            .executes(
                                    context -> {
                                        boolean on = BoolArgumentType.getBool(context, VALUE);
                                        return change(
                                                context.getSource(),
                                                toggle,
                                                cfg -> toggle.set().accept(cfg, on));
                                    });
            case Amount amount ->
                    Commands.argument(
                                    VALUE, IntegerArgumentType.integer(amount.min(), amount.max()))
                            .executes(
                                    context -> {
                                        int n = IntegerArgumentType.getInteger(context, VALUE);
                                        return change(
                                                context.getSource(),
                                                amount,
                                                cfg -> amount.set().accept(cfg, n));
                                    });
        };
    }

    /** Admins, the console, and the host of a singleplayer or LAN world. */
    private static boolean mayChange(CommandSourceStack source) {
        if (Commands.hasPermission(Commands.LEVEL_ADMINS).test(source)) return true;
        ServerPlayer player = source.getPlayer();
        return player != null && source.getServer().isSingleplayerOwner(player.nameAndId());
    }

    /** Every setting with its value, each one a click away from being changed. */
    private static int list(CommandSourceStack source) {
        MapServerConfig cfg = MapServerService.config();
        MutableComponent text =
                Component.literal("Pocket server settings (click one to change it):")
                        .withStyle(ChatFormatting.GOLD);
        for (Option option : MapServerConfig.OPTIONS) {
            text.append(Component.literal("\n  "));
            text.append(line(option, cfg));
        }
        source.sendSuccess(() -> text, false);
        return MapServerConfig.OPTIONS.size();
    }

    private static Component line(Option option, MapServerConfig cfg) {
        String command = "/pocketserver " + option.key() + " ";
        return Component.literal(option.key())
                .withStyle(
                        style ->
                                style.withColor(ChatFormatting.AQUA)
                                        .withClickEvent(new ClickEvent.SuggestCommand(command))
                                        .withHoverEvent(
                                                new HoverEvent.ShowText(
                                                        Component.literal(option.meaning()))))
                .append(Component.literal(" = ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(option.value(cfg)).withStyle(ChatFormatting.WHITE));
    }

    /** One setting: its value, what it does, and what it may be set to. */
    private static int show(CommandSourceStack source, Option option) {
        MapServerConfig cfg = MapServerService.config();
        MutableComponent text = Component.empty().append(line(option, cfg));
        text.append(Component.literal("\n" + option.meaning()).withStyle(ChatFormatting.GRAY));
        String values =
                switch (option) {
                    case Toggle toggle -> "true or false";
                    case Amount amount -> amount.min() + " to " + amount.max();
                };
        String byDefault = option.value(new MapServerConfig());
        text.append(
                Component.literal("\nValues: " + values + " (default " + byDefault + ")")
                        .withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> text, false);
        return 1;
    }

    private static int change(
            CommandSourceStack source, Option option, Consumer<MapServerConfig> edit) {
        String before = option.value(MapServerService.config());
        String problem = MapServerService.changeConfig(source.getServer(), edit);
        if (problem != null) {
            source.sendFailure(
                    Component.literal("Could not change " + option.key() + ": " + problem));
            return 0;
        }
        String after = option.value(MapServerService.config());
        // Other admins see it too, like other changes to how the server runs.
        source.sendSuccess(
                () ->
                        Component.literal(
                                after.equals(before)
                                        ? option.key() + " is already " + after
                                        : "Set " + option.key() + " to " + after),
                !after.equals(before));
        return 1;
    }
}
