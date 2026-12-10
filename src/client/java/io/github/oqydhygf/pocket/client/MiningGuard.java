package io.github.oqydhygf.pocket.client;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.scan.BlockListArgument;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Wall and Floor helpers: blocks the local player may not start or keep breaking. Only the client
 * refuses, so the server never sees an attempt.
 */
public final class MiningGuard {
    private static String parsedList;
    private static RegistryAccess parsedRegistries;
    private static Set<Block> wallBlocks = Set.of();
    private static final long CHAT_REPEAT_MILLIS = 3000;
    private static @Nullable String lastChat;
    private static long lastChatMillis;

    private MiningGuard() {}

    /** Whether breaking {@code pos} must be refused; says why, where the helper's setting asks. */
    public static boolean refuses(BlockPos pos) {
        Minecraft client = Minecraft.getInstance();
        PocketSettings settings = PocketClient.settings();
        LocalPlayer player = client.player;
        Level level = client.level;
        if (settings == null || player == null || level == null) return false;
        if (settings.miningBypassSneaking.get() && player.isShiftKeyDown()) return false;
        if (settings.floorHelper.get() && pos.getY() < player.getBlockY()) {
            notify(
                    client,
                    settings.floorMessage.get(),
                    UiText.component(
                            "%s: that block is below your feet",
                            helper(UiText.component("Floor helper"))));
            return true;
        }
        if (settings.wallHelper.get()) {
            BlockPos marker = wallAbove(level, pos, settings);
            if (marker != null) {
                notify(
                        client,
                        settings.wallMessage.get(),
                        UiText.component(
                                "%s: protected by %s at %s",
                                helper(UiText.component("Wall helper")),
                                level.getBlockState(marker)
                                        .getBlock()
                                        .getName()
                                        .withStyle(ChatFormatting.AQUA),
                                Component.literal(
                                                marker.getX()
                                                        + ", "
                                                        + marker.getY()
                                                        + ", "
                                                        + marker.getZ())
                                        .withStyle(ChatFormatting.YELLOW)));
                return true;
            }
        }
        return false;
    }

    /** The nearest wall block above {@code pos} within the wall range, or null. */
    public static @Nullable BlockPos wallAbove(Level level, BlockPos pos, PocketSettings settings) {
        Set<Block> blocks = wallBlocks(level.registryAccess(), settings.wallBlocks.get());
        if (blocks.isEmpty()) return null;
        int top = Math.min(level.getMaxY(), pos.getY() + settings.wallRange.get().intValue());
        BlockPos.MutableBlockPos cursor = pos.mutable();
        for (int y = pos.getY() + 1; y <= top; y++) {
            if (isWall(level.getBlockState(cursor.setY(y)), blocks)) return cursor.immutable();
        }
        return null;
    }

    public static boolean isWall(BlockState state, Set<Block> blocks) {
        // Air never protects anything, even if a tag lists it.
        return !state.isAir() && blocks.contains(state.getBlock());
    }

    /**
     * The blocks the list names, parsed again only when the list or the world's registries change.
     * Each entry is parsed on its own, so one typo does not switch off the rest.
     */
    public static Set<Block> wallBlocks(RegistryAccess registries, String list) {
        if (list.equals(parsedList) && registries == parsedRegistries) return wallBlocks;
        BlockListArgument parser = new BlockListArgument(registries);
        Set<Block> blocks = new HashSet<>();
        for (String entry : list.split("[,\\s]+")) {
            if (entry.isEmpty()) continue;
            try {
                blocks.addAll(parser.parseQuery(entry).values());
            } catch (CommandSyntaxException exception) {
                Pocket.LOGGER.warn("Ignoring wall block \"{}\": {}", entry, exception.getMessage());
            }
        }
        parsedList = list;
        parsedRegistries = registries;
        wallBlocks = Set.copyOf(blocks);
        return wallBlocks;
    }

    private static MutableComponent helper(MutableComponent name) {
        return name.withStyle(ChatFormatting.GOLD);
    }

    private static void notify(Minecraft client, String place, Component message) {
        if (place.equals(PocketSettings.MESSAGE_OFF)) return;
        if (!place.equals(PocketSettings.MESSAGE_CHAT))
            client.gui.hud.setOverlayMessage(message, false);
        if (place.equals(PocketSettings.MESSAGE_ACTION_BAR)) return;
        // Holding the attack key asks again every tick, so chat repeats a reason only now and then.
        String text = message.getString();
        long now = System.currentTimeMillis();
        if (text.equals(lastChat) && now - lastChatMillis < CHAT_REPEAT_MILLIS) return;
        lastChat = text;
        lastChatMillis = now;
        client.gui.hud.getChat().addClientSystemMessage(message);
    }
}
