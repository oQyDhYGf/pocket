package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.*;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.command.CommandCoordinates;
import io.github.oqydhygf.pocket.client.command.EntityDataFields;
import io.github.oqydhygf.pocket.client.command.OptionalData;
import io.github.oqydhygf.pocket.client.gametest.GameTestSupport;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.Unit;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/** Gives and summons through the inventory-style menu, and converts command block coordinates. */
@SuppressWarnings("UnstableApiUsage")
public final class GiveSummonGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (TestSingleplayerContext game =
                context.worldBuilder()
                        .adjustSettings(state -> state.setAllowCommands(true))
                        .create()) {
            game.getConnection().waitForChunksDownload();
            game.getServer().runCommand("gamemode creative @a");
            prepareGround(game);
            game.getServer().runCommand("time set noon");
            game.getConnection().waitForClientboundPackets();
            entityIcons(context);
            giveItem(context, game);
            itemFormReadsTheItem(context);
            countFollowsStackSize(context);
            optionalData(context);
            giveBlock(context, game);
            summonEntities(context, game);
            summonOwnedArrow(context, game);
            commandBlockCoordinates(context, game);
        }
    }

    /** Every summonable entity has a recognizable item as its icon, not a placeholder. */
    private static void entityIcons(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var placeholders =
                            GiveSummonCatalog.mobs(client).getFirst().entries().stream()
                                    .filter(
                                            entry ->
                                                    entry.icon().is(Items.STRUCTURE_VOID)
                                                            || entry.icon().is(Items.NAME_TAG))
                                    .map(GiveSummonCatalog.Entry::id)
                                    // Invisible helpers have nothing to show but the void.
                                    .filter(
                                            id ->
                                                    !id.equals("minecraft:marker")
                                                            && !id.equals("minecraft:interaction"))
                                    .toList();
                    check(placeholders.isEmpty(), "Entities without a real icon: " + placeholders);
                });
    }

    private static GiveSummonScreen menu(Minecraft client) {
        check(
                client.gui.screen() instanceof GiveSummonScreen,
                "Expected the give & summon menu but was " + client.gui.screen());
        return (GiveSummonScreen) client.gui.screen();
    }

    /** Sections stay open or closed across entries, so only open one that is closed. */
    private static void openSection(ClientGameTestContext context, String title, String probe) {
        boolean open =
                context.computeOnClient(
                        client ->
                                controls(client.gui.screen()).stream()
                                        .anyMatch(
                                                widget ->
                                                        widget.getMessage()
                                                                .getString()
                                                                .startsWith(probe)));
        if (!open) clickButton(context, title);
    }

    private static void searchAndPick(ClientGameTestContext context, String query, String id) {
        context.runOnClient(
                client -> {
                    var screen = menu(client);
                    screen.setFocused(search(screen));
                    search(screen).setValue(query);
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitTick();
        context.runOnClient(
                client ->
                        check(
                                menu(client).selected() != null
                                        && menu(client).selected().id().equals(id),
                                "Enter in the search must select the first match: " + id));
    }

    private static void giveItem(ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(client -> GiveSummonScreen.open(client, null, false));
        context.waitForScreen(GiveSummonScreen.class);
        context.runOnClient(
                client -> {
                    var screen = menu(client);
                    checkLayout(screen);
                    check(!screen.mobsShown(), "/pocket give opens the item side");
                });
        context.takeScreenshot("give-summon-items");
        searchAndPick(context, "diamond sword", "minecraft:diamond_sword");
        // Sections other than Basics start collapsed; open the two this test uses.
        openSection(context, "Durability", "Unbreakable");
        openSection(context, "Enchantments", "Best");
        clickButton(context, "Unbreakable");
        clickButton(context, "Best");
        context.runOnClient(
                client -> {
                    field(client.gui.screen(), "Count").setValue("2");
                    // Levels are set one by one; lower Sharpness to 3.
                    field(client.gui.screen(), "Sharpness").setValue("3");
                });
        context.runOnClient(
                client -> {
                    var screen = menu(client);
                    String command = screen.command();
                    check(
                            command.startsWith("give @s diamond_sword[")
                                    && command.contains("unbreakable={}")
                                    && command.contains("\"sharpness\":3")
                                    && command.contains("mending")
                                    && !command.contains("smite")
                                    && command.endsWith(" 2"),
                            "Toggles must build the give command: " + command);
                    check(screen.canRun(), "A complete give command can run");
                    check(
                            screen.result().has(DataComponents.UNBREAKABLE),
                            "The preview shows the exact item");
                });
        context.takeScreenshot("give-summon-item-options");
        fullscreenShots(context, "give-summon-item-options");
        context.clickScreenButton("Give");
        game.getServer()
                .waitFor(
                        server -> {
                            var player = server.getPlayerList().getPlayers().getFirst();
                            int swords = 0;
                            for (ItemStack stack : player.getInventory())
                                if (stack.is(Items.DIAMOND_SWORD)
                                        && stack.has(DataComponents.UNBREAKABLE)
                                        && stack.getEnchantments().keySet().stream()
                                                .anyMatch(e -> e.is(Enchantments.SHARPNESS)))
                                    swords += stack.getCount();
                            return swords == 2;
                        },
                        100);
        context.runOnClient(
                client ->
                        check(
                                client.gui.screen() instanceof GiveSummonScreen,
                                "Giving keeps the menu open, like an inventory"));
        context.clickScreenButton("Reset");
        context.runOnClient(
                client ->
                        check(
                                menu(client).command().equals("give @s diamond_sword 2"),
                                "Reset clears the item's attributes: " + menu(client).command()));
        spawnEggAndIcon(context);
    }

    /**
     * A spawn egg can spawn another entity with its own attributes, and any item can look like
     * another.
     */
    private static void spawnEggAndIcon(ClientGameTestContext context) {
        searchAndPick(context, "zombie spawn egg", "minecraft:zombie_spawn_egg");
        clickButton(context, "Zombie");
        context.waitForScreen(EntryPickerScreen.class);
        context.getInput().typeChars("skeleton");
        context.waitTick();
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(GiveSummonScreen.class);
        clickButton(context, "Edit entity…");
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                menu(client).entityFormOpen(),
                                "Edit entity opens the spawned entity's form"));
        clickButton(context, "Glowing");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(
                            command.contains("entity_data")
                                    && command.contains("skeleton")
                                    && command.contains("Glowing"),
                            "The egg spawns the chosen entity with its attributes: " + command);
                });
        context.takeScreenshot("give-summon-spawn-egg");
        context.clickScreenButton("Back");
        context.waitTicks(2);
        context.runOnClient(
                client ->
                        check(
                                !menu(client).entityFormOpen(),
                                "Back returns to the egg's own attributes"));
        if (!context.computeOnClient(client -> hasControl(client.gui.screen(), "Zombie Spawn Egg")))
            clickButton(context, "Look");
        clickButton(context, "Zombie Spawn Egg");
        context.waitForScreen(EntryPickerScreen.class);
        context.getInput().typeChars("diamond");
        context.waitTick();
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(GiveSummonScreen.class);
        context.runOnClient(
                client ->
                        check(
                                menu(client).command().contains("item_model=\"diamond\""),
                                "Icon sets the item's model: " + menu(client).command()));
        context.clickScreenButton("Reset");
    }

    /** The item form shows what a command already gave its item, and keeps what it cannot show. */
    private static void itemFormReadsTheItem(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var registries = client.level.registryAccess();
                    var base = new ItemStack(Items.STONE);
                    base.set(DataComponents.GLIDER, Unit.INSTANCE);
                    base.set(DataComponents.CUSTOM_NAME, Component.literal("Rock"));
                    base.set(
                            DataComponents.LORE, new ItemLore(List.of(Component.literal("Heavy"))));
                    base.set(DataComponents.REPAIR_COST, 3);
                    var state = new ItemForm.State(base);
                    check(
                            state.glider
                                    && state.name.equals("Rock")
                                    && state.lore.equals(List.of("Heavy"))
                                    && state.repairCost == 3,
                            "The form must show the item's own components");
                    check(
                            ItemStack.isSameItemSameComponents(
                                    base, ItemForm.apply(base, state, registries)),
                            "An untouched form must leave the item as it was");
                    state.glider = false;
                    state.name = "";
                    state.lore.clear();
                    state.repairCost = 0;
                    check(
                            ItemStack.isSameItemSameComponents(
                                    new ItemStack(Items.STONE),
                                    ItemForm.apply(base, state, registries)),
                            "Components taken off in the form must leave the item");

                    var styled = Component.literal("Rock").withStyle(ChatFormatting.RED);
                    base = new ItemStack(Items.STONE);
                    base.set(DataComponents.CUSTOM_NAME, styled);
                    state = new ItemForm.State(base);
                    check(
                            state.name.isEmpty()
                                    && styled.equals(
                                            ItemForm.apply(base, state, registries)
                                                    .get(DataComponents.CUSTOM_NAME)),
                            "A styled name must stay, as the form cannot show it");

                    var elytra = new ItemStack(Items.ELYTRA);
                    state = new ItemForm.State(elytra);
                    check(
                            !state.glider
                                    && ItemStack.isSameItemSameComponents(
                                            elytra, ItemForm.apply(elytra, state, registries)),
                            "What an item has by itself must not be turned off");
                });
    }

    /** /give allows 100 stacks of the item as configured, so its stack size sets the limit. */
    private static void countFollowsStackSize(ClientGameTestContext context) {
        searchAndPick(context, "ender pearl", "minecraft:ender_pearl");
        openSection(context, "Behavior", "Stack size");
        context.runOnClient(
                client -> {
                    field(client.gui.screen(), "Stack size").setValue("64");
                    field(client.gui.screen(), "Count").setValue("3200");
                });
        context.runOnClient(
                client -> {
                    var screen = menu(client);
                    check(
                            screen.command().endsWith(" 3200") && screen.canRun(),
                            "A larger stack size allows more at once: " + screen.command());
                });
        context.runOnClient(client -> field(client.gui.screen(), "Stack size").setValue("1"));
        context.runOnClient(
                client ->
                        check(
                                !menu(client).canRun(),
                                "A smaller stack size allows fewer at once: "
                                        + menu(client).command()));
        context.runOnClient(client -> field(client.gui.screen(), "Count").setValue("1"));
        context.clickScreenButton("Reset");
    }

    private static void summonEntities(
            ClientGameTestContext context, TestSingleplayerContext game) {
        GameTestSupport.clickBelowTabs(context, "Entities");
        context.runOnClient(client -> check(menu(client).mobsShown(), "Entities tab is shown"));
        searchAndPick(context, "creeper", "minecraft:creeper");
        clickButton(context, "No AI");
        clickButton(context, "Charged");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(
                            command.startsWith("summon creeper ~ ~ ~ {")
                                    && command.contains("NoAI:1b")
                                    && command.contains("powered:1b"),
                            "Creeper data fields must build the summon NBT: " + command);
                });
        context.takeScreenshot("give-summon-entities");
        fullscreenShots(context, "give-summon-entities");
        context.clickScreenButton("Summon");
        game.getServer()
                .waitFor(
                        server ->
                                !server.overworld()
                                        .getEntitiesOfClass(
                                                Creeper.class,
                                                new AABB(-4, 0, -4, 4, 10, 4),
                                                creeper -> creeper.isPowered() && creeper.isNoAi())
                                        .isEmpty(),
                        100);
        context.runOnClient(
                client -> {
                    var registries = client.level.registryAccess();
                    var info = GiveSummonCatalog.info(client, EntityTypes.TEXT_DISPLAY);
                    var state = new EntityForm.State();
                    state.data.put("text", StringTag.valueOf("minecraft:hello"));
                    var tag = EntityForm.nbt(info, state, registries);
                    check(
                            tag.getStringOr("text", "").equals("minecraft:hello"),
                            "Typed text must stay as it is even where it looks like an ID: " + tag);
                    var named = new ItemStack(Items.STONE);
                    named.set(DataComponents.CUSTOM_NAME, Component.literal("minecraft:hello"));
                    state = new EntityForm.State();
                    state.equipment.put(EquipmentSlot.HEAD, named);
                    info = GiveSummonCatalog.info(client, EntityTypes.ZOMBIE);
                    String command = EntityForm.nbt(info, state, registries).toString();
                    check(
                            command.contains("\"minecraft:hello\"")
                                    && command.contains("id:\"stone\""),
                            "Names of worn items must stay as typed too: " + command);
                });
        searchAndPick(context, "pig", "minecraft:pig");
        clickButton(context, "Baby");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(
                            command.equals("summon pig ~ ~ ~ {Age:-24000}"),
                            "Each entity keeps its own attributes; animals use Age: " + command);
                });
        context.takeScreenshot("give-summon-baby-pig");
        context.clickScreenButton("Summon");
        game.getServer()
                .waitFor(
                        server ->
                                !server.overworld()
                                        .getEntitiesOfClass(
                                                Pig.class,
                                                new AABB(-4, 0, -4, 4, 10, 4),
                                                Pig::isBaby)
                                        .isEmpty(),
                        100);
        clickButton(context, "Baby");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(command.equals("summon pig"), "Plain summons stay short: " + command);
                });
        equipAndScaleZombie(context, game);
        spiderJockey(context, game);
        searchAndPick(context, "pig", "minecraft:pig");
        context.getInput().resizeWindow(640, 480);
        context.runOnClient(
                client -> {
                    var screen = menu(client);
                    checkLayout(screen);
                    check(
                            screen.selected().id().equals("minecraft:pig"),
                            "Resizing keeps the selection");
                });
        context.takeScreenshot("give-summon-compact");
        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(
                client -> {
                    check(menu(client).canRun(), "The menu still works after resizing");
                    client.gui.setScreen(null);
                });
    }

    /** Every example must load, so no field is offered under a wrong name or type. */
    private static void optionalData(ClientGameTestContext context) {
        context.runOnClient(
                client -> {
                    var registries = client.level.registryAccess();
                    var problems = new ArrayList<String>();
                    for (var entry : GiveSummonCatalog.mobs(client).getFirst().entries()) {
                        var info = GiveSummonCatalog.info(client, entry.type());
                        if (info.sample() == null) continue;
                        var fields =
                                new ArrayList<>(
                                        EntityDataFields.fields(
                                                info.saved(), OptionalData.of(info.sample())));
                        fields.addAll(
                                EntityDataFields.general(
                                        info.saved(), OptionalData.of(info.sample())));
                        for (var field : fields) {
                            var tag = info.saved().copy();
                            var value = example(field);
                            tag.put(field.key(), value);
                            var entity =
                                    entry.type()
                                            .create(
                                                    client.level,
                                                    new EntitySpawnRequest(
                                                            EntitySpawnReason.COMMAND, true));
                            var reporter = new ProblemReporter.Collector();
                            try {
                                entity.load(TagValueInput.create(reporter, registries, tag));
                            } catch (RuntimeException exception) {
                                problems.add(entry.id() + " " + field.key() + ": " + exception);
                            }
                            if (!reporter.isEmpty())
                                problems.add(
                                        entry.id()
                                                + " "
                                                + field.key()
                                                + ": "
                                                + reporter.getReport());
                        }
                    }
                    check(problems.isEmpty(), "Fields that do not load: " + problems);
                });
    }

    private static Tag example(EntityDataFields.Field field) {
        try {
            if (field.optional())
                switch (field.kind()) {
                    case ITEM -> {
                        return TagParser.parseCompoundFully("{id:\"stone\",count:1}");
                    }
                    case BLOCK -> {
                        return TagParser.parseCompoundFully("{Name:\"stone\"}");
                    }
                    case TEXT -> {
                        return StringTag.valueOf("minecraft:test");
                    }
                    default -> {}
                }
            return field.original();
        } catch (CommandSyntaxException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** A block item carries its state and block entity data, and places them. */
    private static void giveBlock(ClientGameTestContext context, TestSingleplayerContext game) {
        searchAndPick(context, "furnace", "minecraft:furnace");
        openSection(context, "Block state", "true");
        openSection(context, "Block entity", "Lit time remaining");
        openSection(context, "Behavior", "Can place on");
        clickButton(context, "true");
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    field(screen, "Lit time remaining").setValue("500");
                    field(screen, "Items").setValue("[{Slot:0b,id:\"minecraft:beef\",count:3}]");
                    field(screen, "Can place on").setValue("stone, #logs");
                    field(screen, "Other components").setValue("enchantable={value:5}");
                });
        context.takeScreenshot("give-summon-block");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(
                            command.contains("block_state={lit:\"true\"}")
                                    && command.contains("lit_time_remaining:500s")
                                    && command.contains("container=[")
                                    && !command.contains("Items:")
                                    && command.contains("can_place_on=")
                                    && command.contains("#minecraft:logs")
                                    && command.contains("enchantable={value:5}")
                                    && menu(client).canRun(),
                            "Block data must build the give command: " + command);
                    field(client.gui.screen(), "Can place on").setValue("no_such_block");
                    check(
                            !menu(client).command().contains("can_place_on"),
                            "Unknown blocks are left out: " + menu(client).command());
                    field(client.gui.screen(), "Can place on").setValue("");
                });
        String command = context.computeOnClient(client -> menu(client).command());
        game.getServer()
                .runOnServer(
                        server -> {
                            var player = server.getPlayerList().getPlayers().getFirst();
                            ItemStack stack;
                            try {
                                stack =
                                        new ItemParser(server.registryAccess())
                                                .parse(
                                                        new StringReader(
                                                                command.substring(
                                                                        "give @s ".length())))
                                                .createItemStack(1);
                            } catch (CommandSyntaxException exception) {
                                throw new IllegalStateException(exception);
                            }
                            var level = server.overworld();
                            var ground = new BlockPos(3, 20, 3);
                            level.setBlockAndUpdate(ground, Blocks.STONE.defaultBlockState());
                            var hit =
                                    new BlockHitResult(
                                            Vec3.atCenterOf(ground), Direction.UP, ground, false);
                            ((BlockItem) stack.getItem())
                                    .place(
                                            new BlockPlaceContext(
                                                    level,
                                                    player,
                                                    InteractionHand.MAIN_HAND,
                                                    stack,
                                                    hit));
                            var placed = level.getBlockEntity(ground.above());
                            check(
                                    placed instanceof FurnaceBlockEntity furnace
                                            && furnace.getItem(0).is(Items.BEEF)
                                            && furnace.getItem(0).getCount() == 3
                                            && furnace.saveCustomOnly(server.registryAccess())
                                                            .getShortOr(
                                                                    "lit_time_remaining", (short) 0)
                                                    > 0,
                                    "The placed furnace must hold its items and fuel time");
                            level.removeBlock(ground.above(), false);
                            level.removeBlock(ground, false);
                        });
        context.clickScreenButton("Reset");
    }

    /** A projectile gets an owner, a weapon and a starting speed. */
    private static void summonOwnedArrow(
            ClientGameTestContext context, TestSingleplayerContext game) {
        context.runOnClient(client -> GiveSummonScreen.open(client, null, true));
        context.waitForScreen(GiveSummonScreen.class);
        searchAndPick(context, "arrow", "minecraft:arrow");
        clickButton(context, "Me");
        context.runOnClient(
                client -> {
                    var screen = client.gui.screen();
                    field(screen, "Motion Y").setValue("0.5");
                    field(screen, "Damage").setValue("6");
                });
        context.takeScreenshot("give-summon-projectile");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(
                            command.contains("Owner:[I;")
                                    && command.contains("Motion:[0.0d,0.5d,0.0d]")
                                    && command.contains("damage:6.0d")
                                    && menu(client).canRun(),
                            "An arrow takes an owner and motion: " + command);
                    field(client.gui.screen(), "Owner").setValue("not a player");
                    check(
                            !menu(client).command().contains("Owner"),
                            "An unknown owner is left out: " + menu(client).command());
                    field(client.gui.screen(), "Owner")
                            .setValue(client.player.getGameProfile().name());
                    check(
                            menu(client).command().equals(command),
                            "A player's name stands for their UUID: " + menu(client).command());
                });
        context.clickScreenButton("Summon");
        game.getServer()
                .waitFor(
                        server ->
                                !server.overworld()
                                        .getEntitiesOfClass(
                                                Arrow.class,
                                                new AABB(-8, -10, -8, 8, 30, 8),
                                                arrow ->
                                                        arrow.getOwner()
                                                                == server.getPlayerList()
                                                                        .getPlayers()
                                                                        .getFirst())
                                        .isEmpty(),
                        100);
        context.runOnClient(client -> client.gui.setScreen(null));
    }

    private static void equipAndScaleZombie(
            ClientGameTestContext context, TestSingleplayerContext game) {
        searchAndPick(context, "zombie", "minecraft:zombie");
        clickButton(context, "Empty");
        context.waitForScreen(EntryPickerScreen.class);
        context.runOnClient(client -> search(client.gui.screen()).setValue("diamond sword"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.getInput().pressKey(GLFW.GLFW_KEY_DOWN);
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(GiveSummonScreen.class);
        context.runOnClient(
                client -> {
                    field(client.gui.screen(), "Scale").setValue("2");
                    String command = menu(client).command();
                    check(
                            command.contains("equipment:{mainhand:{")
                                    && command.contains("id:\"diamond_sword\"")
                                    && command.contains("id:\"scale\""),
                            "Equipment and attributes must reach the command: " + command);
                });
        context.takeScreenshot("give-summon-zombie-equipment");
        context.clickScreenButton("Summon");
        game.getServer()
                .waitFor(
                        server ->
                                !server.overworld()
                                        .getEntitiesOfClass(
                                                Zombie.class,
                                                new AABB(-4, 0, -4, 4, 10, 4),
                                                zombie ->
                                                        zombie.getMainHandItem()
                                                                        .is(Items.DIAMOND_SWORD)
                                                                && zombie.getScale() > 1.5F)
                                        .isEmpty(),
                        100);
    }

    /** A rider is added, edited in its own form, and summoned on top of its mount. */
    private static void spiderJockey(ClientGameTestContext context, TestSingleplayerContext game) {
        searchAndPick(context, "spider", "minecraft:spider");
        clickButton(context, "Add rider");
        context.waitForScreen(EntryPickerScreen.class);
        context.runOnClient(client -> search(client.gui.screen()).setValue("skeleton"));
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.getInput().pressKey(GLFW.GLFW_KEY_DOWN);
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        context.waitForScreen(GiveSummonScreen.class);
        clickButton(context, "Edit");
        context.runOnClient(
                client -> check(menu(client).riderDepth() == 1, "Edit opens the rider's own form"));
        clickButton(context, "Glowing");
        context.runOnClient(
                client -> {
                    String command = menu(client).command();
                    check(
                            command.startsWith("summon spider ~ ~ ~ {")
                                    && command.contains("Passengers:[{")
                                    && command.contains("id:\"skeleton\"")
                                    && command.contains("Glowing:1b"),
                            "Riders are written with their own attributes: " + command);
                });
        context.takeScreenshot("give-summon-rider");
        context.clickScreenButton("Back");
        context.runOnClient(
                client -> check(menu(client).riderDepth() == 0, "Back returns to the mount"));
        context.clickScreenButton("Summon");
        game.getServer()
                .waitFor(
                        server ->
                                !server.overworld()
                                        .getEntitiesOfClass(
                                                Spider.class,
                                                new AABB(-4, 0, -4, 4, 10, 4),
                                                spider ->
                                                        spider.getFirstPassenger() != null
                                                                && spider.getFirstPassenger()
                                                                        .hasGlowingTag())
                                        .isEmpty(),
                        100);
    }

    private static void commandBlockCoordinates(
            ClientGameTestContext context, TestSingleplayerContext game) {
        game.getServer().runCommand("setblock 2 5 2 minecraft:command_block");
        game.getConnection().waitForClientboundPackets();
        context.runOnClient(
                client -> {
                    var entity = client.level.getBlockEntity(new BlockPos(2, 5, 2));
                    check(entity instanceof CommandBlockEntity, "Command block placed");
                    client.gui.setScreen(new CommandBlockEditScreen((CommandBlockEntity) entity));
                });
        context.waitForScreen(CommandBlockEditScreen.class);
        context.runOnClient(
                client -> commandField(client).setValue("fill ~-1 ~ ~-1 ~1 ~2 ~1 minecraft:glass"));
        context.waitTick();
        context.waitTick();
        context.runOnClient(
                client -> {
                    var controls = client.gui.screen().children();
                    check(
                            controls.stream()
                                    .anyMatch(
                                            child ->
                                                    child
                                                                    instanceof
                                                                    net.minecraft.client.gui
                                                                                    .components
                                                                                    .Button
                                                                            button
                                                            && button.getMessage()
                                                                    .getString()
                                                                    .equals("Relative")
                                                            && button.visible),
                            "Relative commands show a Relative switch");
                    check(
                            controls.stream()
                                    .noneMatch(
                                            child ->
                                                    child
                                                                    instanceof
                                                                    net.minecraft.client.gui
                                                                                    .components
                                                                                    .Button
                                                                            button
                                                            && button.getMessage()
                                                                    .getString()
                                                                    .equals("Absolute")
                                                            && button.visible),
                            "The switch shows only the current style");
                });
        context.takeScreenshot("command-block-relative");
        context.clickScreenButton("Relative");
        context.runOnClient(
                client ->
                        check(
                                commandField(client)
                                        .getValue()
                                        .equals("fill 1 5 1 3 7 3 minecraft:glass"),
                                "Absolute must use the command block's position: "
                                        + commandField(client).getValue()));
        context.takeScreenshot("command-block-absolute");
        fullscreenShots(context, "command-block-absolute");
        context.clickScreenButton("Absolute");
        context.runOnClient(
                client -> {
                    check(
                            commandField(client)
                                    .getValue()
                                    .equals("fill ~-1 ~ ~-1 ~1 ~2 ~1 minecraft:glass"),
                            "Relative restores the offsets: " + commandField(client).getValue());
                    // A long command wraps and the box grows instead of scrolling sideways.
                    commandField(client)
                            .setValue(
                                    "summon minecraft:zombie ~ ~1 ~ {CustomName:\"A very long name\",PersistenceRequired:1b,Glowing:1b,Tags:[\"one\",\"two\",\"three\"],equipment:{head:{id:\"minecraft:diamond_helmet\",count:1}}}");
                });
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    var field = commandField(client);
                    check(field.getHeight() > 30, "The command box grows for long commands");
                    checkLayout(client.gui.screen());
                    var toggle =
                            client.gui.screen().children().stream()
                                    .filter(
                                            child ->
                                                    child
                                                                    instanceof
                                                                    net.minecraft.client.gui
                                                                                    .components
                                                                                    .Button
                                                                            button
                                                            && button.getMessage()
                                                                    .getString()
                                                                    .equals("Relative"))
                                    .map(Button.class::cast)
                                    .findFirst()
                                    .orElseThrow();
                    // Beside the box when the screen has room, else right above it.
                    check(
                            toggle.getX() >= field.getRight() && toggle.getY() == field.getY()
                                    || toggle.getBottom() <= field.getY()
                                            && toggle.getRight() == field.getRight(),
                            "The coordinate switch sits beside or right above the command box");
                    client.gui.screen().setFocused(field);
                    field.moveCursorToEnd(false);
                });
        // Up and Down move between wrapped lines, keeping the column.
        context.getInput().pressKey(GLFW.GLFW_KEY_UP);
        context.runOnClient(
                client -> {
                    var field = commandField(client);
                    var lines =
                            WrappedLines.split(client.font, field.getValue(), field.getWidth() - 8);
                    check(lines.size() > 2, "The long command wraps over several lines");
                    check(
                            WrappedLines.lineOf(lines, field.getCursorPosition())
                                    == lines.size() - 2,
                            "Up moves the caret to the previous line: "
                                    + field.getCursorPosition());
                });
        context.getInput().pressKey(GLFW.GLFW_KEY_DOWN);
        context.runOnClient(
                client -> {
                    var field = commandField(client);
                    var lines =
                            WrappedLines.split(client.font, field.getValue(), field.getWidth() - 8);
                    check(
                            WrappedLines.lineOf(lines, field.getCursorPosition())
                                    == lines.size() - 1,
                            "Down moves the caret back to the last line");
                    boolean overflows = lines.size() > (field.getHeight() - 10) / WrappedLines.LINE;
                    check(
                            field.mouseScrolled(field.getX() + 4, field.getY() + 4, 0, 1)
                                    == overflows,
                            "Only a command taller than the box scrolls");
                    // Longer than the box can grow: the rest is reached by scrolling.
                    field.setValue("say " + "a long line of words that keeps on going ".repeat(60));
                });
        context.waitTicks(2);
        context.runOnClient(
                client -> {
                    var field = commandField(client);
                    check(
                            field.mouseScrolled(field.getX() + 4, field.getY() + 4, 0, 1),
                            "The wheel scrolls a command too long to show whole");
                    checkLayout(client.gui.screen());
                });
        context.takeScreenshot("command-block-scrolled");
        context.runOnClient(
                client ->
                        commandField(client)
                                .setValue(
                                        "summon minecraft:zombie ~ ~1 ~ {CustomName:\"A very long name\",PersistenceRequired:1b,Glowing:1b,Tags:[\"one\",\"two\",\"three\"],equipment:{head:{id:\"minecraft:diamond_helmet\",count:1}}}"));
        context.waitTicks(2);
        context.takeScreenshot("command-block-long");
        fullscreenShots(context, "command-block-long");
        context.runOnClient(
                client ->
                        commandField(client)
                                .setValue("execute at @p run summon minecraft:pig ~ ~ ~"));
        context.waitTick();
        context.runOnClient(
                client -> {
                    var spans =
                            CommandCoordinates.find(
                                    client.player.connection.getCommands(),
                                    commandField(client).getValue(),
                                    client.player.connection.getSuggestionsProvider());
                    check(spans.isEmpty(), "Coordinates after execute at are not the block's");
                    client.gui.setScreen(null);
                });
    }

    private static EditBox commandField(Minecraft client) {
        return client.gui.screen().children().stream()
                .filter(EditBox.class::isInstance)
                .map(EditBox.class::cast)
                .findFirst()
                .orElseThrow();
    }
}
