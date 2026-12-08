package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.mixin.EntitySelectorAccessor;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Who a selector would target, seen from the player's position. Singleplayer asks the integrated
 * server for the exact answer; elsewhere the client checks its loaded entities and lists the
 * filters only the server can evaluate.
 */
public final class SelectorMatches {
    /** Filters that read server-only state such as tags, scores and advancements. */
    public static final Set<String> SERVER_ONLY =
            Set.of("tag", "scores", "advancements", "predicate", "nbt", "level", "gamemode");

    public static final int LISTED = 50;

    /** {@code reference} targets exactly this entity: a player's name, otherwise its UUID. */
    public record Match(
            Component name, EntityType<?> type, double distance, Vec3 position, String reference) {}

    /**
     * @param total every match, even beyond the listed ones
     * @param exact true when the server evaluated every filter
     * @param ignored server-only filters the client preview skipped
     * @param error why the selector could not be evaluated, or null
     */
    public record Result(
            List<Match> matches, int total, boolean exact, List<String> ignored, Component error) {
        static Result failed(Component error) {
            return new Result(List.of(), 0, false, List.of(), error);
        }
    }

    private SelectorMatches() {}

    public static CompletableFuture<Result> find(Minecraft client, SelectorDraft draft) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null)
            return CompletableFuture.completedFuture(
                    Result.failed(UiText.component("Join a world to preview targets.")));
        MinecraftServer server = client.getSingleplayerServer();
        if (server != null) return onServer(server, player.getUUID(), draft.text());
        return CompletableFuture.completedFuture(onClient(client.level, player, draft));
    }

    private static CompletableFuture<Result> onServer(
            MinecraftServer server, UUID id, String text) {
        return server.submit(
                () -> {
                    ServerPlayer player = server.getPlayerList().getPlayer(id);
                    if (player == null)
                        return Result.failed(UiText.component("Join a world to preview targets."));
                    try {
                        EntitySelector selector = parse(text);
                        // A read-only preview on the player's own world: selectors work even with
                        // cheats off.
                        List<? extends Entity> found =
                                selector.findEntities(
                                        player.createCommandSourceStack()
                                                .withSuppressedOutput()
                                                .withMaximumPermission(
                                                        LevelBasedPermissionSet.GAMEMASTER));
                        return result(found, player.position(), true, List.of());
                    } catch (CommandSyntaxException exception) {
                        return Result.failed(CommandSlot.describe(exception));
                    }
                });
    }

    private static Result onClient(ClientLevel level, LocalPlayer player, SelectorDraft draft) {
        List<String> ignored =
                draft.options().stream()
                        .map(SelectorDraft.Option::key)
                        .filter(SERVER_ONLY::contains)
                        .distinct()
                        .toList();
        EntitySelector full, selector;
        try {
            // The whole selector still parses here: typos in server-only filters show, and
            // gamemode, level and advancements keep it to players.
            full = parse(draft.text());
            selector = parse(draft.without(SERVER_ONLY).text());
        } catch (CommandSyntaxException exception) {
            return Result.failed(CommandSlot.describe(exception));
        }
        var access = (EntitySelectorAccessor) selector;
        Vec3 origin = access.pocket$position().apply(player.position());
        AABB box = access.pocket$absoluteAabb(origin);
        Predicate<Entity> predicate = access.pocket$predicate(origin, box, null);
        List<Entity> candidates = new ArrayList<>();
        if (access.pocket$currentEntity()) candidates.add(player);
        else if (access.pocket$playerName() != null) {
            // The server looks names up ignoring case.
            level.players().stream()
                    .filter(
                            other ->
                                    other.getPlainTextName()
                                            .equalsIgnoreCase(access.pocket$playerName()))
                    .forEach(candidates::add);
        } else if (access.pocket$entityUuid() != null) {
            for (Entity entity : level.entitiesForRendering())
                if (entity.getUUID().equals(access.pocket$entityUuid())) candidates.add(entity);
        } else if (!full.includesEntities()) candidates.addAll(level.players());
        else level.entitiesForRendering().forEach(candidates::add);
        List<Entity> found = new ArrayList<>();
        for (Entity entity : candidates) {
            try {
                if (predicate.test(entity)) found.add(entity);
            } catch (RuntimeException exception) {
                // A filter that needs server state cannot match on the client.
            }
        }
        return result(access.pocket$sortAndLimit(origin, found), player.position(), false, ignored);
    }

    private static EntitySelector parse(String text) throws CommandSyntaxException {
        StringReader reader = new StringReader(text);
        EntitySelector selector = new EntitySelectorParser(reader, true).parse();
        if (reader.canRead())
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                    .dispatcherUnknownArgument()
                    .createWithContext(reader);
        return selector;
    }

    private static Result result(
            List<? extends Entity> found, Vec3 from, boolean exact, List<String> ignored) {
        List<Match> matches = new ArrayList<>();
        for (Entity entity : found.subList(0, Math.min(LISTED, found.size())))
            matches.add(
                    new Match(
                            entity.getDisplayName(),
                            entity.getType(),
                            Math.sqrt(entity.distanceToSqr(from)),
                            entity.position(),
                            entity.getScoreboardName()));
        return new Result(List.copyOf(matches), found.size(), exact, ignored, null);
    }
}
