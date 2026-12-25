package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import org.lwjgl.glfw.GLFW;

/** Builds, previews and runs commands through the real editor screens and chat shortcut. */
@SuppressWarnings("UnstableApiUsage")
public final class CommandEditorGameTest implements FabricClientGameTest {
    private static final String SWORD =
            "minecraft:diamond_sword[minecraft:enchantments={\"minecraft:sharpness\":5},minecraft:custom_name=\"Excalibur\"]";

    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game =
                context.worldBuilder()
                        .adjustSettings(state -> state.setAllowCommands(true))
                        .create()) {
            game.getConnection().waitForChunksDownload();
            game.getServer().runCommand("gamemode creative @a");
            prepareGround(game);
            game.getServer().runCommand("time set midnight");
            game.getServer()
                    .runCommand(
                            "summon zombie 3 5 0 {NoAI:1b,Invulnerable:1b,PersistenceRequired:1b}");
            game.getServer()
                    .runCommand(
                            "summon zombie 6 5 0 {NoAI:1b,Invulnerable:1b,PersistenceRequired:1b}");
            game.getServer().runCommand("summon pig 2 5 2 {NoAI:1b,Invulnerable:1b}");
            game.getConnection().waitForClientboundPackets();
            context.waitFor(client -> zombies(client) == 2, 200);

            editPartsInARow(context);
            typeWithCompletion(context);
            slowCompletionsDoNotGoStale(context);
            buildGiveCommand(context);
            runAndCheckInventory(context, game);
            entityTargets(context);
            positionsAndBlocks(context);
            standingOnWholeCoordinates(context, game);
            chatShortcutAndSuggestions(context);
            chatHistoryStaysInChat(context);
            limitsAndErrors(context, game);
            waitUntilUnpaused(context);
        }
    }

    /**
     * The chat's editor button appears once a command is recalled. It must never take the keyboard:
     * Up keeps walking the history, typing edits the text and Enter sends it.
     */
    private static void chatHistoryStaysInChat(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var chat = client.gui.hud.getChat();
                    chat.addRecentChat("/time set 1000");
                    chat.addRecentChat("/time set 2000");
                    client.gui.setScreen(new ChatScreen("", false));
                });
        context.waitTick();
        context.getInput().pressKey(GLFW.GLFW_KEY_UP);
        context.waitTicks(2);
        context.getInput().pressKey(GLFW.GLFW_KEY_UP);
        context.waitTick();
        context.getInput().typeChars("0");
        context.waitTick();
        context.runOnClient(
                client -> {
                    var focused = client.gui.screen().getFocused();
                    check(
                            focused instanceof EditBox input
                                    && input.getValue().equals("/time set 10000"),
                            "Up must keep walking chat history and typing must edit it, but focus is on "
                                    + focused);
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() == null,
                                "Enter must send the command, not open the editor: "
                                        + client.gui.screen()));
    }

    private static long zombies(Minecraft client) {
        if (client.level == null) return 0;
        long count = 0;
        for (var entity : client.level.entitiesForRendering())
            if (entity.getType() == EntityTypes.ZOMBIE) count++;
        return count;
    }

    private static <T> T screen(Minecraft client, Class<T> type) {
        check(
                type.isInstance(client.gui.screen()),
                "Expected " + type.getSimpleName() + " but was " + client.gui.screen());
        return type.cast(client.gui.screen());
    }

    private static void buildGiveCommand(ClientGameTestContext context) {
        context.runOnClient(client -> CommandEditorScreen.open(client, null, ""));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var editor = screen(client, CommandEditorScreen.class);
                    checkLayout(editor);
                    check(editor.command().isEmpty(), "A fresh editor starts empty");
                    check(!editor.canRun(), "An empty command cannot run");
                });
        context.takeScreenshot("command-editor-start");
        clickButton(context, "Choose a command…");
        context.waitForScreen(CommandValuePickerScreen.class);
        context.runOnClient(client -> search(client.gui.screen()).setValue("give"));
        clickButton(context, "give");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var editor = screen(client, CommandEditorScreen.class);
                    check(editor.command().equals("give"), "Popular commands start the command");
                    check(!editor.canRun(), "give alone is incomplete");
                    check(editor.problem() == null, "An incomplete command is not an error");
                });

        // The next part is an empty row: its Edit button opens the targets editor.
        clickButton(context, "Edit…");
        context.waitForScreen(SelectorEditorScreen.class);
        context.waitFor(
                client ->
                        client.gui.screen() instanceof SelectorEditorScreen selector
                                && selector.matches() != null,
                100);
        context.runOnClient(
                client -> {
                    var selector = screen(client, SelectorEditorScreen.class);
                    checkLayout(selector);
                    check(
                            selector.text().equals("@p"),
                            "New targets start with the nearest player");
                    check(
                            selector.matches().exact() && selector.matches().total() == 1,
                            "Singleplayer previews are exact: @p finds the player");
                    check(
                            controls(selector).stream()
                                    .noneMatch(
                                            widget ->
                                                    widget.getMessage()
                                                            .getString()
                                                            .equals("Entity type")),
                            "give only takes players, so entity targets are not offered");
                });
        clickButton(context, "All");
        context.runOnClient(
                client -> {
                    var selector = screen(client, SelectorEditorScreen.class);
                    check(selector.text().equals("@a"), "Target buttons change the selector type");
                    check(selector.canUse(), "@a is accepted by give");
                });
        context.clickScreenButton("Use targets");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .equals("give @a"),
                                "The selector returns into the command"));

        // The item opens the same editor as Give & summon, in picker form.
        clickButton(context, "Edit…", 1);
        context.waitForScreen(GiveSummonScreen.class);
        context.runOnClient(client -> search(client.gui.screen()).setValue("diamond sword"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    var items = screen(client, GiveSummonScreen.class);
                    check(
                            items.selected() != null
                                    && items.selected().id().equals("minecraft:diamond_sword"),
                            "Enter picks the best match");
                    field(items, "Name").setValue("Excalibur");
                });
        if (!hasField(context, "Sharpness")) clickButton(context, "Enchantments");
        context.runOnClient(
                client -> {
                    var items = screen(client, GiveSummonScreen.class);
                    field(items, "Sharpness").setValue("5");
                    checkLayout(items);
                    ItemStack preview = items.result();
                    var sharpness =
                            client.level
                                    .registryAccess()
                                    .lookupOrThrow(Registries.ENCHANTMENT)
                                    .getOrThrow(Enchantments.SHARPNESS);
                    check(
                            preview.is(Items.DIAMOND_SWORD)
                                    && preview.getHoverName().getString().equals("Excalibur")
                                    && preview.getEnchantments().getLevel(sharpness) == 5,
                            "The preview is the exact stack the command creates");
                });
        context.takeScreenshot("command-editor-item");
        fullscreenShots(context, "command-editor-item");
        context.clickScreenButton("Use item");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var editor = screen(client, CommandEditorScreen.class);
                    String command = editor.command();
                    check(
                            command.startsWith("give @a ")
                                    && command.contains("diamond_sword")
                                    && command.contains("sharpness")
                                    && command.contains("Excalibur"),
                            "The item returns into the command: " + command);
                    // Typing in the empty count row adds it.
                    var count = wrapped(editor, "count");
                    count.type("2");
                    check(
                            editor.command().equals(command + " 2"),
                            "Typing in the next row appends the part: " + editor.command());
                    check(
                            editor.partNames().equals(List.of("give", "targets", "item", "count")),
                            "Every argument has a row");
                    check(editor.canRun(), "The finished command can run");
                    check(editor.fitsChat(), "Short commands fit in chat");
                });
        context.takeScreenshot("command-editor-give");
        fullscreenShots(context, "command-editor-give");
    }

    private static boolean hasField(ClientGameTestContext context, String label) {
        return context.computeOnClient(
                client ->
                        controls(client.gui.screen()).stream()
                                .anyMatch(
                                        widget ->
                                                widget instanceof EditBox
                                                        && widget.getMessage()
                                                                .getString()
                                                                .equals(label)));
    }

    static WrappedTextField wrapped(Screen screen, String label) {
        List<AbstractWidget> all = new ArrayList<>(controls(screen));
        screen.children().stream()
                .filter(AbstractWidget.class::isInstance)
                .map(AbstractWidget.class::cast)
                .forEach(all::add);
        return all.stream()
                .filter(WrappedTextField.class::isInstance)
                .map(WrappedTextField.class::cast)
                .filter(field -> field.getMessage().getString().equals(label))
                .findFirst()
                .orElseThrow();
    }

    /** Entity targets: kinds, a type filter, negation, and picking one entity from the matches. */
    private static void entityTargets(ClientGameTestContext context) {
        context.runOnClient(client -> CommandEditorScreen.open(client, null, "kill"));
        context.waitForScreen(CommandEditorScreen.class);
        clickButton(context, "Edit…");
        context.waitForScreen(SelectorEditorScreen.class);
        // Players come first; the second "All" is every entity.
        clickButton(context, "All", 1);
        context.runOnClient(
                client ->
                        check(
                                screen(client, SelectorEditorScreen.class).text().equals("@e"),
                                "Entity buttons change the selector type"));
        clickButton(context, "Any entity");
        context.waitForScreen(CommandValuePickerScreen.class);
        context.getInput().typeChars("zombie");
        context.waitTick();
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(SelectorEditorScreen.class);
        context.waitFor(
                client ->
                        client.gui.screen() instanceof SelectorEditorScreen selector
                                && selector.matches() != null
                                && selector.text().equals("@e[type=minecraft:zombie]")
                                && selector.matches().total() == 2,
                100);
        context.waitTicks(2);
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("command-editor-selector");
        fullscreenShots(context, "command-editor-selector");
        clickButton(context, "Not");
        context.runOnClient(
                client ->
                        check(
                                screen(client, SelectorEditorScreen.class)
                                        .text()
                                        .equals("@e[type=!minecraft:zombie]"),
                                "Not negates a filter"));
        clickButton(context, "Not");
        context.waitFor(
                client ->
                        client.gui.screen() instanceof SelectorEditorScreen selector
                                && selector.matches() != null
                                && selector.matches().total() == 2,
                100);
        context.waitTicks(2);
        // The type filter shows "Zombie" too; the matches list comes after it.
        clickButton(context, "Zombie", 1);
        context.runOnClient(
                client -> {
                    var selector = screen(client, SelectorEditorScreen.class);
                    check(
                            selector.text().matches("[0-9a-f-]{36}"),
                            "Clicking a match targets exactly that entity: " + selector.text());
                    check(selector.canUse(), "A UUID is a valid target");
                });
        context.clickScreenButton("Use targets");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .matches("kill [0-9a-f-]{36}"),
                                "The chosen entity returns into the command"));
        context.setScreen(() -> null);
    }

    /** Positions fill from the player; blocks open the shared editor with their properties. */
    private static void positionsAndBlocks(ClientGameTestContext context) {
        context.runOnClient(
                client -> CommandEditorScreen.open(client, null, "setblock ~1 ~ ~ stone"));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                field(client.gui.screen(), "pos X").getValue().equals("~1"),
                                "Positions are split into X, Y and Z"));
        clickButton(context, "Fill");
        context.waitForScreen(CategoryDropdownScreen.class);
        clickButton(context, "Absolute coordinates");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var player = client.player.blockPosition();
                    String expected =
                            "setblock "
                                    + (player.getX() + 1)
                                    + " "
                                    + player.getY()
                                    + " "
                                    + player.getZ()
                                    + " stone";
                    check(
                            screen(client, CommandEditorScreen.class).command().equals(expected),
                            "Absolute uses the player's block: "
                                    + screen(client, CommandEditorScreen.class).command());
                });
        clickButton(context, "Edit…");
        context.waitForScreen(GiveSummonScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, GiveSummonScreen.class).selected() != null
                                        && screen(client, GiveSummonScreen.class)
                                                .selected()
                                                .id()
                                                .equals("minecraft:stone"),
                                "The block editor opens on the block in the command"));
        context.runOnClient(client -> search(client.gui.screen()).setValue("oak stairs"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTicks(2);
        clickButton(context, "top");
        context.runOnClient(
                client -> {
                    var blocks = screen(client, GiveSummonScreen.class);
                    checkLayout(blocks);
                    check(
                            blocks.command().equals("oak_stairs[half=top]"),
                            "Properties build the block state: " + blocks.command());
                });
        context.takeScreenshot("command-editor-block");
        fullscreenShots(context, "command-editor-block");
        context.clickScreenButton("Use block");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .endsWith(" oak_stairs[half=top]"),
                                "The block returns into the command"));
        context.setScreen(() -> null);
    }

    /**
     * Minecraft reads a whole x or z without a decimal point as the block center, so "Where I
     * stand" must keep the point on whole coordinates.
     */
    private static void standingOnWholeCoordinates(
            ClientGameTestContext context, TestSingleplayerContext game) {
        game.getServer().runCommand("tp @a 1.0 5 2.0");
        game.getConnection().waitForClientboundPackets();
        context.waitFor(client -> client.player.getX() == 1 && client.player.getZ() == 2, 100);
        context.runOnClient(client -> CommandEditorScreen.open(client, null, "summon pig ~ ~ ~"));
        context.waitForScreen(CommandEditorScreen.class);
        clickButton(context, "Fill");
        context.waitForScreen(CategoryDropdownScreen.class);
        clickButton(context, "Where I stand");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    String command = screen(client, CommandEditorScreen.class).command();
                    check(
                            command.equals("summon pig 1.0 5 2.0"),
                            "Where I stand is the exact point, not the block center: " + command);
                });
        context.setScreen(() -> null);
        prepareGround(game);
    }

    private static void typeWithCompletion(ClientGameTestContext context) {
        context.runOnClient(client -> CommandEditorScreen.open(client, null, ""));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var field = wrapped(client.gui.screen(), "Command");
                    field.type("");
                    client.gui.screen().setFocused(field);
                });
        context.getInput().typeChars("effec");
        context.waitTicks(2);
        context.getInput().pressKey(GLFW.GLFW_KEY_TAB);
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .startsWith("effect"),
                                "Tab accepts the completion: "
                                        + screen(client, CommandEditorScreen.class).command()));
        context.takeScreenshot("command-editor-typed");
        context.runOnClient(
                client -> {
                    var field = wrapped(client.gui.screen(), "Command");
                    field.type("/give @s stone");
                    var editor = screen(client, CommandEditorScreen.class);
                    check(
                            editor.command().equals("give @s stone")
                                    && field.value().equals("give @s stone")
                                    && field.cursor() == field.value().length()
                                    && editor.canRun(),
                            "A pasted leading slash must not break the command: "
                                    + editor.command());
                });
        // Leave nothing to resume, so later checks start from an empty editor.
        context.runOnClient(client -> wrapped(client.gui.screen(), "Command").type(""));
        context.setScreen(() -> null);
    }

    /** Suggestions for the text before an edit must never be offered for the text after it. */
    private static void slowCompletionsDoNotGoStale(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    List<CompletableFuture<Suggestions>> replies = new ArrayList<>();
                    var field =
                            new WrappedTextField(client.font, Component.literal("Slow"))
                                    .completer(
                                            (text, at) -> {
                                                var reply = new CompletableFuture<Suggestions>();
                                                replies.add(reply);
                                                return reply;
                                            });
                    field.setFocused(true);
                    field.type("get a");
                    replies.getFirst()
                            .complete(new SuggestionsBuilder("get a", 4).suggest("apple").build());
                    check(field.popupVisible(), "An answer for the current text is offered");
                    field.type("get ab");
                    check(!field.popupVisible(), "An answer for earlier text must not be offered");
                    replies.getLast()
                            .complete(new SuggestionsBuilder("get ab", 4).suggest("abc").build());
                    check(field.popupVisible(), "The new answer is offered once it arrives");
                    field.setFocused(false);
                });
    }

    /**
     * Rows wait to rebuild while a part is typed in, so a part edited after another one changed
     * length must still replace its own text.
     */
    private static void editPartsInARow(ClientGameTestContext context) {
        context.runOnClient(
                client -> CommandEditorScreen.open(client, null, "effect give @s speed 30 1"));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    wrapped(screen, "seconds").type("300");
                    wrapped(screen, "amplifier").type("2");
                    String command = screen(client, CommandEditorScreen.class).command();
                    check(
                            command.equals("effect give @s speed 300 2"),
                            "Each part replaces its own text: " + command);
                });
        context.setScreen(() -> null);
    }

    private static void runAndCheckInventory(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.clickScreenButton("Run");
        context.waitFor(client -> client.gui.screen() == null, 100);
        game.getServer()
                .waitFor(
                        server -> {
                            var player = server.getPlayerList().getPlayers().getFirst();
                            int swords = 0;
                            for (ItemStack stack : player.getInventory())
                                if (stack.is(Items.DIAMOND_SWORD)
                                        && stack.getHoverName().getString().equals("Excalibur"))
                                    swords += stack.getCount();
                            return swords == 2;
                        },
                        100);
    }

    private static void chatShortcutAndSuggestions(ClientGameTestContext context) {
        context.setScreen(() -> new ChatScreen("/summon pig", false));
        context.waitForScreen(ChatScreen.class);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen().children().stream()
                                        .anyMatch(
                                                child ->
                                                        child instanceof Button button
                                                                && button.visible
                                                                && button.getMessage()
                                                                        .getString()
                                                                        .equals("Command editor")),
                                "Typing a command in chat offers the editor"));
        context.clickScreenButton("Command editor");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var editor = screen(client, CommandEditorScreen.class);
                    check(
                            editor.command().equals("summon pig"),
                            "The shortcut opens the chat command");
                    check(
                            editor.partNames().equals(List.of("summon", "entity")),
                            "summon has an entity row");
                });
        clickButton(context, "Choose…");
        context.waitForScreen(EntryPickerScreen.class);
        context.runOnClient(
                client -> {
                    var picker = screen(client, EntryPickerScreen.class);
                    var zombie =
                            picker.shown().stream()
                                    .filter(entry -> entry.id().equals("minecraft:zombie"))
                                    .findFirst()
                                    .orElseThrow(
                                            () -> new AssertionError("Entity grid lists zombies"));
                    check(
                            zombie.icon().is(Items.ZOMBIE_SPAWN_EGG),
                            "Entity types use spawn egg icons");
                    check(
                            zombie.name().getString().equals("Zombie"),
                            "Entity types use their names");
                });
        context.takeScreenshot("command-editor-entity-picker");
        fullscreenShots(context, "command-editor-entity-picker");
        context.getInput().typeChars("zombie");
        context.waitTick();
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .equals("summon zombie"),
                                "Picking from the grid replaces the entity"));

        context.clickScreenButton("Cancel");
        context.waitForScreen(ChatScreen.class);
        context.runOnClient(
                client -> {
                    EditBox input = search(client.gui.screen());
                    check(
                            input.getValue().equals("/summon pig"),
                            "Cancel returns to chat unchanged");
                });
        // Test input sends no modifiers, so fire the screen key event the way Fabric does.
        context.runOnClient(
                client -> {
                    var chat = client.gui.screen();
                    boolean allowed =
                            ScreenKeyboardEvents.allowKeyPress(chat)
                                    .invoker()
                                    .allowKeyPress(
                                            chat,
                                            new KeyEvent(
                                                    GLFW.GLFW_KEY_E,
                                                    0,
                                                    InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER));
                    check(!allowed, "The editor shortcut is consumed by chat");
                });
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .equals("summon pig"),
                                "The shortcut opens the chat command"));
        context.clickScreenButton("Cancel");
        context.waitForScreen(ChatScreen.class);
        context.setScreen(() -> null);
    }

    private static void limitsAndErrors(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(
                client -> CommandEditorScreen.open(client, null, "say " + "a".repeat(300)));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class).problem() != null,
                                "Vanilla's 256-character message limit is reported"));
        String longCommand = "summon pig ~ ~ ~ {Tags:[\"" + "a".repeat(300) + "\"]}";
        context.runOnClient(client -> CommandEditorScreen.open(client, null, longCommand));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var field = wrapped(client.gui.screen(), "Command");
                    check(
                            field.preferredHeight(field.getWidth()) > 3 * WrappedTextField.LINE,
                            "Long commands wrap onto several lines instead of scrolling");
                });
        context.takeScreenshot("command-editor-long");
        fullscreenShots(context, "command-editor-long");
        context.runOnClient(
                client -> {
                    var editor = screen(client, CommandEditorScreen.class);
                    check(editor.canRun(), "Commands longer than chat can still run");
                    check(!editor.fitsChat(), "Commands longer than chat cannot go to chat");
                });
        context.clickScreenButton("Run");
        game.getServer()
                .waitFor(
                        server -> {
                            for (var entity : server.overworld().getAllEntities())
                                if (entity.entityTags().contains("a".repeat(300))) return true;
                            return false;
                        },
                        100);

        context.runOnClient(
                client -> CommandEditorScreen.open(client, null, "summon pig ~ ~ ~ {NoAI:1b}"));
        context.waitForScreen(CommandEditorScreen.class);
        clickButton(context, "Edit…");
        context.waitForScreen(CommandTextScreen.class);
        context.clickScreenButton("Use value");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client ->
                        check(
                                screen(client, CommandEditorScreen.class)
                                        .command()
                                        .equals("summon pig ~ ~ ~ {NoAI:1b}"),
                                "Formatted NBT returns as one compact line"));
        context.runOnClient(client -> CommandEditorScreen.open(client, null, "say [Server]"));
        context.waitForScreen(CommandEditorScreen.class);
        clickButton(context, "Edit…");
        context.waitForScreen(CommandTextScreen.class);
        context.clickScreenButton("Use value");
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    String command = screen(client, CommandEditorScreen.class).command();
                    check(
                            command.equals("say [Server]"),
                            "Messages that look like NBT return as typed: " + command);
                });
        context.runOnClient(
                client -> CommandEditorScreen.open(client, null, "give @a diamond_sword[bad"));
        context.waitForScreen(CommandEditorScreen.class);
        context.runOnClient(
                client -> {
                    var editor = screen(client, CommandEditorScreen.class);
                    check(editor.problem() != null, "Syntax errors are reported");
                    check(!editor.canRun(), "Invalid commands cannot run");
                    check(
                            editor.partNames().equals(List.of("give", "targets")),
                            "Recognized parts remain editable");
                    checkLayout(editor);
                });
        context.takeScreenshot("command-editor-error");
        context.getInput().resizeWindow(640, 480);
        context.waitTick();
        context.runOnClient(client -> checkLayout(client.gui.screen()));
        context.takeScreenshot("command-editor-compact");
        context.getInput().resizeWindow(1280, 720);
        context.setScreen(() -> null);
    }
}
