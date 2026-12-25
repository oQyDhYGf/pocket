package io.github.oqydhygf.pocket.client.scan;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.checkLayout;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.clickButton;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.createWorld;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.fullscreenShots;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.search;
import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.topField;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockReport;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import io.github.oqydhygf.pocket.client.screen.SavedScansScreen;
import io.github.oqydhygf.pocket.client.screen.ScanPresetEditorScreen;
import io.github.oqydhygf.pocket.client.screen.ScanPresetsScreen;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import org.lwjgl.glfw.GLFW;

/** Real commands, server datapack tags, preset management and reloads. */
@SuppressWarnings("UnstableApiUsage")
public final class BlockScanSearchGameTest implements FabricClientGameTest {
    private static final String NAME = "gametest_ores";
    private static final TagKey<Block> CUSTOM =
            TagKey.create(
                    Registries.BLOCK, Identifier.fromNamespaceAndPath("pocket", "search_test"));

    @Override
    public void runTest(ClientGameTestContext context) {
        String original =
                context.computeOnClient(client -> PocketClient.scanPresets().presets().get(NAME));
        try (TestSingleplayerContext game = createWorld(context)) {
            game.getServer().runCommand("setblock 0 8 0 diamond_ore");
            game.getServer().runCommand("setblock 1 8 0 deepslate_diamond_ore");
            game.getServer().runCommand("setblock 2 8 0 emerald_ore");
            game.getServer().runCommand("setblock 3 8 0 ancient_debris");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(
                    client ->
                            PocketClient.scans().available(client)
                                    && client.level
                                            .getBlockState(new BlockPos(3, 8, 0))
                                            .is(Blocks.ANCIENT_DEBRIS));
            testParser(context);
            testImmovableTag(context, game);
            command(context, "pocket scan #minecraft:diamond_ores 0 8 0 3 8 0");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 2,
                                    "A tag scan must include both ore variants, excluding unrelated blocks"));
            command(context, "pocket scan #diamond_ores,diamond_ore ancient_debris 0 8 0 3 8 0");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 3,
                                    "Mixed tag and ID searches must be additive and deduplicate their matches"));

            writePack(game, "diamond_ore");
            game.getServer().runOnServer(server -> server.getPackRepository().reload());
            game.getServer().runCommand("datapack enable \"file/pocket_scan_search\"");
            waitForTag(context, Blocks.DIAMOND_ORE);
            testNameReservations(context);
            GameTestSupport.deleteScans(context);
            testCreation(context);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scanPresets()
                                        .presets()
                                        .get(NAME)
                                        .equals("#pocket:search_test,minecraft:ancient_debris"),
                                "Saving must preserve canonical selectors rather than expanding tags");
                        check(
                                PocketClient.scans().markedCount() == 0
                                        && !PocketClient.scans().busy(),
                                "Creating a preset must not run a scan");
                    });
            for (String invalid :
                    new String[] {
                        "pocket scan #pocket:missing",
                        "pocket scan #pocket:empty",
                        "pocket scan #minecraft:diamond_ores,",
                        "pocket scan missing_preset",
                        "pocket scan gametest ores",
                        "pocket scan preset save " + NAME + " #pocket:missing",
                        "pocket scan preset save " + NAME + " stone ~ ~ ~ ~ ~ ~",
                        "pocket scan preset save Invalid stone"
                    }) command(context, invalid);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().markedCount() == 0
                                        && !PocketClient.scans().busy(),
                                "Invalid or empty searches must not start work or alter marks");
                        check(
                                PocketClient.scanPresets()
                                        .presets()
                                        .get(NAME)
                                        .equals("#pocket:search_test,minecraft:ancient_debris"),
                                "Invalid preset updates must preserve the previous search");
                        check(
                                !PocketClient.scanPresets().presets().containsKey("Invalid"),
                                "Invalid names must not be saved");
                    });
            testPresetSuggestions(context);
            command(context, "pocket scan " + NAME + " 3 8 0 0 8 0");
            done(context);
            context.runOnClient(
                    client ->
                            check(
                                    PocketClient.scans().markedCount() == 2,
                                    "Presets must support inclusive, reversed area bounds"));
            testScreen(context);

            // The same saved expression must use new tag members after a server datapack reload.
            writePack(game, "emerald_ore");
            game.getServer().runCommand("reload");
            waitForTag(context, Blocks.EMERALD_ORE);
            GameTestSupport.deleteScans(context);
            command(context, "pocket scan " + NAME + " 0 8 0 3 8 0");
            done(context);
            context.runOnClient(
                    client -> {
                        check(
                                PocketClient.scans().markedCount() == 2
                                        && PocketClient.scans().contains(new BlockPos(2, 8, 0))
                                        && !PocketClient.scans().contains(new BlockPos(0, 8, 0)),
                                "A preset must resolve the server's current tags each time it runs");
                        PocketClient.scanPresets().load();
                        check(
                                PocketClient.scanPresets()
                                        .presets()
                                        .get(NAME)
                                        .equals("#pocket:search_test,minecraft:ancient_debris"),
                                "Presets must survive reloading their backing file");
                    });
            openManager(context);
            context.runOnClient(client -> search(client.gui.screen()).setValue(NAME));
            clickButton(context, "Delete");
            context.runOnClient(
                    client -> {
                        check(
                                !PocketClient.scanPresets().presets().containsKey(NAME),
                                "Deleting in the UI must persist its change");
                        client.gui.setScreen(null);
                    });
            GameTestSupport.waitUntilUnpaused(context);
        } finally {
            context.runOnClient(
                    client -> {
                        // Left behind when the test fails before renaming it back.
                        PocketClient.scanPresets().delete(NAME + "-renamed");
                        if (original != null)
                            check(
                                    PocketClient.scanPresets().save(NAME, original),
                                    "Restore the original preset");
                        else if (PocketClient.scanPresets().presets().containsKey(NAME))
                            check(
                                    PocketClient.scanPresets().delete(NAME),
                                    "Remove the test preset");
                    });
            context.getInput().resizeWindow(1280, 720);
        }
    }

    private static void testParser(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var argument = new BlockListArgument(client.level.registryAccess());
                    try {
                        var parsed =
                                argument.parseQuery(
                                        "#diamond_ores,diamond_ore #minecraft:diamond_ores ancient_debris");
                        check(
                                parsed.values()
                                        .equals(
                                                Set.of(
                                                        Blocks.DIAMOND_ORE,
                                                        Blocks.DEEPSLATE_DIAMOND_ORE,
                                                        Blocks.ANCIENT_DEBRIS)),
                                "Tags and IDs must union their blocks without duplicate results");
                        check(
                                parsed.selectors().size() == 3,
                                "Repeated selectors must be deduplicated");
                        for (String prefix :
                                new String[] {
                                    "#diamond_o",
                                    "stone,#diamond_o",
                                    "stone #diamond_o",
                                    "stone, #minecraft:diamond_o"
                                }) {
                            var suggestions =
                                    argument.listSuggestions(
                                                    null, new SuggestionsBuilder(prefix, 0))
                                            .join();
                            check(
                                    suggestions.getList().stream()
                                            .anyMatch(
                                                    suggestion ->
                                                            suggestion
                                                                            .getText()
                                                                            .equals(
                                                                                    "#minecraft:diamond_ores")
                                                                    && suggestion
                                                                            .apply(prefix)
                                                                            .endsWith(
                                                                                    "#minecraft:diamond_ores")),
                                    "Tag suggestions must work after commas and spaces: " + prefix);
                            int start =
                                    Math.max(prefix.lastIndexOf(','), prefix.lastIndexOf(' ')) + 1;
                            check(
                                    suggestions.getRange().getStart() == start,
                                    "Suggestions must replace only the current selector");
                        }
                        check(
                                argument
                                        .listSuggestions(
                                                null, new SuggestionsBuilder("stone,oak_p", 0))
                                        .join()
                                        .getList()
                                        .stream()
                                        .anyMatch(
                                                suggestion ->
                                                        suggestion
                                                                .getText()
                                                                .equals("minecraft:oak_planks")),
                                "Block ID suggestions must still work after a separator");
                    } catch (CommandSyntaxException exception) {
                        throw new AssertionError(exception);
                    }
                    for (String invalid :
                            new String[] {
                                "#pocket:missing",
                                "stone,",
                                "#",
                                "stone ~ ~ ~",
                                "#diamond_ores 0 0 0 1 1 1"
                            }) {
                        try {
                            argument.parseQuery(invalid);
                            throw new AssertionError(
                                    "Expected invalid preset expression: " + invalid);
                        } catch (CommandSyntaxException expected) {
                            // No selectors may be silently discarded when saving a preset.
                        }
                    }
                });
    }

    private static void testImmovableTag(
            ClientGameTestContext context, TestSingleplayerContext game) {
        String preset = "gametest_immovable";
        String original =
                context.computeOnClient(client -> PocketClient.scanPresets().presets().get(preset));
        String[] fixtures = {
            "obsidian",
            "crying_obsidian",
            "bedrock",
            "reinforced_deepslate",
            "respawn_anchor",
            "chest",
            "furnace",
            "hopper",
            "command_block",
            "oak_sign",
            "white_banner",
            "stone",
            "piston",
            "torch",
            "shulker_box",
            "red_shulker_box",
            "repeater"
        };
        int blockers = 11;
        String area = " 0 16 0 " + (fixtures.length - 1) + " 16 0";
        game.getServer().runCommand("fill 0 15 0 " + (fixtures.length - 1) + " 15 0 stone");
        for (int i = 0; i < fixtures.length; i++)
            game.getServer().runCommand("setblock " + i + " 16 0 " + fixtures[i]);
        game.getConnection().waitForClientboundPackets();
        context.waitFor(
                client ->
                        client.level.getBlockState(new BlockPos(0, 16, 0)).is(Blocks.OBSIDIAN)
                                && client.level
                                        .getBlockState(new BlockPos(14, 16, 0))
                                        .is(Blocks.SHULKER_BOX));
        try {
            context.runOnClient(
                    client -> {
                        var lookup = client.level.registryAccess().lookupOrThrow(Registries.BLOCK);
                        check(
                                lookup.get(TagKey.create(Registries.BLOCK, ScanBlockTags.IMMOVABLE))
                                        .isEmpty(),
                                "The built-in search tag must work without a server-provided registry tag");
                        var argument = new BlockListArgument(client.level.registryAccess());
                        try {
                            Set<Block> matches = argument.parseQuery("#pocket:immovable").values();
                            for (var holder : lookup.listElements().toList()) {
                                Block block = holder.value();
                                boolean expected =
                                        block.getStateDefinition().getPossibleStates().stream()
                                                .anyMatch(
                                                        state ->
                                                                !PistonBaseBlock.isPushable(
                                                                        state,
                                                                        client.level,
                                                                        new BlockPos(0, 16, 0),
                                                                        Direction.EAST,
                                                                        true,
                                                                        Direction.EAST));
                                check(
                                        matches.contains(block) == expected,
                                        "The immovable tag must agree with native piston rules for "
                                                + holder.key().identifier());
                            }
                            for (Block block :
                                    new Block[] {
                                        Blocks.OBSIDIAN,
                                        Blocks.BEDROCK,
                                        Blocks.FURNACE,
                                        Blocks.CHEST,
                                        Blocks.OAK_SIGN,
                                        Blocks.BANNER.white()
                                    })
                                check(
                                        matches.contains(block),
                                        "Piston blockers must be included: " + block);
                            for (Block block :
                                    new Block[] {
                                        Blocks.STONE,
                                        Blocks.TORCH,
                                        Blocks.SHULKER_BOX,
                                        Blocks.DYED_SHULKER_BOX.red(),
                                        Blocks.REPEATER
                                    })
                                check(
                                        !matches.contains(block),
                                        "Movable and break-on-push blocks must be excluded: "
                                                + block);
                            check(
                                    !argument.parseQuery("#pocket:immovable")
                                            .selection()
                                            .matches(Blocks.PISTON.defaultBlockState()),
                                    "Retracted piston states must be excluded even when their block is a candidate");
                            check(
                                    BlockReport.blocksPiston(
                                            Blocks.PISTON
                                                    .defaultBlockState()
                                                    .setValue(PistonBaseBlock.EXTENDED, true)),
                                    "Shared piston checks must still recognize an extended piston as blocked");
                            check(
                                    argument.parseQuery("#pocket:immovable,stone")
                                            .values()
                                            .contains(Blocks.STONE),
                                    "Built-in tags must mix with explicit block IDs");
                            for (String input :
                                    new String[] {
                                        "#pocket:im", "stone,#pocket:im", "stone #pocket:im"
                                    })
                                check(
                                        argument
                                                .listSuggestions(
                                                        null, new SuggestionsBuilder(input, 0))
                                                .join()
                                                .getList()
                                                .stream()
                                                .anyMatch(
                                                        suggestion ->
                                                                suggestion
                                                                        .getText()
                                                                        .equals(
                                                                                "#pocket:immovable")),
                                        "The built-in tag must autocomplete: " + input);
                        } catch (CommandSyntaxException exception) {
                            throw new AssertionError(exception);
                        }
                        if (PocketClient.scanPresets().presets().containsKey(preset))
                            check(
                                    PocketClient.scanPresets().delete(preset),
                                    "Prepare the immovable preset fixture");
                    });
            command(context, "pocket scan #pocket:immovable" + area);
            done(context);
            checkImmovableMarks(context, fixtures.length, blockers);
            GameTestSupport.deleteScans(context);

            openManager(context);
            context.clickScreenButton("Create preset");
            context.runOnClient(
                    client -> {
                        topField(client.gui.screen(), "Preset name").setValue(preset);
                        topField(client.gui.screen(), "Search blocks and tags")
                                .setValue("#pocket:im");
                    });
            clickButton(context, "#pocket:immovable");
            context.runOnClient(
                    client ->
                            check(
                                    saveButton(client.gui.screen()).active,
                                    "The preset editor must accept the built-in immovable tag"));
            context.takeScreenshot("pocket-immovable-preset");
            context.clickScreenButton("Save preset");
            context.runOnClient(
                    client -> {
                        PocketClient.scanPresets().load();
                        check(
                                "#pocket:immovable"
                                        .equals(PocketClient.scanPresets().presets().get(preset)),
                                "The built-in tag must stay symbolic when a preset is persisted");
                        client.gui.setScreen(null);
                    });
            command(context, "pocket scan " + preset + area);
            done(context);
            checkImmovableMarks(context, fixtures.length, blockers);
        } finally {
            GameTestSupport.deleteScans(context);
            context.runOnClient(
                    client -> {
                        if (original != null)
                            check(
                                    PocketClient.scanPresets().save(preset, original),
                                    "Restore the original immovable preset");
                        else if (PocketClient.scanPresets().presets().containsKey(preset))
                            check(
                                    PocketClient.scanPresets().delete(preset),
                                    "Remove the immovable preset fixture");
                        client.gui.setScreen(null);
                    });
        }
    }

    private static void checkImmovableMarks(
            ClientGameTestContext context, int fixtures, int blockers) {
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.scans().markedCount() == blockers,
                            "The tag scan must mark exactly the piston blockers");
                    for (int i = 0; i < fixtures; i++)
                        check(
                                PocketClient.scans().contains(new BlockPos(i, 16, 0))
                                        == (i < blockers),
                                "The tag scan must exclude movable and break-on-push fixture " + i);
                });
    }

    private static void openManager(ClientGameTestContext context) {
        context.setScreen(
                () -> new SavedScansScreen(null, PocketClient.scans(), PocketClient.settings()));
        context.clickScreenButton("Presets");
        context.waitForScreen(ScanPresetsScreen.class);
    }

    private static Button saveButton(Screen screen) {
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals("Save preset"))
                .findFirst()
                .orElseThrow();
    }

    private static void choose(ClientGameTestContext context, String selector) {
        context.runOnClient(
                client ->
                        topField(client.gui.screen(), "Search blocks and tags").setValue(selector));
        clickButton(context, selector);
    }

    private static void select(ClientGameTestContext context, String... wanted) {
        context.clickScreenButton("All");
        var before =
                context.computeOnClient(
                        client ->
                                ((ScanPresetEditorScreen) client.gui.screen()).selectedSelectors());
        var desired = List.of(wanted);
        for (String selector : before) if (!desired.contains(selector)) choose(context, selector);
        for (String selector : desired) if (!before.contains(selector)) choose(context, selector);
        context.runOnClient(
                client -> topField(client.gui.screen(), "Search blocks and tags").setValue(""));
    }

    private static void testNameReservations(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var lookup = client.level.registryAccess().lookupOrThrow(Registries.BLOCK);
                    for (String name : new String[] {"stone", "diamond_ore", "complex-state"})
                        check(
                                ScanPresetNames.conflict(name, lookup)
                                                == ScanPresetNames.Conflict.BLOCK
                                        && !PocketClient.scanPresets().canUseName(name),
                                "Block names must be reserved across namespaces: " + name);
                    for (String name :
                            new String[] {"logs", "diamond_ores", "immovable", "search_test"})
                        check(
                                ScanPresetNames.conflict(name, lookup)
                                                == ScanPresetNames.Conflict.TAG
                                        && !PocketClient.scanPresets().canUseName(name),
                                "Vanilla, built-in and server tag names must be reserved: " + name);
                    Path file = null;
                    try {
                        file = Files.createTempFile("pocket-reserved-presets-", ".json");
                        Files.writeString(
                                file,
                                """
                        {"stone":"minecraft:emerald_ore","logs":"minecraft:stone",
                        "immovable":"minecraft:stone","search_test":"minecraft:stone",
                        "safe_preset":"minecraft:diamond_ore"}
                        """);
                        var legacy =
                                new ScanPresetStore(
                                        file,
                                        message -> {
                                            throw new AssertionError(message);
                                        });
                        legacy.load();
                        var argument =
                                new ScanTargetArgument(
                                        new BlockListArgument(client.level.registryAccess()),
                                        legacy);
                        var raw = argument.parse(new StringReader("stone"));
                        check(
                                raw.preset() == null
                                        && raw.blocks().values().equals(Set.of(Blocks.STONE)),
                                "A legacy preset must not override the existing stone block argument");
                        check(
                                "safe_preset"
                                        .equals(
                                                argument.parse(new StringReader("safe_preset"))
                                                        .preset()),
                                "Unreserved preset names must remain runnable");
                        var suggestions =
                                argument.listSuggestions(null, new SuggestionsBuilder("", 0))
                                        .join()
                                        .getList();
                        for (String name :
                                new String[] {"stone", "logs", "immovable", "search_test"})
                            check(
                                    suggestions.stream()
                                            .noneMatch(
                                                    suggestion ->
                                                            suggestion.getText().equals(name)),
                                    "Conflicting legacy aliases must not be suggested: " + name);
                        check(
                                suggestions.stream()
                                        .anyMatch(
                                                suggestion ->
                                                        suggestion.getText().equals("safe_preset")),
                                "Valid preset names must still autocomplete");
                        check(
                                suggestions.stream()
                                        .anyMatch(
                                                suggestion ->
                                                        suggestion
                                                                .getText()
                                                                .equals("minecraft:stone")),
                                "Block suggestions must remain available");
                    } catch (IOException | CommandSyntaxException exception) {
                        throw new AssertionError(exception);
                    } finally {
                        if (file != null) {
                            try {
                                Files.deleteIfExists(file);
                            } catch (IOException exception) {
                                throw new UncheckedIOException(exception);
                            }
                        }
                    }
                });
    }

    private static void testCreation(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    if (PocketClient.scanPresets().presets().containsKey(NAME))
                        check(
                                PocketClient.scanPresets().delete(NAME),
                                "Prepare the UI creation fixture");
                });
        openManager(context);
        var manager = context.computeOnClient(client -> client.gui.screen());
        context.clickScreenButton("Create preset");
        context.waitForScreen(ScanPresetEditorScreen.class);
        context.runOnClient(
                client -> {
                    check(
                            !saveButton(client.gui.screen()).active,
                            "An empty preset must not be saved");
                    topField(client.gui.screen(), "Preset name").setValue(NAME);
                });
        select(context, "minecraft:emerald_ore");
        context.clickScreenButton("Cancel");
        context.runOnClient(
                client -> {
                    check(client.gui.screen() == manager, "Cancel must return to the same manager");
                    check(
                            !PocketClient.scanPresets().presets().containsKey(NAME),
                            "Cancelled selections must never be persisted");
                });
        context.clickScreenButton("Create preset");
        select(context, "#pocket:search_test", "minecraft:ancient_debris");
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    for (String invalid :
                            new String[] {
                                "two words",
                                "leading ",
                                "list",
                                "bad/name",
                                "stone",
                                "diamond_ore",
                                "piston",
                                "complex-state",
                                "logs",
                                "diamond_ores",
                                "immovable",
                                "search_test",
                                "minecraft:stone",
                                "#minecraft:logs"
                            }) {
                        topField(screen, "Preset name").setValue(invalid);
                        check(
                                !saveButton(screen).active,
                                "Preset names must be valid single tokens: " + invalid);
                    }
                    topField(screen, "Preset name").setValue("two words");
                    checkLayout(screen);
                });
        context.getInput().resizeWindow(640, 480);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-scan-preset-name-error");
        context.runOnClient(client -> topField(client.gui.screen(), "Preset name").setValue(NAME));
        context.clickScreenButton("Selected");
        context.runOnClient(
                client -> {
                    var screen = (ScanPresetEditorScreen) client.gui.screen();
                    check(
                            screen.selectedSelectors()
                                    .equals(
                                            List.of(
                                                    "#pocket:search_test",
                                                    "minecraft:ancient_debris")),
                            "The picker must retain multiple block and tag selections while searching");
                    check(
                            GameTestSupport.controls(screen).size() == 2,
                            "Selected must show exactly the chosen entries");
                    check(saveButton(screen).active, "A valid selection must be ready to save");
                    checkLayout(screen);
                });
        context.takeScreenshot("pocket-preset-picker-selected-minimum");
        // The selected view removes entries directly; row focus also survives a toggle.
        clickButton(context, "minecraft:ancient_debris");
        context.runOnClient(
                client ->
                        check(
                                ((ScanPresetEditorScreen) client.gui.screen())
                                                .selectedSelectors()
                                                .size()
                                        == 1,
                                "Clicking a selected row must remove that selector"));
        context.clickScreenButton("All");
        choose(context, "minecraft:ancient_debris");
        context.getInput().pressKey(GLFW.GLFW_KEY_SPACE);
        context.runOnClient(
                client ->
                        check(
                                !((ScanPresetEditorScreen) client.gui.screen())
                                        .selectedSelectors()
                                        .contains("minecraft:ancient_debris"),
                                "Space must toggle the focused checkbox row after a mouse selection"));
        select(context, "#pocket:search_test", "minecraft:ancient_debris");
        context.clickScreenButton("Blocks");
        context.runOnClient(
                client ->
                        check(
                                GameTestSupport.controls(client.gui.screen()).stream()
                                        .allMatch(
                                                widget ->
                                                        !widget.getMessage()
                                                                .getString()
                                                                .startsWith("#")),
                                "Blocks must hide tags"));
        context.clickScreenButton("Tags");
        context.runOnClient(
                client -> {
                    check(
                            GameTestSupport.controls(client.gui.screen()).stream()
                                    .allMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .startsWith("#")),
                            "Tags must hide individual blocks");
                    topField(client.gui.screen(), "Search blocks and tags").setValue("ore");
                });
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-preset-picker-tags");
        context.clickScreenButton("Selected");
        context.runOnClient(
                client -> topField(client.gui.screen(), "Search blocks and tags").setValue(""));
        context.takeScreenshot("pocket-scan-preset-editor");
        fullscreenShots(context, "pocket-scan-preset-editor");
        context.clickScreenButton("Save preset");
        context.waitForScreen(ScanPresetsScreen.class);
        context.clickScreenButton("Create preset");
        select(context, "minecraft:stone");
        context.runOnClient(
                client -> {
                    topField(client.gui.screen(), "Preset name").setValue(NAME);
                    check(
                            !saveButton(client.gui.screen()).active,
                            "Creation must not overwrite an existing preset");
                });
        context.clickScreenButton("Cancel");
        context.runOnClient(client -> client.gui.setScreen(null));
    }

    private static void testPresetSuggestions(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var argument =
                            new ScanTargetArgument(
                                    new BlockListArgument(client.level.registryAccess()),
                                    PocketClient.scanPresets());
                    var completions =
                            argument.listSuggestions(null, new SuggestionsBuilder("gametest_", 0))
                                    .join();
                    check(
                            completions.getList().stream()
                                    .anyMatch(suggestion -> suggestion.getText().equals(NAME)),
                            "Preset names created in the UI must autocomplete immediately");
                });
    }

    private static void testScreen(ClientGameTestContext context) {
        openManager(context);
        context.runOnClient(
                client -> {
                    search(client.gui.screen()).setValue(NAME);
                    check(
                            GameTestSupport.controls(client.gui.screen()).stream()
                                    .noneMatch(
                                            widget ->
                                                    Set.of("Scan", "Area…")
                                                            .contains(
                                                                    widget.getMessage()
                                                                            .getString())),
                            "The preset menu must only manage presets, without scan or area actions");
                });
        clickButton(context, "Edit");
        context.waitForScreen(ScanPresetEditorScreen.class);
        context.runOnClient(
                client -> {
                    var screen = (ScanPresetEditorScreen) client.gui.screen();
                    check(
                            topField(screen, "Preset name").getValue().equals(NAME)
                                    && screen.selectedSelectors()
                                            .equals(
                                                    List.of(
                                                            "#pocket:search_test",
                                                            "minecraft:ancient_debris")),
                            "Editing must preselect the saved block and tag rows");
                });
        select(context);
        context.runOnClient(
                client ->
                        check(
                                !saveButton(client.gui.screen()).active,
                                "Removing every selector must disable Save"));
        select(context, "minecraft:emerald_ore");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.scanPresets()
                                        .presets()
                                        .get(NAME)
                                        .equals("#pocket:search_test,minecraft:ancient_debris"),
                                "Escape must discard edits and keep the saved expression"));
        clickButton(context, "Edit");
        context.runOnClient(
                client -> {
                    for (String reserved : new String[] {"stone", "logs", "immovable", "list"}) {
                        topField(client.gui.screen(), "Preset name").setValue(reserved);
                        check(
                                !saveButton(client.gui.screen()).active,
                                "Renaming must reject reserved names: " + reserved);
                    }
                    topField(client.gui.screen(), "Preset name").setValue(NAME + "-renamed");
                });
        context.clickScreenButton("Save preset");
        context.runOnClient(
                client ->
                        check(
                                !PocketClient.scanPresets().presets().containsKey(NAME)
                                        && PocketClient.scanPresets()
                                                .presets()
                                                .containsKey(NAME + "-renamed"),
                                "Renaming must move the preset without leaving an old entry"));
        command(context, "pocket scan " + NAME + "-renamed 0 8 0 3 8 0");
        done(context);
        clickButton(context, "Edit");
        context.runOnClient(client -> topField(client.gui.screen(), "Preset name").setValue(NAME));
        context.clickScreenButton("Save preset");
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-scan-presets");
        fullscreenShots(context, "pocket-scan-presets");
        context.getInput().resizeWindow(640, 480);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("pocket-scan-presets-minimum");
        clickButton(context, "Delete");
        context.runOnClient(
                client ->
                        check(
                                !PocketClient.scanPresets().presets().containsKey(NAME),
                                "Deleting a preset must update the saved list"));
        context.clickScreenButton("Undo delete");
        context.runOnClient(
                client -> {
                    check(
                            PocketClient.scanPresets().presets().containsKey(NAME),
                            "Undo must restore the deleted selection");
                    client.gui.setScreen(null);
                });
        GameTestSupport.deleteScans(context);
        command(context, "pocket scan " + NAME + " 0 8 0 3 8 0");
        done(context);
        context.runOnClient(
                client ->
                        check(
                                PocketClient.scans().markedCount() == 2,
                                "Presets must remain runnable through the command"));
        context.getInput().resizeWindow(1280, 720);
    }

    private static void writePack(TestSingleplayerContext game, String member) {
        try {
            Path pack =
                    game.getWorldSave().getSaveDirectory().resolve("datapacks/pocket_scan_search");
            Path tags = pack.resolve("data/pocket/tags/block");
            Files.createDirectories(tags);
            var version = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
            Files.writeString(
                    pack.resolve("pack.mcmeta"),
                    """
                    {"pack":{"description":"Scan tag tests","min_format":[%d,%d],"max_format":[%d,%d]}}
                    """
                            .formatted(
                                    version.major(),
                                    version.minor(),
                                    version.major(),
                                    version.minor()));
            Files.writeString(
                    tags.resolve("search_test.json"),
                    "{\"values\":[\"minecraft:" + member + "\"]}");
            Files.writeString(tags.resolve("empty.json"), "{\"values\":[]}");
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static void waitForTag(ClientGameTestContext context, Block block) {
        context.waitFor(
                client ->
                        client.level
                                .registryAccess()
                                .lookupOrThrow(Registries.BLOCK)
                                .get(CUSTOM)
                                .map(
                                        holders ->
                                                holders.size() == 1
                                                        && holders.get(0).value() == block)
                                .orElse(false),
                600);
    }

    private static void command(ClientGameTestContext context, String command) {
        context.runOnClient(client -> client.player.connection.sendCommand(command));
    }

    private static void done(ClientGameTestContext context) {
        context.waitFor(client -> !PocketClient.scans().busy(), 300);
    }
}
