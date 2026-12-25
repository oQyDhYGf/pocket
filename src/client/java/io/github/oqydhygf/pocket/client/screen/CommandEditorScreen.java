package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.github.oqydhygf.pocket.client.command.ArgumentKind;
import io.github.oqydhygf.pocket.client.command.CommandCoordinates;
import io.github.oqydhygf.pocket.client.command.CommandSlot;
import io.github.oqydhygf.pocket.client.command.CommandStructure;
import io.github.oqydhygf.pocket.client.command.CommandText;
import io.github.oqydhygf.pocket.text.UiText;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

/**
 * Edits one command as a list of its parts. Selectors, items, long data and registry values open
 * focused builders; every edit goes back into the command text, which stays the single source.
 */
public final class CommandEditorScreen extends Screen {
    /** Vanilla chat input limit; longer commands can still run from here or a command block. */
    public static final int CHAT_LIMIT = 256;

    public static final int MAX_LENGTH = 32500;
    private static final List<String> POPULAR =
            List.of(
                    "give",
                    "summon",
                    "effect",
                    "enchant",
                    "tp",
                    "kill",
                    "item",
                    "setblock",
                    "fill",
                    "clear",
                    "execute",
                    "data",
                    "attribute",
                    "gamemode",
                    "time",
                    "weather",
                    "gamerule",
                    "particle");
    private static String lastCommand = "";
    private final Screen parent;
    private final String chatText;
    private String command;
    private CommandStructure<ClientSuggestionProvider> structure;
    private CommandDispatcher<ClientSuggestionProvider> parsedWith;
    private WrappedTextField commandField;
    private PocketList list;
    private ValidationFeedback feedback;
    private Button run, copy, chat;
    private Component problem;
    private Component incomplete;
    private Component status;
    private int statusTicks;
    private boolean rowsStale;
    // The current rows' parts. Rows wait to rebuild while one is being typed in, so an edit that
    // changes a part's length moves the parts after it instead.
    private final List<Splice> splices = new ArrayList<>();
    private String focusAfterRebuild;
    private boolean rowFocused;
    private int left, panelWidth, listTop, infoRight;

    private CommandEditorScreen(Screen parent, String command, String chatText) {
        super(UiText.component("Command editor"));
        this.parent = parent;
        this.command = command;
        this.chatText = chatText;
    }

    /** Opens the editor; a blank command resumes the last one edited this session. */
    public static void open(Minecraft client, Screen parent, String command) {
        String initial = normalize(client, command);
        client.gui.setScreen(
                new CommandEditorScreen(parent, initial.isEmpty() ? lastCommand : initial, null));
    }

    private static String normalize(Minecraft client, String text) {
        var connection = client.getConnection();
        return CommandStructure.normalize(
                connection == null ? new CommandDispatcher<>() : connection.getCommands(), text);
    }

    /** Opens the editor for chat input; closing returns to chat with the original text. */
    public static void openFromChat(Minecraft client, String chatInput) {
        String initial = normalize(client, chatInput);
        client.gui.setScreen(
                new CommandEditorScreen(
                        null, initial.isEmpty() ? lastCommand : initial, chatInput));
        // Leaving chat for the editor counts as an interruption, which vanilla keeps as a gray
        // draft for the next time chat opens. The editor returns the text itself when cancelled.
        client.gui.hud.getChat().discardDraft();
    }

    public String command() {
        return command;
    }

    boolean canRun() {
        return run.active;
    }

    boolean fitsChat() {
        return chat.active;
    }

    Component problem() {
        return problem;
    }

    List<String> partNames() {
        return structure.parts().stream().map(CommandStructure.Part::name).toList();
    }

    private CommandDispatcher<ClientSuggestionProvider> dispatcher() {
        return minecraft.player.connection.getCommands();
    }

    private ClientSuggestionProvider source() {
        return minecraft.player.connection.getSuggestionsProvider();
    }

    @Override
    protected void init() {
        if (minecraft.player == null) return;
        AppTabs.add(this::addRenderableWidget, AppTabs.Tab.COMMANDS, parent);
        panelWidth = Math.min(width - 16, 900);
        left = (width - panelWidth) / 2;
        double scroll = list == null ? 0 : list.scrollAmount();
        int cursor = commandField == null ? command.length() : commandField.cursor();
        commandField =
                new WrappedTextField(font, UiText.component("Command"))
                        .prefix("/")
                        .hint(UiText.component("Type a command, or pick one below. Tab completes."))
                        .lines(2, Math.clamp((height - 120) / WrappedTextField.LINE, 2, 10))
                        .maxLength(MAX_LENGTH)
                        .colorizer(text -> CommandColors.colors(dispatcher(), source(), text))
                        .completer(
                                (text, at) ->
                                        dispatcher()
                                                .getCompletionSuggestions(
                                                        dispatcher().parse(text, source()), at))
                        .responder(this::commandEdited)
                        .onEnter(this::run);
        commandField.setValue(command);
        commandField.setCursor(Math.min(cursor, command.length()), false);
        addRenderableWidget(commandField);
        list = addRenderableWidget(new PocketList(minecraft, left, 80, panelWidth, 40));
        feedback = addRenderableWidget(new ValidationFeedback(font));
        Button cancel =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                                .build());
        copy =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Copy"), button -> copy())
                                .tooltip(
                                        Tooltip.create(
                                                UiText.component(
                                                        "Copy with a leading slash, for chat or command blocks.")))
                                .build());
        chat =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Use in chat"), button -> useInChat())
                                .build());
        run =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Run"), button -> run())
                                .primary()
                                .build());
        int x = left;
        for (Button button : List.of(cancel, copy, chat)) {
            button.setPosition(x, height - 24);
            x = button.getRight() + PocketStyle.GAP;
        }
        run.setPosition(left + panelWidth - run.getWidth(), height - 24);
        reparse();
        layoutTop();
        rowFocused = false;
        rebuildRows();
        list.setScrollAmount(scroll);
        focusAfterRebuild = null;
    }

    /** The command box grows with its text; the status and parts list follow it. */
    private void layoutTop() {
        int fieldHeight = commandField.preferredHeight(panelWidth);
        commandField.setRectangle(panelWidth, fieldHeight, left, PocketStyle.CONTENT_TOP);
        int statusTop = commandField.getBottom() + 3;
        int statusHeight = 12;
        if (problem != null) {
            int lines = font.split(problem, panelWidth - 12).size();
            statusHeight = Math.min(3, lines) * 9 + 8;
        }
        feedback.setRectangle(panelWidth, statusHeight, left, statusTop);
        int top = statusTop + statusHeight + 3;
        if (top != listTop || list.getHeight() != height - 32 - top) {
            listTop = top;
            list.updateSizeAndPosition(panelWidth, Math.max(30, height - 32 - top), left, top);
        }
    }

    @Override
    protected void setInitialFocus() {
        if (commandField != null && !rowFocused) setInitialFocus(commandField);
    }

    private void commandEdited(String value) {
        // The box already shows the slash, but commands are often pasted or typed with one.
        int slashes = CommandStructure.leadingSlashes(dispatcher(), value);
        command = value.substring(slashes);
        if (slashes > 0) {
            int cursor = commandField.cursor();
            commandField.setValue(command);
            commandField.setCursor(cursor - slashes, false);
        }
        reparse();
        layoutTop();
        rebuildRows();
    }

    /**
     * Replaces the command. Buttons pass {@code rebuild = false}: the rows then rebuild on the next
     * tick, after the click that changed them has finished, so focus never lands on a removed row.
     */
    private void setCommand(String value, boolean rebuild) {
        command = value.length() > MAX_LENGTH ? value.substring(0, MAX_LENGTH) : value;
        if (commandField != null && !commandField.value().equals(command)) {
            commandField.setValue(command);
        }
        reparse();
        layoutTop();
        if (rebuild) rebuildRows();
        else rowsStale = true;
    }

    /** Applies a value from a builder screen; it runs before this screen is shown again. */
    private void apply(String value, String focusKey) {
        focusAfterRebuild = focusKey;
        command = value.length() > MAX_LENGTH ? value.substring(0, MAX_LENGTH) : value;
        lastCommand = command;
    }

    private void reparse() {
        lastCommand = command;
        parsedWith = dispatcher();
        structure = CommandStructure.parse(parsedWith, command, source());
        updateState();
    }

    private void updateState() {
        problem = structure.error() == null ? null : CommandSlot.describe(structure.error());
        incomplete =
                problem == null && !structure.empty() && !structure.executable()
                        ? UiText.component("Not finished: %s", nextSummary())
                        : null;
        boolean empty = command.isBlank();
        run.active = !empty && structure.executable();
        run.setTooltip(
                Tooltip.create(
                        run.active
                                ? UiText.component("Send this command now.")
                                : empty
                                        ? UiText.component("Enter or build a command first.")
                                        : problem != null ? problem : incomplete));
        copy.active = !empty;
        int chatLength = command.strip().length() + 1;
        chat.active = !empty && chatLength <= CHAT_LIMIT;
        chat.setTooltip(
                Tooltip.create(
                        chat.active
                                ? UiText.component(
                                        "Put this command in the chat box to edit or send.")
                                : empty
                                        ? UiText.component("Enter or build a command first.")
                                        : UiText.component(
                                                "Chat accepts up to %s characters. Run it here, or copy it into a command block.",
                                                CHAT_LIMIT)));
        feedback.setMessage(problem == null ? Component.empty() : problem);
        feedback.visible = problem != null;
    }

    private String nextSummary() {
        var usage = structure.usage(dispatcher(), source());
        List<String> literals = new ArrayList<>();
        List<String> arguments = new ArrayList<>();
        for (var entry : usage.entrySet()) {
            if (entry.getKey() instanceof LiteralCommandNode)
                literals.add(entry.getKey().getName());
            else arguments.add(entry.getValue());
        }
        if (!arguments.isEmpty()) return UiText.format("add %s", String.join(" or ", arguments));
        if (!literals.isEmpty())
            return UiText.format(
                    "choose %s", String.join(", ", literals.stream().limit(8).toList()));
        return UiText.text("this command cannot run on its own");
    }

    private PartField focusedPartField() {
        if (getFocused() != list || list.getFocused() == null) return null;
        return list.getFocused().getFocused() instanceof PartField field ? field : null;
    }

    /** Whether a field inside the parts list has focus; rows wait to rebuild until it loses it. */
    private boolean typingInRow() {
        if (getFocused() != list || list.getFocused() == null) return false;
        var focused = list.getFocused().getFocused();
        return focused instanceof PartField || focused instanceof EditBox;
    }

    private void rebuildRows() {
        rowsStale = false;
        splices.clear();
        PartField focused = focusedPartField();
        int cursor = focused == null ? -1 : focused.cursor();
        double scroll = list.scrollAmount();
        List<PocketList.Row> rows = new ArrayList<>();
        int width = list.getRowWidth();
        if (structure.empty()) addStartRows(rows, width);
        else {
            rows.add(PocketList.section(font, UiText.component("Command parts")));
            for (var part : structure.parts()) rows.add(partRow(part));
            if (!structure.remainder().isEmpty()) rows.add(unrecognizedRow());
            addNextRows(rows);
        }
        list.populate(rows);
        list.setScrollAmount(scroll);
        if (list.getFocused() != null
                && list.getFocused().getFocused() instanceof PartField field) {
            if (cursor >= 0) field.setCursor(Math.min(cursor, field.value().length()), false);
        }
        if (focusAfterRebuild != null && CommandEditorRows.focus(this, list, focusAfterRebuild))
            rowFocused = true;
    }

    /**
     * The empty editor: one dropdown to choose a command, then the commands you ran recently so
     * they can be reopened and changed.
     */
    private void addStartRows(List<PocketList.Row> rows, int width) {
        List<String> available =
                structure.next(source()).stream()
                        .filter(LiteralCommandNode.class::isInstance)
                        .map(CommandNode::getName)
                        .toList();
        Button choose =
                new DropdownButton(
                        UiText.component("Choose a command…"),
                        button ->
                                minecraft.gui.setScreen(
                                        new CommandValuePickerScreen(
                                                this,
                                                UiText.component("Choose a command"),
                                                CommandChoices.commands(available, POPULAR),
                                                "",
                                                false,
                                                value -> apply(value, null))));
        choose.setTooltip(
                Tooltip.create(
                        UiText.component(
                                "%s commands, the common ones first. You can also type in the box above.",
                                available.size())));
        rows.add(
                CommandEditorRows.field(
                        font,
                        UiText.component("Command"),
                        UiText.component("%s available", available.size()),
                        PocketStyle.TEXT,
                        "choose",
                        List.of(FormRows.Control.flex(choose))));
        List<String> recent = new ArrayList<>();
        var history = minecraft.gui.hud.getChat().getRecentChat();
        for (int i = history.size() - 1; i >= 0 && recent.size() < 10; i--) {
            String entry = history.get(i);
            if (entry.startsWith("/") && entry.length() > 1 && !recent.contains(entry.substring(1)))
                recent.add(entry.substring(1));
        }
        rows.add(PocketList.section(font, UiText.component("Recent")));
        if (recent.isEmpty())
            rows.add(
                    PocketList.text(
                            font,
                            width,
                            UiText.component("Commands you run appear here, ready to reopen."),
                            PocketStyle.MUTED));
        for (String text : recent) {
            Button reopen =
                    new PocketButton(
                            0,
                            0,
                            100,
                            PocketStyle.CONTROL_HEIGHT,
                            Component.literal(text),
                            button -> setCommand(text, false),
                            narration -> narration.get()) {
                        @Override
                        protected void extractContents(
                                GuiGraphicsExtractor graphics,
                                int mouseX,
                                int mouseY,
                                float delta) {
                            boolean hover = isHovered() || keyboardFocused();
                            if (hover)
                                graphics.fill(
                                        getX(),
                                        getY(),
                                        getRight(),
                                        getBottom(),
                                        PocketStyle.HOVER_WASH);
                            if (keyboardFocused())
                                graphics.outline(
                                        getX(),
                                        getY(),
                                        getWidth(),
                                        getHeight(),
                                        PocketStyle.SIGNAL);
                            graphics.text(
                                    font, "/", getX() + 4, getY() + 5, PocketStyle.MUTED, false);
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, text, getWidth() - 16),
                                    getX() + 11,
                                    getY() + 5,
                                    hover ? PocketStyle.TEXT : PocketStyle.MUTED,
                                    false);
                        }
                    };
            reopen.setTooltip(Tooltip.create(Component.literal("/" + text)));
            rows.add(CommandEditorRows.buttons(List.of(reopen), "recent:" + text));
        }
    }

    private Button removeButton(String name, Button.OnPress press) {
        return PocketStyle.button(UiText.component("×"), press)
                .quiet()
                .tooltip(
                        Tooltip.create(
                                UiText.component("Remove %s and everything after it.", name)))
                .createNarration(
                        narration -> UiText.component("Remove %s and everything after it", name))
                .build();
    }

    private PocketList.Row partRow(CommandStructure.Part<ClientSuggestionProvider> part) {
        Button remove = removeButton(part.name(), button -> removeFrom(part.key()));
        if (part.literal()) {
            List<String> siblings = CommandStructure.literalSiblings(part, source());
            Component label =
                    part.index() == 0
                            ? UiText.component("Command")
                            : UiText.component("Subcommand");
            Button change =
                    new DropdownButton(
                            Component.literal(part.name()),
                            button -> chooseLiteral(part.key(), button));
            change.active = siblings.size() > 1;
            return CommandEditorRows.field(
                    font,
                    label,
                    siblings.size() > 1
                            ? UiText.component("%s options", siblings.size())
                            : Component.empty(),
                    () -> cursorIn(part) ? CommandColors.ARGUMENTS[0] : PocketStyle.TEXT,
                    part.key(),
                    List.of(
                            FormRows.Control.flex(change),
                            new FormRows.Control(remove, PocketStyle.CONTROL_HEIGHT)));
        }
        var argument = (ArgumentCommandNode<ClientSuggestionProvider, ?>) part.node();
        Splice splice = new Splice(part.start(), part.text().length(), false);
        List<FormRows.Control> controls =
                valueControls(argument, splice, part.text(), part.key(), part.name());
        controls.add(new FormRows.Control(remove, PocketStyle.CONTROL_HEIGHT));
        return CommandEditorRows.field(
                font,
                Component.literal(part.name()),
                UiText.component(ArgumentKind.label(argument.getType())),
                () -> cursorIn(part) ? CommandColors.ARGUMENTS[0] : PocketStyle.TEXT,
                part.key(),
                controls);
    }

    /**
     * The controls for one argument value: X/Y/Z fields for positions, otherwise a field typed in
     * place, with a button for the value's builder or list when there is one. The same controls
     * fill the next, still empty part.
     */
    private List<FormRows.Control> valueControls(
            ArgumentCommandNode<ClientSuggestionProvider, ?> argument,
            Splice splice,
            String text,
            String key,
            String name) {
        ArgumentKind kind = ArgumentKind.of(argument.getType());
        List<FormRows.Control> controls = new ArrayList<>();
        if (kind == ArgumentKind.POSITION) {
            int axes = ArgumentKind.axes(argument.getType());
            boolean rotation = ArgumentKind.rotation(argument.getType());
            String[] values = text.isBlank() ? new String[0] : text.strip().split("\\s+");
            List<String> names =
                    rotation
                            ? List.of(UiText.text("Yaw"), UiText.text("Pitch"))
                            : axes == 2 ? List.of("X", "Z") : List.of("X", "Y", "Z");
            EditBox[] fields = new EditBox[axes];
            for (int i = 0; i < axes; i++) {
                EditBox field =
                        new PocketEditBox(
                                font,
                                0,
                                0,
                                40,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("%s %s", name, names.get(i)));
                field.setMaxLength(64);
                field.setHint(Component.literal(names.get(i)));
                field.setValue(i < values.length ? values[i] : "");
                fields[i] = field;
                controls.add(FormRows.Control.flex(field));
            }
            for (EditBox field : fields)
                field.setResponder(
                        ignored -> {
                            List<String> parts = new ArrayList<>();
                            for (EditBox each : fields)
                                parts.add(
                                        each.getValue().isBlank() ? "~" : each.getValue().strip());
                            splice.write(String.join(" ", parts));
                        });
            Button fill =
                    new DropdownButton(
                            UiText.component("Fill"),
                            button -> fillPosition(button, argument, splice, key));
            fill.setTooltip(
                    Tooltip.create(
                            rotation
                                    ? UiText.component("Use the way you face, or keep it relative.")
                                    : UiText.component(
                                            "Use your position or the block you look at, or switch between relative (~) and absolute.")));
            controls.add(
                    new FormRows.Control(
                            fill, PocketStyle.buttonWidth(font, fill.getMessage()) + 10));
            return controls;
        }
        int fixed = kind == ArgumentKind.PLAIN ? 0 : 64;
        PartField field =
                new PartField(
                        splice,
                        text,
                        name,
                        CommandEditorRows.flexWidth(
                                list.getRowWidth(),
                                fixed == 0
                                        ? List.of(PocketStyle.CONTROL_HEIGHT)
                                        : List.of(fixed, PocketStyle.CONTROL_HEIGHT),
                                1));
        if (splice.pending)
            field.hint(
                    UiText.component(
                            "Type %s here",
                            ArgumentKind.label(argument.getType()).toLowerCase(Locale.ROOT)));
        controls.add(FormRows.Control.flex(field));
        if (kind != ArgumentKind.PLAIN) {
            Component label =
                    kind == ArgumentKind.CHOICE
                            ? UiText.component("Choose…")
                            : UiText.component("Edit…");
            Button edit =
                    PocketStyle.button(
                                    label,
                                    button -> {
                                        if (splice.pending) addArgument(argument.getName());
                                        else editPart(splice.key(key));
                                    })
                            .tooltip(Tooltip.create(editHint(kind, argument, name)))
                            .createNarration(narration -> editHint(kind, argument, name).copy())
                            .build();
            controls.add(new FormRows.Control(edit, fixed));
        }
        return controls;
    }

    private Component editHint(
            ArgumentKind kind,
            ArgumentCommandNode<ClientSuggestionProvider, ?> argument,
            String name) {
        return switch (kind) {
            case SELECTOR -> UiText.component("Choose targets and filters for %s.", name);
            case ITEM -> UiText.component("Pick the item and set its name, enchantments and more.");
            case BLOCK -> UiText.component("Pick the block and choose its properties.");
            case TEXT -> UiText.component("Edit %s in a larger box.", name);
            default ->
                    ArgumentKind.registry(argument.getType()) == Registries.ENTITY_TYPE
                            ? UiText.component("Pick an entity from the grid.")
                            : UiText.component("Choose a value for %s from a list.", name);
        };
    }

    /** The Fill menu of a position: where you stand or look, or the other coordinate style. */
    private void fillPosition(
            Button anchor,
            ArgumentCommandNode<ClientSuggestionProvider, ?> argument,
            Splice splice,
            String key) {
        var type = argument.getType();
        boolean rotation = ArgumentKind.rotation(type);
        int axes = ArgumentKind.axes(type);
        String here = UiText.mark("Where I stand");
        String look = UiText.mark("The block I look at");
        String facing = UiText.mark("The way I face");
        String relative = UiText.mark("Relative to me (~)");
        String absolute = UiText.mark("Absolute coordinates");
        // Offer the looked-at block only when there is one; picking it would do nothing.
        List<String> options =
                rotation
                        ? List.of(facing, relative)
                        : lookedAtBlock() == null
                                ? List.of(here, relative, absolute)
                                : List.of(here, look, relative, absolute);
        CategoryDropdownScreen.open(
                this,
                anchor,
                UiText.mark("Fill"),
                options,
                "",
                choice -> {
                    var player = minecraft.player;
                    String current = splice.text();
                    String[] tokens =
                            current.isBlank() ? new String[0] : current.strip().split("\\s+");
                    double[] origin =
                            rotation
                                    ? new double[] {player.getYRot(), player.getXRot()}
                                    : axes == 2
                                            ? new double[] {player.getX(), player.getZ()}
                                            : new double[] {
                                                player.getX(), player.getY(), player.getZ()
                                            };
                    boolean whole = ArgumentKind.blockAligned(type);
                    var kind =
                            rotation
                                    ? CommandCoordinates.Kind.ANGLE
                                    : whole
                                            ? CommandCoordinates.Kind.BLOCK
                                            : CommandCoordinates.Kind.POSITION;
                    List<String> values = new ArrayList<>();
                    for (int i = 0; i < axes; i++) {
                        String token = i < tokens.length ? tokens[i] : "~";
                        // Two position axes are x and z.
                        int axis = axes == 2 && !rotation ? i * 2 : i;
                        var exact =
                                whole
                                        ? BigDecimal.valueOf(Math.floor(origin[i]))
                                        : BigDecimal.valueOf(origin[i])
                                                .setScale(2, RoundingMode.HALF_UP);
                        String value;
                        if (choice.equals(here) || choice.equals(facing)) {
                            // Angles to a tenth of a degree; positions rounded like the other
                            // choices.
                            var at =
                                    rotation
                                            ? BigDecimal.valueOf(origin[i])
                                                    .setScale(1, RoundingMode.HALF_UP)
                                            : exact;
                            value = CommandCoordinates.write(at, kind, axis);
                        } else if (choice.equals(look)) {
                            var block = lookedAtBlock();
                            if (block == null) return;
                            int[] coords =
                                    axes == 2
                                            ? new int[] {block.getX(), block.getZ()}
                                            : new int[] {block.getX(), block.getY(), block.getZ()};
                            value = Integer.toString(coords[i]);
                        } else if (choice.equals(relative))
                            value = CommandCoordinates.relative(token, kind, axis, exact);
                        else value = CommandCoordinates.absolute(token, kind, axis, exact);
                        values.add(value);
                    }
                    String joined = String.join(" ", values);
                    apply(splice.preview(joined), key);
                });
    }

    private BlockPos lookedAtBlock() {
        var hit = minecraft.player.pick(64, 1, false);
        return hit instanceof BlockHitResult block && hit.getType() != HitResult.Type.MISS
                ? block.getBlockPos()
                : null;
    }

    private PocketList.Row unrecognizedRow() {
        String rest = structure.remainder();
        Button remove =
                PocketStyle.button(
                                UiText.component("×"),
                                button ->
                                        setCommand(
                                                command.substring(0, structure.remainderStart())
                                                        .stripTrailing(),
                                                false))
                        .quiet()
                        .tooltip(Tooltip.create(UiText.component("Remove the unrecognized text.")))
                        .createNarration(
                                narration -> UiText.component("Remove the unrecognized text"))
                        .build();
        PartField field =
                new PartField(
                        new Splice(structure.remainderStart(), rest.length(), false),
                        rest,
                        UiText.text("Unrecognized text"),
                        CommandEditorRows.flexWidth(
                                list.getRowWidth(), List.of(PocketStyle.CONTROL_HEIGHT), 1));
        return CommandEditorRows.field(
                font,
                UiText.component("Not recognized"),
                UiText.component("Fix or remove"),
                PocketStyle.RED,
                "rest",
                List.of(
                        FormRows.Control.flex(field),
                        new FormRows.Control(remove, PocketStyle.CONTROL_HEIGHT)));
    }

    /**
     * What can come next, shown as empty parts: type straight into one, or use its button. A
     * subcommand opens as a list.
     */
    private void addNextRows(List<PocketList.Row> rows) {
        var next = structure.next(source());
        // A finished command says so once, in the status line above the parts.
        if (next.isEmpty()) return;
        rows.add(
                PocketList.section(
                        font,
                        structure.executable()
                                ? UiText.component("Optional next")
                                : UiText.component("Next")));
        List<String> literals = new ArrayList<>();
        for (var node : next) {
            if (node instanceof LiteralCommandNode) literals.add(node.getName());
            else if (node instanceof ArgumentCommandNode<ClientSuggestionProvider, ?> argument) {
                String key = "next:" + argument.getName();
                Splice splice = new Splice(command.stripTrailing().length(), 0, true);
                rows.add(
                        CommandEditorRows.field(
                                font,
                                Component.literal(argument.getName()),
                                UiText.component(ArgumentKind.label(argument.getType())),
                                () -> PocketStyle.MUTED,
                                key,
                                valueControls(argument, splice, "", key, argument.getName())));
            }
        }
        if (literals.isEmpty()) return;
        Button choose =
                new DropdownButton(
                        UiText.component("Choose…"),
                        button -> {
                            String base = command;
                            Consumer<String> add =
                                    value -> apply(CommandStructure.append(base, value), null);
                            if (literals.size() <= 12)
                                CategoryDropdownScreen.open(
                                        this, button, UiText.mark("Subcommand"), literals, "", add);
                            else
                                minecraft.gui.setScreen(
                                        new CommandValuePickerScreen(
                                                this,
                                                UiText.component("Choose what comes next"),
                                                CommandChoices.literals(
                                                        literals, Component.empty()),
                                                "",
                                                false,
                                                add));
                        });
        choose.setTooltip(
                Tooltip.create(
                        Component.literal(
                                String.join(", ", literals.stream().limit(12).toList())
                                        + (literals.size() > 12 ? ", …" : ""))));
        rows.add(
                CommandEditorRows.field(
                        font,
                        UiText.component("Subcommand"),
                        UiText.component("%s options", literals.size()),
                        () -> PocketStyle.MUTED,
                        "next:literal",
                        List.of(FormRows.Control.flex(choose))));
    }

    private void removeFrom(String key) {
        var part = structure.part(key);
        if (part == null) {
            rebuildRows();
            return;
        }
        setCommand(command.substring(0, part.start()).stripTrailing(), false);
        setFocused(commandField);
    }

    /** Switches a literal to one of its alternatives: a short list drops down in place. */
    private void chooseLiteral(String key, Button anchor) {
        var part = structure.part(key);
        if (part == null || !part.literal()) return;
        List<String> siblings = CommandStructure.literalSiblings(part, source());
        String before = command.substring(0, part.start());
        String after = command.substring(part.end());
        Consumer<String> replace = value -> apply(before + value + after, part.key());
        if (part.index() > 0 && siblings.size() <= 12) {
            CategoryDropdownScreen.open(
                    this, anchor, UiText.mark("Subcommand"), siblings, part.name(), replace);
            return;
        }
        minecraft.gui.setScreen(
                new CommandValuePickerScreen(
                        this,
                        part.index() == 0
                                ? UiText.component("Choose a command")
                                : UiText.component("Choose a subcommand"),
                        part.index() == 0
                                ? CommandChoices.commands(siblings, POPULAR)
                                : CommandChoices.literals(siblings, Component.empty()),
                        part.name(),
                        false,
                        replace));
    }

    private void editPart(String key) {
        var part = structure.part(key);
        if (part == null || part.literal()) {
            rebuildRows();
            return;
        }
        open(CommandSlot.existing(dispatcher(), source(), command, part), part.key());
    }

    private void addArgument(String name) {
        for (var node : structure.next(source())) {
            if (!(node instanceof ArgumentCommandNode<ClientSuggestionProvider, ?> argument)
                    || !argument.getName().equals(name)) continue;
            CommandSlot slot = CommandSlot.appended(dispatcher(), source(), command, argument);
            open(slot, structure.parts().size() + ":" + name);
            return;
        }
    }

    /** Opens the builder for a slot's kind of value. */
    private void open(CommandSlot slot, String focusKey) {
        Consumer<String> accept = value -> apply(slot.apply(value), focusKey);
        Screen editor =
                switch (ArgumentKind.of(slot.type())) {
                    case SELECTOR ->
                            new SelectorEditorScreen(
                                    this,
                                    slot,
                                    slot.value().isEmpty() ? "@p" : slot.value(),
                                    accept);
                    case ITEM ->
                            GiveSummonScreen.pickItem(
                                    this,
                                    UiText.component("Choose %s", slot.name()),
                                    slot.value(),
                                    ArgumentKind.filter(slot.type()),
                                    accept);
                    case BLOCK ->
                            GiveSummonScreen.pickBlock(
                                    this,
                                    UiText.component("Choose %s", slot.name()),
                                    slot.value(),
                                    ArgumentKind.filter(slot.type()),
                                    accept);
                    case TEXT -> new CommandTextScreen(this, slot, slot.value(), accept);
                    default ->
                            ArgumentKind.registry(slot.type()) == Registries.ENTITY_TYPE
                                    ? EntryPickerScreen.entities(
                                            this,
                                            UiText.component("Choose %s", slot.name()),
                                            entry ->
                                                    accept.accept(
                                                            ItemCommandText.shortId(entry.id())))
                                    : new CommandValuePickerScreen(
                                            this,
                                            UiText.component("Choose %s", slot.name()),
                                            slot.suggestions()
                                                    .thenApply(
                                                            found ->
                                                                    CommandChoices.suggestions(
                                                                            found,
                                                                            ArgumentKind.registry(
                                                                                    slot.type()),
                                                                            minecraft.player
                                                                                    .connection
                                                                                    .registryAccess())),
                                            slot.value(),
                                            true,
                                            accept);
                };
        minecraft.gui.setScreen(editor);
    }

    private void copy() {
        minecraft.keyboardHandler.setClipboard("/" + command.strip());
        status = UiText.component("Copied to clipboard");
        statusTicks = 60;
    }

    private void useInChat() {
        if (!chat.active) return;
        minecraft.gui.setScreen(new ChatScreen("/" + command.strip(), false));
    }

    private void run() {
        reparse();
        if (!run.active) return;
        String text = command.strip();
        minecraft.gui.hud.getChat().addRecentChat("/" + text);
        minecraft.gui.setScreen(null);
        minecraft.player.connection.sendCommand(text);
    }

    @Override
    public void tick() {
        if (minecraft.player == null || commandField == null) {
            onClose();
            return;
        }
        focusAfterRebuild = null;
        if (statusTicks > 0 && --statusTicks == 0) status = null;
        if (parsedWith != dispatcher()) {
            reparse();
            rowsStale = true;
        }
        if (rowsStale && !typingInRow()) rebuildRows();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (commandField == null) return super.keyPressed(event);
        boolean enter = event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER;
        if (enter && focusedPartField() != null && !focusedPartField().popupVisible()) {
            rebuildRows();
            return true;
        }
        // Escape first closes an open completion list instead of the editor.
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && commandField.popupVisible())
            return commandField.keyPressed(event);
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (commandField != null && commandField.popupClicked(event)) return true;
        boolean handled = super.mouseClicked(event, doubleClick);
        if (focusAfterRebuild != null) {
            CommandEditorRows.focus(this, list, focusAfterRebuild);
            focusAfterRebuild = null;
        }
        return handled;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (commandField != null
                && commandField.popupVisible()
                && commandField.mouseScrolled(x, y, scrollX, scrollY)) return true;
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    /** Whether the command box's cursor is inside this part, to highlight its row. */
    private boolean cursorIn(CommandStructure.Part<ClientSuggestionProvider> part) {
        if (commandField == null || !commandField.isFocused()) return false;
        int cursor = commandField.cursor();
        return cursor >= part.start() && cursor <= part.end();
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (commandField == null) return;
        AppTabs.extractBar(graphics, width);
        int length = command.strip().isEmpty() ? 0 : command.strip().length() + 1;
        Component info =
                status != null
                        ? status
                        : length > CHAT_LIMIT
                                ? UiText.component("%s characters, too long for chat", length)
                                : UiText.component("%s / %s", length, CHAT_LIMIT);
        int infoWidth = Math.min(font.width(info), panelWidth / 2);
        infoRight = left + panelWidth - infoWidth - 8;
        graphics.text(
                font,
                PocketStyle.fit(font, info.getString(), infoWidth),
                left + panelWidth - infoWidth,
                feedback.getY() + 2,
                status != null
                        ? PocketStyle.GREEN
                        : length > CHAT_LIMIT ? PocketStyle.AMBER : PocketStyle.MUTED,
                false);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (problem == null) {
            Component state =
                    incomplete != null
                            ? incomplete
                            : structure.executable()
                                    ? UiText.component("Ready to run.")
                                    : structure.empty()
                                            ? null
                                            : UiText.component("This command cannot run.");
            if (state != null)
                graphics.text(
                        font,
                        PocketStyle.fit(font, state.getString(), infoRight - left - 2),
                        left + 2,
                        feedback.getY() + 2,
                        incomplete != null ? PocketStyle.AMBER : PocketStyle.GREEN,
                        false);
        }
        commandField.extractPopup(graphics, mouseX, mouseY);
        PartField part = focusedPartField();
        if (part != null) part.extractPopup(graphics, mouseX, mouseY);
    }

    @Override
    public void onClose() {
        if (chatText != null) minecraft.gui.setScreen(new ChatScreen(chatText, false));
        else minecraft.gui.setScreen(parent);
    }

    /**
     * Where a part sits in the command. A pending splice is the next, still empty part: its first
     * edit appends it after a space, and later edits replace it in place.
     */
    private final class Splice {
        private int start, length;
        private boolean pending;

        Splice(int start, int length, boolean pending) {
            this.start = start;
            this.length = length;
            this.pending = pending;
            splices.add(this);
        }

        /** The part's text in the command; empty while pending. */
        String text() {
            if (pending || start + length > command.length()) return "";
            return command.substring(start, start + length);
        }

        /** The key of the part, which changes once text is typed into one that comes next. */
        String key(String key) {
            for (var part : structure.parts())
                if (!part.literal() && part.start() == start) return part.key();
            return key;
        }

        /** The whole command with this part set to {@code value}, without changing anything. */
        String preview(String value) {
            if (pending) return command.stripTrailing() + " " + value;
            if (start + length > command.length()) return command;
            return CommandText.replace(command, start, start + length, value);
        }

        void write(String value) {
            String updated;
            if (pending) {
                if (value.isEmpty()) return;
                String base = command.stripTrailing();
                start = base.length() + 1;
                updated = base + " " + value;
                pending = false;
            } else {
                if (start + length > command.length()) return;
                updated = CommandText.replace(command, start, start + length, value);
                int end = start + length, shift = value.length() - length;
                for (Splice other : splices)
                    if (other != this && !other.pending && other.start >= end) other.start += shift;
            }
            length = value.length();
            setCommand(updated, false);
        }
    }

    /** An argument typed in place; it wraps long values, and rows rebuild once focus leaves. */
    private final class PartField extends WrappedTextField {
        private final Splice splice;

        PartField(Splice splice, String value, String name, int width) {
            super(font, Component.literal(name));
            this.splice = splice;
            lines(1, 5);
            maxLength(MAX_LENGTH);
            setValue(value);
            setCursor(0, false);
            setHeight(Math.max(PocketStyle.CONTROL_HEIGHT, preferredHeight(width)));
            colorizer(
                    text -> {
                        int[] colors = new int[text.length()];
                        Arrays.fill(colors, PocketStyle.TEXT);
                        return colors;
                    });
            responder(splice::write);
        }
    }
}
