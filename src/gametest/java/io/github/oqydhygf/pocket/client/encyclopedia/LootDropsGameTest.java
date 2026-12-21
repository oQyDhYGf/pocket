package io.github.oqydhygf.pocket.client.encyclopedia;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.screen.EntityEncyclopediaScreen;
import io.github.oqydhygf.pocket.loot.LootCalculator;
import io.github.oqydhygf.pocket.map.MapServerService;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.JukeboxSong;
import net.minecraft.world.level.block.ColorCollection;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Drop odds and conditions against the vanilla tables, and the report reaching the encyclopedia.
 */
@SuppressWarnings("UnstableApiUsage")
public final class LootDropsGameTest implements FabricClientGameTest {
    private static final Vec3 ORIGIN = new Vec3(0.5, 5, 0.5);

    @Override
    public void runTest(ClientGameTestContext context) {
        try (var game = createWorld(context)) {
            prepareGround(game);
            game.getServer().runOnServer(server -> checkOdds(server.overworld()));
            game.getServer().runOnServer(server -> checkConditions(server.overworld()));
            // Peaceful refuses to create hostile mobs, but their drops still apply elsewhere.
            game.getServer()
                    .runOnServer(
                            server -> {
                                var difficulty = server.overworld().getDifficulty();
                                server.setDifficulty(Difficulty.PEACEFUL, true);
                                try {
                                    var zombie =
                                            LootCalculator.report(
                                                    server.overworld(), ORIGIN, EntityTypes.ZOMBIE);
                                    expect(zombie, Items.ROTTEN_FLESH, 0, 2 / 3f, 1);
                                } finally {
                                    server.setDifficulty(difficulty, true);
                                }
                            });
            game.getServer()
                    .runOnServer(server -> checkEveryVanillaTableIsExact(server.overworld()));

            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> PocketClient.serverData().loot(EntityTypes.ZOMBIE) != null);
            context.runOnClient(
                    client -> {
                        var report = PocketClient.serverData().loot(EntityTypes.ZOMBIE);
                        check(
                                report.drops().getFirst().item().getItem() == Items.ROTTEN_FLESH,
                                "The client receives the zombie's drops in table order");
                        check(
                                find(report, Items.IRON_INGOT).requirements().size() == 1,
                                "Conditions reach the client");
                    });
            context.runOnClient(
                    client ->
                            client.gui.setScreen(
                                    new EntityEncyclopediaScreen(PocketClient.settingsHub())));
            context.waitTicks(2);
            context.runOnClient(
                    client -> {
                        var screen = (EntityEncyclopediaScreen) client.gui.screen();
                        search(screen).setValue("zombie");
                        screen.openRow(screen.shownRows().getFirst());
                    });
            context.waitTicks(3);
            context.runOnClient(client -> checkLayout(client.gui.screen()));
            jumpToSection(context, "Drops");
            context.getInput().setCursorPos(4, 716);
            context.waitTick();
            context.takeScreenshot("loot-drops");
            var ironPoint =
                    context.computeOnClient(
                            client -> {
                                var list = details(client.gui.screen());
                                var window = client.getWindow();
                                double sx =
                                        (double) window.getScreenWidth()
                                                / window.getGuiScaledWidth();
                                double sy =
                                        (double) window.getScreenHeight()
                                                / window.getGuiScaledHeight();
                                // Section heading (14) + Drops header (13) + Rotten Flesh (20) +
                                // half of Iron Ingot (10)
                                return new double[] {
                                    (list.getX() + 60) * sx,
                                    (list.getY() + 4 + 14 + 13 + 20 + 10) * sy
                                };
                            });
            context.getInput().setCursorPos(ironPoint[0], ironPoint[1]);
            context.waitTick();
            context.takeScreenshot("loot-tooltip");
            context.getInput().setCursorPos(4, 716);
            jumpToSection(context, "Attributes");
            context.waitTick();
            context.takeScreenshot("zombie-attributes");
            jumpToSection(context, "Spawning");
            context.waitTick();
            context.takeScreenshot("zombie-spawning");
            // The open encyclopedia pauses a singleplayer world, and drops must not wait for it.
            context.runOnClient(
                    client -> {
                        check(client.isPaused(), "The encyclopedia pauses singleplayer");
                        var screen = (EntityEncyclopediaScreen) client.gui.screen();
                        search(screen).setValue("husk");
                        screen.openRow(screen.shownRows().getFirst());
                    });
            context.waitFor(client -> PocketClient.serverData().loot(EntityTypes.HUSK) != null, 20);
            // With cheats on, Summon runs /summon for the open entity.
            game.getServer()
                    .runOnServer(
                            server -> {
                                ((net.minecraft.client.server.IntegratedServer) server)
                                        .setWorldAllowCommands(true);
                                server.getPlayerList()
                                        .getPlayers()
                                        .forEach(server.getPlayerList()::sendPlayerPermissionLevel);
                            });
            context.waitFor(
                    client ->
                            client.player.connection.getCommands().getRoot().getChild("summon")
                                    != null);
            context.waitTick();
            context.runOnClient(
                    client ->
                            check(
                                    client.gui.screen().children().stream()
                                            .anyMatch(
                                                    child ->
                                                            child instanceof Button button
                                                                    && button.getMessage()
                                                                            .getString()
                                                                            .equals("Summon")
                                                                    && button.active),
                                    "Summon works with cheats on"));
            context.clickScreenButton("Summon");
            context.waitTicks(2);
            game.getServer()
                    .runOnServer(
                            server ->
                                    check(
                                            !server.overworld()
                                                    .getEntities(EntityTypes.HUSK, entity -> true)
                                                    .isEmpty(),
                                            "Summon creates the entity"));
            // A #word offers tags as it is typed; Tab takes the first. Compact details hide the
            // search, so Escape goes back to the table first.
            // The last section's tab brings it to the top, and its tags search when clicked.
            jumpToSection(context, "Tags");
            context.waitTick();
            context.takeScreenshot("entity-tags");
            context.runOnClient(
                    client ->
                            check(
                                    ((EntityEncyclopediaScreen) client.gui.screen())
                                            .highlightedSection()
                                            .equals("Tags"),
                                    "Jumping to the last section highlights its tab"));
            clickButton(context, "#undead");
            context.runOnClient(
                    client -> {
                        var screen = (EntityEncyclopediaScreen) client.gui.screen();
                        check(
                                search(screen).getValue().equals("#undead ")
                                        && screen.shownRows().stream()
                                                .allMatch(row -> row.tags().contains("#undead")),
                                "Clicking a tag searches for it");
                        search(screen).setValue("husk");
                        screen.openRow(screen.shownRows().getFirst());
                    });
            context.runOnClient(
                    client -> {
                        if (((EntityEncyclopediaScreen) client.gui.screen()).compactLayout()
                                && ((EntityEncyclopediaScreen) client.gui.screen()).detailsOpen())
                            client.gui
                                    .screen()
                                    .keyPressed(
                                            new net.minecraft.client.input.KeyEvent(
                                                    GLFW.GLFW_KEY_ESCAPE, 0, 0));
                    });
            context.runOnClient(
                    client -> {
                        var screen = (EntityEncyclopediaScreen) client.gui.screen();
                        var search = search(screen);
                        screen.setFocused(search);
                        search.setValue("#undea");
                        check(
                                screen.suggestionNames().contains("#undead"),
                                "Typing #undea offers #undead: " + screen.suggestionNames());
                    });
            context.waitTick();
            context.takeScreenshot("entity-tag-suggestions");
            context.getInput().pressKey(GLFW.GLFW_KEY_TAB);
            context.waitTick();
            context.runOnClient(
                    client -> {
                        var screen = (EntityEncyclopediaScreen) client.gui.screen();
                        check(
                                search(screen).getValue().equals("#undead ")
                                        && screen.suggestionNames().isEmpty(),
                                "Tab completes the tag: " + search(screen).getValue());
                        check(
                                screen.shownRows().stream()
                                        .noneMatch(row -> row.id().equals("minecraft:cow")),
                                "The completed tag filters");
                        var field = search(screen);
                        field.setValue("#");
                        String second = screen.suggestionNames().get(1);
                        screen.mouseMoved(field.getX() + 10, field.getBottom() + 24);
                        screen.keyPressed(
                                new net.minecraft.client.input.KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
                        check(
                                field.getValue().equals(second + " "),
                                "Enter accepts the suggestion highlighted by the pointer");
                    });
            context.runOnClient(client -> client.gui.setScreen(null));
            checkLootCanBeWithheld(context, game);
        }
    }

    /** A server that stops sharing drops tells the client, which asks again once it resumes. */
    private static void checkLootCanBeWithheld(
            ClientGameTestContext context, TestSingleplayerContext game) {
        game.getServer()
                .runOnServer(
                        server -> {
                            var cfg = MapServerService.config().copy();
                            cfg.allowLootSync = false;
                            MapServerService.applyConfig(server, cfg);
                        });
        context.waitFor(client -> !PocketClient.serverData().access().loot());
        context.runOnClient(
                client ->
                        check(
                                !PocketClient.serverData().lootAvailable()
                                        && PocketClient.serverData().loot(EntityTypes.SKELETON)
                                                == null,
                                "A client the server keeps drops from does not wait for them"));
        game.getServer()
                .runOnServer(
                        server -> {
                            var cfg = MapServerService.config().copy();
                            cfg.allowLootSync = true;
                            MapServerService.applyConfig(server, cfg);
                        });
        context.waitFor(client -> PocketClient.serverData().access().loot());
        context.waitFor(client -> PocketClient.serverData().loot(EntityTypes.SKELETON) != null);
    }

    private static AbstractScrollArea details(Screen screen) {
        return screen.children().stream()
                .filter(AbstractScrollArea.class::isInstance)
                .map(AbstractScrollArea.class::cast)
                .toList()
                .getLast();
    }

    private static void checkOdds(ServerLevel level) {
        var zombie = LootCalculator.report(level, ORIGIN, EntityTypes.ZOMBIE);
        check(zombie.hasTable() && !zombie.estimated(), "Zombie drops are exact");
        expect(zombie, Items.ROTTEN_FLESH, 0, 2 / 3f, 1);
        expect(zombie, Items.ROTTEN_FLESH, 3, 1 - 1 / 18f, 2.5f);
        // Iron, carrot and potato share one pool: 2.5% plus 1% per Looting level, split three ways.
        expect(zombie, Items.IRON_INGOT, 0, 0.025f / 3, 0.025f / 3);
        expect(zombie, Items.IRON_INGOT, 3, 0.055f / 3, 0.055f / 3);

        var witherSkeleton = LootCalculator.report(level, ORIGIN, EntityTypes.WITHER_SKELETON);
        expect(witherSkeleton, Items.WITHER_SKELETON_SKULL, 0, 0.025f, 0.025f);
        expect(witherSkeleton, Items.WITHER_SKELETON_SKULL, 3, 0.055f, 0.055f);
        // -1 to 1 coal reads as an empty stack below 1, before Looting adds 0 to 3 to it.
        expect(witherSkeleton, Items.COAL, 0, 1 / 3f, 1 / 3f);
        expect(witherSkeleton, Items.COAL, 3, 8 / 9f, 11 / 6f);

        var sheep = LootCalculator.report(level, ORIGIN, EntityTypes.SHEEP);
        expect(sheep, Items.WOOL.white(), 0, 1, 1);
        expect(sheep, Items.MUTTON, 0, 1, 1.5f);

        expect(
                LootCalculator.report(level, ORIGIN, EntityTypes.COD),
                Items.BONE_MEAL,
                3,
                0.05f,
                0.05f);

        check(
                !LootCalculator.report(level, ORIGIN, EntityTypes.ARROW).hasTable(),
                "Entities that are not alive have no drops");
    }

    private static void checkConditions(ServerLevel level) {
        var zombie = LootCalculator.report(level, ORIGIN, EntityTypes.ZOMBIE);
        check(needs(zombie, Items.ROTTEN_FLESH).isEmpty(), "Rotten flesh always drops");
        check(
                needs(zombie, Items.IRON_INGOT).equals(List.of(List.of(Kind.PLAYER_KILL))),
                "Iron needs a player kill: " + needs(zombie, Items.IRON_INGOT));
        // Burning or a Fire Aspect weapon cooks the potato, which still needs a player kill.
        check(
                needs(zombie, Items.BAKED_POTATO)
                        .equals(
                                List.of(
                                        List.of(Kind.ON_FIRE, Kind.PLAYER_KILL),
                                        List.of(Kind.FIRE_WEAPON, Kind.PLAYER_KILL))),
                "Baked potatoes need fire and a player: " + needs(zombie, Items.BAKED_POTATO));
        expect(zombie, Items.BAKED_POTATO, 0, 0.025f / 3, 0.025f / 3);
        check(
                needs(zombie, Items.RED_MUSHROOM).equals(List.of(List.of(Kind.RIDING))),
                "Mushrooms need a zombie horse: " + needs(zombie, Items.RED_MUSHROOM));

        var magmaCube = LootCalculator.report(level, ORIGIN, EntityTypes.MAGMA_CUBE);
        var cream = find(magmaCube, Items.MAGMA_CREAM);
        check(
                cream.requirements().getFirst().getFirst().kind() == Kind.SIZE
                        && cream.requirements().getFirst().getFirst().value().equals("2+"),
                "Magma cream needs size 2 or more: " + cream.requirements());
        expect(magmaCube, Items.MAGMA_CREAM, 0, 0.25f, 0.25f);
        var froglight = find(magmaCube, Items.PEARLESCENT_FROGLIGHT);
        var frog = froglight.requirements().getFirst().getFirst();
        check(
                frog.kind() == Kind.KILLED_BY
                        && frog.value().equals("minecraft:frog")
                        && frog.detail().equals("minecraft:warm"),
                "Pearlescent froglights need a warm frog: " + froglight.requirements());
        expect(magmaCube, Items.PEARLESCENT_FROGLIGHT, 0, 1, 1);

        var slime = LootCalculator.report(level, ORIGIN, EntityTypes.SLIME);
        check(
                needs(slime, Items.SLIME_BALL).equals(List.of(List.of(Kind.SIZE))),
                "Slime balls need the smallest slime: " + needs(slime, Items.SLIME_BALL));

        var sheep = LootCalculator.report(level, ORIGIN, EntityTypes.SHEEP);
        // Every color sits in one list of alternatives, after white: each must still be reached.
        ColorCollection.zipApply(
                Items.WOOL,
                ColorCollection.VALUES,
                (wool, dye) -> {
                    String color = dye.getSerializedName();
                    var needs = find(sheep, wool).requirements();
                    check(
                            needs.size() == 1
                                    && needs.getFirst()
                                            .equals(
                                                    List.of(
                                                            new SyncPayloads.LootCondition(
                                                                    Kind.COLOR, color, ""),
                                                            SyncPayloads.LootCondition.of(
                                                                    Kind.NOT_SHEARED))),
                            "Wool needs an unsheared " + color + " sheep: " + needs);
                });
        Items.WOOL.forEach(wool -> expect(sheep, wool, 0, 1, 1));

        var creeper = LootCalculator.report(level, ORIGIN, EntityTypes.CREEPER);
        var disc = find(creeper, Items.MUSIC_DISC_13);
        check(
                disc.requirements().getFirst().getFirst().value().equals("#minecraft:skeletons"),
                "Music discs need a skeleton: " + disc.requirements());

        var ghast = LootCalculator.report(level, ORIGIN, EntityTypes.GHAST);
        check(
                needs(ghast, Items.MUSIC_DISC_TEARS)
                        .equals(List.of(List.of(Kind.KILLED_BY, Kind.PLAYER_KILL))),
                "Tears needs a reflected fireball: " + needs(ghast, Items.MUSIC_DISC_TEARS));

        var witherSkeleton = LootCalculator.report(level, ORIGIN, EntityTypes.WITHER_SKELETON);
        check(
                needs(witherSkeleton, Items.WITHER_SKELETON_SKULL)
                        .equals(List.of(List.of(Kind.PLAYER_KILL))),
                "Skulls need a player kill");
        check(needs(witherSkeleton, Items.BONE).isEmpty(), "Bones always drop");
    }

    /**
     * Every vanilla mob table uses only rules the exact calculation reads, and every condition in
     * them has a description. Each report goes to the log, for reviewing the drops in full.
     */
    private static void checkEveryVanillaTableIsExact(ServerLevel level) {
        var estimated = new ArrayList<String>();
        var undescribed = new ArrayList<String>();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (!(type.create(level, EntitySpawnReason.COMMAND) instanceof LivingEntity)) continue;
            var report = LootCalculator.report(level, ORIGIN, type);
            String id = EntityType.getKey(type).toString();
            if (report.estimated()) estimated.add(id);
            for (var drop : report.drops()) {
                for (var way : drop.requirements())
                    for (var part : way)
                        if (part.kind() == Kind.OTHER) undescribed.add(id + ": " + part.value());
                Pocket.LOGGER.info(
                        "Loot {} {} \"{}\"{} {} needs {}",
                        id,
                        BuiltInRegistries.ITEM.getKey(drop.item().getItem()),
                        drop.item().getHoverName().getString(),
                        JukeboxSong.fromStack(drop.item())
                                .map(song -> " / " + song.value().description().getString())
                                .orElse(""),
                        drop.odds().stream()
                                .map(odds -> odds.chance() + "/" + odds.min() + "-" + odds.max())
                                .collect(Collectors.joining(" ")),
                        drop.requirements());
            }
        }
        check(estimated.isEmpty(), "Estimated instead of exact: " + estimated);
        check(undescribed.isEmpty(), "Conditions without a description: " + undescribed);
    }

    private static List<List<Kind>> needs(SyncPayloads.LootReport report, Item item) {
        return find(report, item).requirements().stream()
                .map(way -> way.stream().map(SyncPayloads.LootCondition::kind).toList())
                .toList();
    }

    private static SyncPayloads.LootDrop find(SyncPayloads.LootReport report, Item item) {
        var drop =
                report.drops().stream()
                        .filter(candidate -> candidate.item().getItem() == item)
                        .findFirst()
                        .orElse(null);
        check(drop != null, "Expected a drop of " + item + " from " + report.entityType());
        return drop;
    }

    private static void expect(
            SyncPayloads.LootReport report, Item item, int looting, float chance, float average) {
        int index = java.util.Arrays.stream(SyncPayloads.LOOTING).boxed().toList().indexOf(looting);
        check(index >= 0, "Reports cover no Looting and Looting III, not " + looting);
        var odds = find(report, item).odds().get(index);
        check(
                Math.abs(odds.chance() - chance) < 1e-5,
                item + " at Looting " + looting + ": chance " + odds.chance() + ", not " + chance);
        check(
                Math.abs(odds.average() - average) < 1e-5,
                item
                        + " at Looting "
                        + looting
                        + ": average "
                        + odds.average()
                        + ", not "
                        + average);
    }
}
