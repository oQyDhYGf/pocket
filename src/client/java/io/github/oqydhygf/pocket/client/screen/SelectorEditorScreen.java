package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.command.ArgumentKind;
import io.github.oqydhygf.pocket.client.command.CommandSlot;
import io.github.oqydhygf.pocket.client.command.CommandText;
import io.github.oqydhygf.pocket.client.command.SelectorDraft;
import io.github.oqydhygf.pocket.client.command.SelectorMatches;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.PlayerTeam;
import org.lwjgl.glfw.GLFW;

/**
 * Builds a target selector from a target type and filter rows, showing who it matches. Values keep
 * their command syntax; the full command is re-checked for every edit.
 */
final class SelectorEditorScreen extends Screen {
    private enum Shape {
        TEXT,
        RANGE,
        TYPE,
        TEAM,
        POSITION,
        SORT,
        GAMEMODE,
        NAME
    }

    private record Filter(String key, String label, String help, boolean negatable, Shape shape) {}

    private record Head(String value, String label, String help) {}

    private static final List<Head> HEADS =
            List.of(
                    new Head(
                            "@p",
                            UiText.mark("Nearest player"),
                            UiText.mark("The closest player (@p).")),
                    new Head("@a", UiText.mark("All players"), UiText.mark("Every player (@a).")),
                    new Head(
                            "@r",
                            UiText.mark("Random player"),
                            UiText.mark("One random player (@r).")),
                    new Head(
                            "@s",
                            UiText.mark("Yourself"),
                            UiText.mark("Whoever runs the command (@s).")),
                    new Head(
                            "@e",
                            UiText.mark("All entities"),
                            UiText.mark("Every entity, players included (@e).")),
                    new Head(
                            "@n",
                            UiText.mark("Nearest entity"),
                            UiText.mark("The closest entity of any kind (@n).")));
    private static final List<Filter> FILTERS =
            List.of(
                    new Filter(
                            "type",
                            UiText.mark("Entity type"),
                            UiText.mark(
                                    "Only entities of a type or tag, such as zombie or #skeletons."),
                            true,
                            Shape.TYPE),
                    new Filter(
                            "distance",
                            UiText.mark("Distance"),
                            UiText.mark("Within a distance range from where the command runs."),
                            false,
                            Shape.RANGE),
                    new Filter(
                            "limit",
                            UiText.mark("Limit"),
                            UiText.mark("At most this many targets."),
                            false,
                            Shape.TEXT),
                    new Filter(
                            "sort",
                            UiText.mark("Sort"),
                            UiText.mark("Which targets come first when there is a limit."),
                            false,
                            Shape.SORT),
                    new Filter(
                            "name",
                            UiText.mark("Name"),
                            UiText.mark("Entities with exactly this name."),
                            true,
                            Shape.NAME),
                    new Filter(
                            "tag",
                            UiText.mark("Tag"),
                            UiText.mark(
                                    "Entities with a /tag. Leave empty for entities without tags."),
                            true,
                            Shape.TEXT),
                    new Filter(
                            "team",
                            UiText.mark("Team"),
                            UiText.mark(
                                    "Entities on a team. Leave empty for entities without a team."),
                            true,
                            Shape.TEAM),
                    new Filter(
                            "gamemode",
                            UiText.mark("Game mode"),
                            UiText.mark("Players in a game mode."),
                            true,
                            Shape.GAMEMODE),
                    new Filter(
                            "level",
                            UiText.mark("Experience level"),
                            UiText.mark("Players within an experience level range."),
                            false,
                            Shape.RANGE),
                    new Filter(
                            "x",
                            UiText.mark("Start X"),
                            UiText.mark(
                                    "Moves the point that distance and dx, dy, dz are measured from."),
                            false,
                            Shape.POSITION),
                    new Filter(
                            "y",
                            UiText.mark("Start Y"),
                            UiText.mark(
                                    "Moves the point that distance and dx, dy, dz are measured from."),
                            false,
                            Shape.POSITION),
                    new Filter(
                            "z",
                            UiText.mark("Start Z"),
                            UiText.mark(
                                    "Moves the point that distance and dx, dy, dz are measured from."),
                            false,
                            Shape.POSITION),
                    new Filter(
                            "dx",
                            UiText.mark("Box size X"),
                            UiText.mark(
                                    "Entities touching a box this many blocks along X from the start."),
                            false,
                            Shape.TEXT),
                    new Filter(
                            "dy",
                            UiText.mark("Box size Y"),
                            UiText.mark(
                                    "Entities touching a box this many blocks along Y from the start."),
                            false,
                            Shape.TEXT),
                    new Filter(
                            "dz",
                            UiText.mark("Box size Z"),
                            UiText.mark(
                                    "Entities touching a box this many blocks along Z from the start."),
                            false,
                            Shape.TEXT),
                    new Filter(
                            "x_rotation",
                            UiText.mark("Pitch"),
                            UiText.mark(
                                    "Vertical look angle: -90 is straight up, 90 straight down."),
                            false,
                            Shape.RANGE),
                    new Filter(
                            "y_rotation",
                            UiText.mark("Yaw"),
                            UiText.mark("Horizontal look angle in degrees."),
                            false,
                            Shape.RANGE),
                    new Filter(
                            "nbt",
                            UiText.mark("NBT data"),
                            UiText.mark("Entities whose data contains this NBT."),
                            true,
                            Shape.TEXT),
                    new Filter(
                            "scores",
                            UiText.mark("Scores"),
                            UiText.mark("Scoreboard values, such as {kills=1..}."),
                            false,
                            Shape.TEXT),
                    new Filter(
                            "advancements",
                            UiText.mark("Advancements"),
                            UiText.mark("Player advancements, such as {story/mine_stone=true}."),
                            false,
                            Shape.TEXT),
                    new Filter(
                            "predicate",
                            UiText.mark("Predicate"),
                            UiText.mark("Entities that pass a datapack predicate."),
                            true,
                            Shape.TEXT));
    private static final List<String> SORTS =
            List.of(
                    UiText.mark("Nearest"),
                    UiText.mark("Furthest"),
                    UiText.mark("Random"),
                    UiText.mark("Arbitrary"));
    private static final List<String> GAME_MODES =
            List.of(
                    UiText.mark("Survival"),
                    UiText.mark("Creative"),
                    UiText.mark("Adventure"),
                    UiText.mark("Spectator"));

    private final Screen parent;
    private final CommandSlot slot;
    private final Consumer<String> accept;
    private SelectorDraft draft;
    private String raw;
    private PocketList form;
    private ValidationFeedback feedback;
    private ReadableText preview;
    private Button use;
    private SelectorMatches.Result matches;
    private CompletableFuture<SelectorMatches.Result> pending;
    private String previewed;
    private String focusKey;
    private boolean restoredFocus;
    private int previewAge;
    private PocketList matchList;
    private int left, panelWidth, formWidth, matchesX, matchesY, matchesWidth, matchesHeight;
    private boolean wide;
    private String listed;

    SelectorEditorScreen(Screen parent, CommandSlot slot, String value, Consumer<String> accept) {
        super(UiText.component("Choose %s", slot.name()));
        this.parent = parent;
        this.slot = slot;
        this.accept = accept;
        draft = SelectorDraft.parse(value).orElse(null);
        raw = value;
    }

    String text() {
        return draft == null ? raw.strip() : draft.text();
    }

    SelectorMatches.Result matches() {
        return matches;
    }

    boolean canUse() {
        return use.active;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 16, 900);
        left = (width - panelWidth) / 2;
        wide = panelWidth >= 560;
        formWidth = wide ? panelWidth * 3 / 5 : panelWidth;
        matchesX = wide ? left + formWidth + PocketStyle.GROUP : left;
        matchesWidth = wide ? panelWidth - formWidth - PocketStyle.GROUP : panelWidth;
        double scroll = form == null ? 0 : form.scrollAmount();
        form = addRenderableWidget(new PocketList(minecraft, left, 24, formWidth, 40));
        matchList =
                addRenderableWidget(
                        new PocketList(minecraft, matchesX, 24, matchesWidth, 40).unframed());
        listed = null;
        preview = addRenderableWidget(new ReadableText(Component.empty()));
        feedback = addRenderableWidget(new ValidationFeedback(font));
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(left, height - 24, 64, PocketStyle.CONTROL_HEIGHT)
                        .build());
        use =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Use targets"), button -> finish())
                                .primary()
                                .build());
        use.setPosition(left + panelWidth - use.getWidth(), height - 24);
        restoredFocus = false;
        rebuild();
        form.setScrollAmount(scroll);
        focusKey = null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean handled = super.mouseClicked(event, doubleClick);
        if (focusKey != null) {
            CommandEditorRows.focus(this, form, focusKey);
            focusKey = null;
        }
        return handled;
    }

    @Override
    protected void setInitialFocus() {
        if (!restoredFocus) super.setInitialFocus();
        restoredFocus = false;
    }

    private void rebuild() {
        EditBox focused = focusedField();
        int cursor = focused == null ? -1 : focused.getCursorPosition();
        double scroll = form.scrollAmount();
        List<PocketList.Row> rows = new ArrayList<>();
        int width = form.getRowWidth();
        if (draft == null) {
            rows.add(
                    PocketList.text(
                            font,
                            width,
                            UiText.component(
                                    "This target cannot be split into filters. Edit it as text, or pick a target type to start over."),
                            PocketStyle.MUTED));
            EditBox field =
                    field(
                            UiText.text("Target"),
                            raw,
                            value -> {
                                raw = value;
                                draft = SelectorDraft.parse(value).orElse(null);
                                changed(draft != null);
                            });
            rows.add(
                    CommandEditorRows.field(
                            font,
                            UiText.component("Target"),
                            Component.empty(),
                            PocketStyle.TEXT,
                            "raw",
                            List.of(FormRows.Control.flex(field))));
        }
        rows.add(PocketList.section(font, UiText.component("Who")));
        boolean playersOnly = ArgumentKind.playersOnly(slot.type());
        rows.add(headRow(UiText.component("Players"), HEADS.subList(0, 4), "heads:players"));
        if (!playersOnly)
            rows.add(headRow(UiText.component("Entities"), HEADS.subList(4, 6), "heads:entities"));
        EditBox name =
                field(
                        UiText.text("Player name or UUID"),
                        draft != null && !draft.usesSelector() ? draft.head() : "",
                        value -> {
                            if (draft != null && !draft.usesSelector()) {
                                draft.setHead(value.strip());
                                changed(false);
                            } else if (!value.isBlank()) {
                                draft = new SelectorDraft(value.strip());
                                focusKey = "name";
                                changed(true);
                            }
                        });
        name.setHint(
                playersOnly
                        ? UiText.component("Player name, or pick from the list")
                        : UiText.component("Name or UUID, or pick from the list"));
        List<FormRows.Control> controls = new ArrayList<>();
        controls.add(FormRows.Control.flex(name));
        var players = minecraft.player.connection.getOnlinePlayers();
        if (players.size() > 1) {
            Button online =
                    new DropdownButton(
                            UiText.component("Online"),
                            button ->
                                    minecraft.gui.setScreen(
                                            new CommandValuePickerScreen(
                                                    this,
                                                    UiText.component("Choose a player"),
                                                    CommandChoices.players(players),
                                                    draft == null ? "" : draft.head(),
                                                    true,
                                                    value -> {
                                                        draft = new SelectorDraft(value);
                                                        focusKey = "name";
                                                    })));
            online.setTooltip(Tooltip.create(UiText.component("Pick from players online now.")));
            controls.add(new FormRows.Control(online, 64));
        }
        rows.add(
                CommandEditorRows.field(
                        font,
                        UiText.component("Exactly"),
                        UiText.component(playersOnly ? "One player" : "One entity"),
                        () ->
                                draft != null && !draft.usesSelector()
                                        ? PocketStyle.SIGNAL
                                        : PocketStyle.TEXT,
                        "name",
                        controls));
        addConstraintRows(rows);
        if (draft != null && draft.usesSelector()) {
            rows.add(PocketList.section(font, UiText.component("Filters")));
            var options = draft.options();
            if (options.isEmpty())
                rows.add(
                        PocketList.text(
                                font,
                                width,
                                UiText.component(
                                        "No filters yet. Add one to narrow down who is targeted."),
                                PocketStyle.MUTED));
            for (int i = 0; i < options.size(); i++) rows.add(optionRow(i, options.get(i)));
            // Entities are usually narrowed by type first, so that filter is always at hand.
            if ((draft.head().equals("@e") || draft.head().equals("@n")) && !draft.has("type")) {
                Button type =
                        FormRows.entryButton(
                                () -> ItemStack.EMPTY,
                                () -> UiText.component("Any entity"),
                                button -> addFilter("type"));
                rows.add(
                        CommandEditorRows.field(
                                font,
                                UiText.component("Entity type"),
                                Component.literal("type"),
                                PocketStyle.MUTED,
                                "type:any",
                                List.of(FormRows.Control.flex(type))));
            }
            Button add =
                    new DropdownButton(UiText.component("Add filter…"), button -> chooseFilter());
            add.setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    "Filter by type, distance, name, tag, team, scores and more.")));
            rows.add(
                    CommandEditorRows.field(
                            font,
                            Component.empty(),
                            Component.empty(),
                            PocketStyle.MUTED,
                            "add",
                            List.of(
                                    new FormRows.Control(
                                            add,
                                            PocketStyle.buttonWidth(font, add.getMessage())
                                                    + 14))));
        }
        form.populate(rows);
        form.setScrollAmount(scroll);
        EditBox refocused = focusedField();
        if (refocused != null && cursor >= 0) {
            refocused.setCursorPosition(Math.min(cursor, refocused.getValue().length()));
            refocused.setHighlightPos(refocused.getCursorPosition());
        }
        if (focusKey != null && CommandEditorRows.focus(this, form, focusKey)) restoredFocus = true;
        validate();
    }

    /** One labeled group of target types, such as the four kinds of player. */
    private PocketList.Row headRow(Component label, List<Head> heads, String key) {
        List<FormRows.Control> controls = new ArrayList<>();
        for (Head head : heads) {
            Button button =
                    PocketStyle.button(
                                    UiText.component(shortLabel(head)),
                                    ignored -> chooseHead(head.value()))
                            .segment()
                            .tooltip(Tooltip.create(UiText.component(head.help())))
                            .createNarration(narration -> UiText.component(head.label()))
                            .build();
            PocketStyle.selected(
                    button,
                    () ->
                            draft != null
                                    && draft.usesSelector()
                                    && draft.head().equals(head.value()));
            controls.add(FormRows.Control.flex(button));
        }
        return CommandEditorRows.field(
                font,
                label,
                Component.empty(),
                () ->
                        draft != null
                                        && draft.usesSelector()
                                        && heads.stream()
                                                .anyMatch(head -> head.value().equals(draft.head()))
                                ? PocketStyle.SIGNAL
                                : PocketStyle.TEXT,
                key,
                controls);
    }

    /** Within a labeled group, "Nearest" says enough: the row already says players. */
    private static String shortLabel(Head head) {
        return switch (head.value()) {
            case "@p", "@n" -> UiText.mark("Nearest");
            case "@a", "@e" -> UiText.mark("All");
            case "@r" -> UiText.mark("Random");
            case "@s" -> UiText.mark("Me");
            default -> head.label();
        };
    }

    private void addConstraintRows(List<PocketList.Row> rows) {
        if (draft == null) return;
        String head = draft.head();
        if (ArgumentKind.single(slot.type())
                && (head.equals("@a") || head.equals("@e"))
                && !draft.has("limit")) {
            Button fix =
                    PocketStyle.button(
                                    UiText.component("Limit to 1 nearest"),
                                    button -> {
                                        draft.put("limit", "1");
                                        if (!draft.has("sort")) draft.put("sort", "nearest");
                                        changed(true);
                                    })
                            .build();
            rows.add(
                    CommandEditorRows.field(
                            font,
                            UiText.component("One target only"),
                            UiText.component("Required by %s", slot.name()),
                            PocketStyle.AMBER,
                            "single",
                            List.of(new FormRows.Control(fix, fix.getWidth()))));
        }
        if (ArgumentKind.playersOnly(slot.type())
                && (head.equals("@e") || head.equals("@n"))
                && draft.options().stream()
                        .noneMatch(
                                option ->
                                        option.key().equals("type")
                                                && !option.negated()
                                                && option.value().endsWith("player"))) {
            Button fix =
                    PocketStyle.button(
                                    head.equals("@e")
                                            ? UiText.component("Use all players")
                                            : UiText.component("Use nearest player"),
                                    button -> {
                                        draft.setHead(head.equals("@e") ? "@a" : "@p");
                                        changed(true);
                                    })
                            .build();
            rows.add(
                    CommandEditorRows.field(
                            font,
                            UiText.component("Players only"),
                            UiText.component("Required by %s", slot.name()),
                            PocketStyle.AMBER,
                            "players",
                            List.of(new FormRows.Control(fix, fix.getWidth()))));
        }
    }

    private PocketList.Row optionRow(int index, SelectorDraft.Option option) {
        Filter filter = filter(option.key());
        String key = "option:" + index;
        List<FormRows.Control> controls = new ArrayList<>();
        if (filter.negatable()) {
            Button not =
                    PocketStyle.button(
                                    UiText.component("Not"),
                                    button -> {
                                        var current = draft.options().get(index);
                                        update(index, current.value(), !current.negated());
                                        changed(true);
                                    })
                            .toggle()
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    "Exclude targets that match, instead of requiring a match.")))
                            .createNarration(
                                    narration ->
                                            UiText.component(
                                                    option.negated()
                                                            ? "Not: on. Matching targets are excluded"
                                                            : "Not: off. Matching targets are required"))
                            .build();
            PocketStyle.selected(not, option::negated);
            controls.add(new FormRows.Control(not, 32));
        }
        String label = UiText.text(filter.label());
        switch (filter.shape()) {
            case RANGE -> {
                String[] bounds = CommandText.splitRange(option.value());
                EditBox[] fields = new EditBox[2];
                fields[0] = field(UiText.format("%s minimum", label), bounds[0], null);
                fields[1] = field(UiText.format("%s maximum", label), bounds[1], null);
                fields[0].setHint(UiText.component("Min"));
                fields[1].setHint(UiText.component("Max"));
                for (EditBox field : fields)
                    field.setResponder(
                            value -> {
                                update(
                                        index,
                                        CommandText.range(
                                                fields[0].getValue(), fields[1].getValue()),
                                        draft.options().get(index).negated());
                                changed(false);
                            });
                controls.add(FormRows.Control.flex(fields[0]));
                controls.add(FormRows.Control.flex(fields[1]));
            }
            case SORT, GAMEMODE -> {
                List<String> values = filter.shape() == Shape.SORT ? SORTS : GAME_MODES;
                String current =
                        values.stream()
                                .filter(
                                        value ->
                                                value.toLowerCase(Locale.ROOT)
                                                        .equals(option.value()))
                                .findFirst()
                                .orElse(option.value());
                Button dropdown =
                        CategoryDropdownScreen.button(
                                this,
                                filter.label(),
                                values,
                                current,
                                value -> {
                                    update(
                                            index,
                                            value.toLowerCase(Locale.ROOT),
                                            draft.options().get(index).negated());
                                    focusKey = key;
                                },
                                0,
                                0,
                                100);
                controls.add(FormRows.Control.flex(dropdown));
            }
            case TYPE -> {
                // The type shows with its icon; tags (#skeletons) show as written.
                var type =
                        Identifier.tryParse(option.value()) == null
                                ? null
                                : BuiltInRegistries.ENTITY_TYPE
                                        .getOptional(Identifier.tryParse(option.value()))
                                        .orElse(null);
                Button choose =
                        FormRows.entryButton(
                                () ->
                                        type == null
                                                ? ItemStack.EMPTY
                                                : CommandChoices.entityIcon(type),
                                () ->
                                        type == null
                                                ? Component.literal(option.value())
                                                : type.getDescription(),
                                button ->
                                        pick(
                                                UiText.component("Choose an entity type"),
                                                CommandChoices.entityTypes(
                                                        minecraft.player.connection
                                                                .registryAccess(),
                                                        true),
                                                index));
                controls.add(FormRows.Control.flex(choose));
            }
            default -> {
                String shown =
                        filter.shape() == Shape.NAME
                                ? CommandText.unquote(option.value())
                                : option.value();
                EditBox field =
                        field(
                                label,
                                shown,
                                value -> {
                                    update(
                                            index,
                                            filter.shape() == Shape.NAME
                                                    ? value.isEmpty()
                                                            ? ""
                                                            : CommandText.quoteIfNeeded(value)
                                                    : value.strip(),
                                            draft.options().get(index).negated());
                                    changed(false);
                                });
                controls.add(FormRows.Control.flex(field));
                Button helper = helper(filter, index);
                if (helper != null) controls.add(new FormRows.Control(helper, 64));
            }
        }
        Button remove =
                PocketStyle.button(
                                UiText.component("×"),
                                button -> {
                                    draft.remove(index);
                                    changed(true);
                                })
                        .quiet()
                        .tooltip(Tooltip.create(UiText.component("Remove this filter.")))
                        .createNarration(narration -> UiText.component("Remove %s filter", label))
                        .build();
        controls.add(new FormRows.Control(remove, PocketStyle.CONTROL_HEIGHT));
        var row =
                CommandEditorRows.field(
                        font,
                        UiText.component(filter.label()),
                        Component.literal(option.key()),
                        PocketStyle.TEXT,
                        key,
                        controls);
        return row;
    }

    private Button helper(Filter filter, int index) {
        return switch (filter.shape()) {
            case TEAM -> {
                var teams =
                        minecraft.level == null
                                ? List.<PlayerTeam>of()
                                : List.copyOf(minecraft.level.getScoreboard().getPlayerTeams());
                if (teams.isEmpty()) yield null;
                yield PocketStyle.button(
                                UiText.component("Choose…"),
                                button ->
                                        pick(
                                                UiText.component("Choose a team"),
                                                CommandChoices.teams(teams),
                                                index))
                        .tooltip(
                                Tooltip.create(
                                        UiText.component("Pick a team this client knows about.")))
                        .build();
            }
            case POSITION ->
                    PocketStyle.button(
                                    UiText.component("Here"),
                                    button -> {
                                        BlockPos pos = minecraft.player.blockPosition();
                                        int value =
                                                switch (filter.key()) {
                                                    case "x" -> pos.getX();
                                                    case "y" -> pos.getY();
                                                    default -> pos.getZ();
                                                };
                                        update(index, Integer.toString(value), false);
                                        changed(true);
                                    })
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component("Use your current block position.")))
                            .build();
            default -> null;
        };
    }

    private void pick(Component title, List<CommandChoices.Choice> choices, int index) {
        var option = draft.options().get(index);
        minecraft.gui.setScreen(
                new CommandValuePickerScreen(
                        this,
                        title,
                        choices,
                        option.value(),
                        true,
                        value -> {
                            boolean negated = option.negated();
                            if (value.startsWith("!")) {
                                negated = true;
                                value = value.substring(1);
                            }
                            update(index, value, negated);
                            focusKey = "option:" + index;
                        }));
    }

    private void chooseFilter() {
        List<CommandChoices.Choice> choices = new ArrayList<>();
        for (Filter filter : FILTERS)
            choices.add(
                    new CommandChoices.Choice(
                            filter.key(),
                            UiText.component(filter.label()),
                            ItemStack.EMPTY,
                            UiText.component(filter.help())));
        minecraft.gui.setScreen(
                new CommandValuePickerScreen(
                        this,
                        UiText.component("Add a filter"),
                        choices,
                        "",
                        false,
                        this::addFilter));
    }

    private void addFilter(String key) {
        if (key.equals("type")) {
            minecraft.gui.setScreen(
                    new CommandValuePickerScreen(
                            this,
                            UiText.component("Choose an entity type"),
                            CommandChoices.entityTypes(
                                    minecraft.player.connection.registryAccess(), true),
                            "",
                            true,
                            chosen -> {
                                boolean negated = chosen.startsWith("!");
                                draft.add(
                                        new SelectorDraft.Option(
                                                "type",
                                                negated,
                                                negated ? chosen.substring(1) : chosen));
                                focusKey = "option:" + (draft.options().size() - 1);
                            }));
            return;
        }
        String value =
                switch (key) {
                    case "distance" -> "..10";
                    case "limit", "dx", "dy", "dz" -> "1";
                    case "sort" -> "nearest";
                    case "gamemode" -> "survival";
                    case "level" -> "1..";
                    case "x_rotation", "y_rotation" -> "-45..45";
                    case "nbt", "scores", "advancements" -> "{}";
                    case "x" -> Integer.toString(minecraft.player.blockPosition().getX());
                    case "y" -> Integer.toString(minecraft.player.blockPosition().getY());
                    case "z" -> Integer.toString(minecraft.player.blockPosition().getZ());
                    default -> "";
                };
        draft.add(new SelectorDraft.Option(key, false, value));
        focusKey = "option:" + (draft.options().size() - 1);
    }

    private void chooseHead(String head) {
        if (draft == null || !draft.usesSelector()) draft = new SelectorDraft(head);
        else draft.setHead(head);
        changed(true);
    }

    private void update(int index, String value, boolean negated) {
        if (draft == null || index >= draft.options().size()) return;
        var option = draft.options().get(index);
        draft.set(index, new SelectorDraft.Option(option.key(), negated, value));
    }

    private Filter filter(String key) {
        return FILTERS.stream()
                .filter(filter -> filter.key().equals(key))
                .findFirst()
                .orElse(
                        new Filter(
                                key,
                                key,
                                UiText.mark("A filter added by a mod or datapack."),
                                true,
                                Shape.TEXT));
    }

    private EditBox field(String label, String value, Consumer<String> responder) {
        EditBox field =
                new PocketEditBox(
                        font, 0, 0, 100, PocketStyle.CONTROL_HEIGHT, Component.literal(label));
        field.setMaxLength(32500);
        field.setValue(value);
        field.moveCursorToStart(false);
        if (responder != null) field.setResponder(responder);
        return field;
    }

    private EditBox focusedField() {
        if (form == null || getFocused() != form || form.getFocused() == null) return null;
        return form.getFocused().getFocused() instanceof EditBox field ? field : null;
    }

    /** Structural edits rebuild the form; typing only re-checks so the caret stays put. */
    private void changed(boolean structure) {
        if (structure) rebuild();
        else validate();
    }

    private void validate() {
        String text = text();
        Component error = slot.check(text);
        use.active = error == null;
        use.setTooltip(error == null ? null : Tooltip.create(error));
        feedback.setMessage(error == null ? Component.empty() : error);
        feedback.visible = error != null;
        int top = 24, bottom = height - 30;
        int feedbackHeight = feedback.visible ? 32 : 0;
        if (wide) {
            matchesY = top;
            matchesHeight = bottom - top;
            int formBottom = bottom - (feedback.visible ? feedbackHeight + 4 : 0);
            form.setHeight(Math.max(30, formBottom - top));
            feedback.setRectangle(formWidth, 32, left, formBottom + 4);
        } else {
            matchesHeight = Math.min(110, (bottom - top) / 3);
            matchesY = bottom - matchesHeight;
            int formBottom = matchesY - 6 - (feedback.visible ? feedbackHeight + 4 : 0);
            form.setHeight(Math.max(30, formBottom - top));
            feedback.setRectangle(formWidth, 32, left, formBottom + 4);
        }
        matchList.updateSizeAndPosition(
                matchesWidth, Math.max(20, matchesHeight - 32), matchesX, matchesY + 30);
        preview.setRectangle(matchesWidth, 30, matchesX, matchesY);
        updatePreviewText();
    }

    @Override
    public void tick() {
        focusKey = null;
        if (minecraft.player == null) {
            onClose();
            return;
        }
        if (pending != null && pending.isDone()) {
            matches = pending.isCompletedExceptionally() ? null : pending.join();
            pending = null;
            updatePreviewText();
        }
        String text = text();
        if (++previewAge >= 20) {
            previewAge = 0;
            previewed = null;
        }
        if (pending == null && !text.equals(previewed)) {
            previewed = text;
            if (draft != null && SelectorDraft.parse(text).isPresent() && !text.isEmpty()) {
                pending = SelectorMatches.find(minecraft, draft.copy());
            } else {
                matches = null;
                updatePreviewText();
            }
        }
    }

    private Component summary() {
        if (matches == null)
            return previewed == null || pending != null
                    ? UiText.component("Checking who this targets…")
                    : UiText.component("Pocket cannot tell who this targets.");
        if (matches.error() != null) return matches.error();
        String where =
                matches.exact()
                        ? UiText.text("from your position")
                        : UiText.text("among entities loaded on this client");
        Component count =
                matches.total() == 0
                        ? UiText.component("No targets %s right now.", where)
                        : matches.total() == 1
                                ? UiText.component("1 target %s.", where)
                                : UiText.component("%s targets %s.", matches.total(), where);
        if (matches.ignored().isEmpty()) return count;
        return UiText.component(
                "%s Not checked here: %s (server only).",
                count, String.join(", ", matches.ignored()));
    }

    private void updatePreviewText() {
        listMatches();
        if (preview == null) return;
        List<String> names = new ArrayList<>();
        if (matches != null)
            for (var match : matches.matches())
                names.add(
                        UiText.format(
                                "%s, %s blocks away",
                                match.name().getString(),
                                String.format(Locale.ROOT, "%.1f", match.distance())));
        preview.setMessage(
                UiText.component(
                        "Targets %s. %s %s",
                        text(), summary(), String.join("; ", names.stream().limit(12).toList())));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && focusedField() != null) {
            rebuild();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left - 8, 0, panelWidth);
        PocketStyle.panel(graphics, matchesX, matchesY, matchesWidth, matchesHeight);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        int x = matchesX + 6, width = matchesWidth - 12;
        int[] colors = CommandColors.forClient("tp " + text());
        String selector = PocketStyle.fit(font, text(), width);
        for (int i = 0, cursor = x; i < selector.length(); i++) {
            String letter = String.valueOf(selector.charAt(i));
            int index = Math.min(colors.length - 1, i + 3);
            graphics.text(
                    font,
                    letter,
                    cursor,
                    matchesY + 6,
                    index >= 0 && index < colors.length ? colors[index] : PocketStyle.TEXT,
                    false);
            cursor += font.width(letter);
        }
        int color =
                matches == null
                        ? PocketStyle.MUTED
                        : matches.error() != null
                                ? PocketStyle.RED
                                : matches.total() == 0 ? PocketStyle.AMBER : PocketStyle.MUTED;
        graphics.text(
                font,
                PocketStyle.fit(font, summary().getString(), width),
                x,
                matchesY + 18,
                color,
                false);
        graphics.fill(
                matchesX + 1,
                matchesY + 29,
                matchesX + matchesWidth - 1,
                matchesY + 30,
                PocketStyle.LINE);
    }

    /** Fills the list of matches; each row targets exactly that entity when clicked. */
    private void listMatches() {
        if (matchList == null) return;
        String key =
                matches == null
                        ? ""
                        : matches.matches().stream()
                                .map(
                                        match ->
                                                match.reference()
                                                        + "@"
                                                        + Math.round(match.distance()))
                                .reduce("", String::concat);
        if (key.equals(listed)) return;
        listed = key;
        List<PocketList.Row> rows = new ArrayList<>();
        if (matches != null)
            for (var match : matches.matches()) {
                Button button = new MatchButton(match);
                rows.add(
                        new PocketList.Row(
                                        21,
                                        List.of(button),
                                        row ->
                                                button.setRectangle(
                                                        row.getWidth(), 20, row.getX(), row.getY()),
                                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                                .withFocusKey(match.reference()));
            }
        double scroll = matchList.scrollAmount();
        matchList.populate(rows);
        matchList.setScrollAmount(scroll);
    }

    /** Targets one entity by name or UUID, so the command affects exactly it. */
    private void targetExactly(SelectorMatches.Match match) {
        if (ArgumentKind.playersOnly(slot.type()) && match.type() != EntityTypes.PLAYER) return;
        draft = new SelectorDraft(match.reference());
        focusKey = "name";
        changed(true);
    }

    private final class MatchButton extends PocketButton {
        private final SelectorMatches.Match match;

        MatchButton(SelectorMatches.Match match) {
            super(
                    0,
                    0,
                    100,
                    20,
                    match.name(),
                    button -> targetExactly(match),
                    narration ->
                            UiText.component(
                                    "Target only %s, %s blocks away",
                                    match.name(),
                                    String.format(Locale.ROOT, "%.0f", match.distance())));
            this.match = match;
            boolean allowed =
                    !ArgumentKind.playersOnly(slot.type()) || match.type() == EntityTypes.PLAYER;
            active = allowed;
            setTooltip(
                    Tooltip.create(
                            UiText.component(
                                    "Target only this one (%s). At %s, %s, %s.",
                                    match.reference(),
                                    String.format(Locale.ROOT, "%.1f", match.position().x),
                                    String.format(Locale.ROOT, "%.1f", match.position().y),
                                    String.format(Locale.ROOT, "%.1f", match.position().z))));
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            boolean exactly =
                    draft != null
                            && !draft.usesSelector()
                            && draft.head().equals(match.reference());
            boolean hover = active && (isHovered() || keyboardFocused());
            PocketStyle.row(graphics, getX(), getY(), getWidth(), getHeight(), hover, exactly);
            if (keyboardFocused())
                graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
            CommandEditorRows.icon(
                    graphics, CommandChoices.entityIcon(match.type()), 0, getX() + 5, getY() + 2);
            String distance = String.format(Locale.ROOT, "%.0f m", match.distance());
            int distanceWidth = font.width(distance);
            graphics.text(
                    font,
                    PocketStyle.fit(
                            font, match.name().getString(), getWidth() - 34 - distanceWidth),
                    getX() + 26,
                    getY() + 6,
                    active ? PocketStyle.TEXT : PocketStyle.FAINT,
                    false);
            graphics.text(
                    font,
                    distance,
                    getRight() - 6 - distanceWidth,
                    getY() + 6,
                    PocketStyle.MUTED,
                    false);
        }
    }

    private void finish() {
        validate();
        if (!use.active) return;
        accept.accept(text());
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
