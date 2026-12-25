package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Searchable single choice with icons; suggestions may arrive later from the server. */
final class CommandValuePickerScreen extends Screen {
    private final Screen parent;
    private final CompletableFuture<List<CommandChoices.Choice>> source;
    private final String current;
    private final boolean allowTyped;
    private final Consumer<String> accept;
    private List<CommandChoices.Choice> choices;
    private List<CommandChoices.Choice> visible = List.of();
    private String query = "";
    private EditBox search;
    private PocketList list;
    private Button useTyped;
    private boolean icons, described;
    private static final int ROW = 20, DESCRIBED_ROW = 30;

    /** A choice with a description beyond its name and ID gets a second line for it. */
    private static boolean described(CommandChoices.Choice choice) {
        String detail = choice.detail().getString();
        return !detail.isEmpty()
                && !detail.equals(choice.value())
                && FormRows.useful(choice.name(), choice.detail())
                && detail.length() > 24;
    }

    private int left, panelWidth;

    CommandValuePickerScreen(
            Screen parent,
            Component title,
            CompletableFuture<List<CommandChoices.Choice>> choices,
            String current,
            boolean allowTyped,
            Consumer<String> accept) {
        super(title);
        this.parent = parent;
        this.source = choices;
        this.current = current;
        this.allowTyped = allowTyped;
        this.accept = accept;
    }

    CommandValuePickerScreen(
            Screen parent,
            Component title,
            List<CommandChoices.Choice> choices,
            String current,
            boolean allowTyped,
            Consumer<String> accept) {
        this(
                parent,
                title,
                CompletableFuture.completedFuture(choices),
                current,
                allowTyped,
                accept);
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 20, 600);
        left = (width - panelWidth) / 2;
        double scroll = list == null ? 0 : list.scrollAmount();
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 8,
                                35,
                                panelWidth - 40,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Search choices")));
        search.setMaxLength(32500);
        search.setHint(UiText.component("Search names or IDs…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    populate(false);
                });
        addRenderableWidget(new SearchClearButton(search));
        list =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                left + 8,
                                61,
                                panelWidth - 16,
                                Math.max(34, height - 100)));
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(left + 8, height - 31, 80, PocketStyle.CONTROL_HEIGHT)
                        .build());
        if (allowTyped)
            useTyped =
                    addRenderableWidget(
                            PocketStyle.button(
                                            UiText.component("Use typed value"),
                                            button -> choose(query.strip()))
                                    .bounds(
                                            left + panelWidth - 128,
                                            height - 31,
                                            120,
                                            PocketStyle.CONTROL_HEIGHT)
                                    .tooltip(
                                            Tooltip.create(
                                                    UiText.component(
                                                            "Use the search text as the value, even when it is not listed.")))
                                    .build());
        if (source.isDone()) choices = source.getNow(List.of());
        populate(true);
        list.setScrollAmount(scroll);
        setInitialFocus(search);
    }

    @Override
    public void tick() {
        if (choices == null && source.isDone()) {
            choices = source.isCompletedExceptionally() ? List.of() : source.join();
            populate(true);
        }
    }

    private void populate(boolean preserveScroll) {
        if (list == null) return;
        double scroll = preserveScroll ? list.scrollAmount() : 0;
        visible =
                choices == null
                        ? List.of()
                        : choices.stream()
                                .filter(choice -> PocketSearch.matches(query, choice.searchText()))
                                .toList();
        List<PocketList.Row> rows = new ArrayList<>();
        // Leave room for icons only when some choice has one.
        icons =
                visible.stream()
                        .anyMatch(choice -> !choice.icon().isEmpty() || choice.swatch() != 0);
        described = visible.stream().anyMatch(CommandValuePickerScreen::described);
        int rowHeight = described ? DESCRIBED_ROW : ROW;
        String group = null;
        for (var choice : visible) {
            if (query.isBlank()
                    && !choice.group().getString().isEmpty()
                    && !choice.group().getString().equals(group)) {
                group = choice.group().getString();
                rows.add(PocketList.section(font, choice.group()));
            }
            Button button = new ChoiceButton(choice);
            rows.add(
                    new PocketList.Row(
                                    rowHeight + 1,
                                    List.of(button),
                                    row ->
                                            button.setRectangle(
                                                    row.getWidth(),
                                                    rowHeight,
                                                    row.getX(),
                                                    row.getY()),
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                            .withFocusKey(choice.value()));
        }
        list.populate(rows);
        list.setScrollAmount(scroll);
        if (useTyped != null) useTyped.active = !query.isBlank();
    }

    private void choose(String value) {
        if (value.isEmpty()) return;
        accept.accept(value);
        if (minecraft.gui.screen() == this) minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && search.isFocused()) {
            if (!visible.isEmpty()) choose(visible.getFirst().value());
            else if (allowTyped) choose(query.strip());
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left, 6, panelWidth);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (visible.isEmpty()) {
            Component empty =
                    choices == null
                            ? UiText.component("Loading suggestions…")
                            : choices.isEmpty()
                                    ? allowTyped
                                            ? UiText.component(
                                                    "No suggestions for this value. Type it in the search box and choose Use typed value.")
                                            : UiText.component("No suggestions for this value.")
                                    : UiText.component("Nothing matches your search.");
            var lines = font.split(empty, list.getWidth() - 24);
            for (int i = 0; i < lines.size() && i * 11 + 20 < list.getHeight(); i++)
                graphics.text(
                        font,
                        lines.get(i),
                        list.getX() + 10,
                        list.getY() + 10 + i * 11,
                        PocketStyle.MUTED,
                        false);
        }
        if (choices != null) {
            String count =
                    UiText.format(visible.size() == 1 ? "%s choice" : "%s choices", visible.size());
            int right = useTyped == null ? left + panelWidth - 8 : useTyped.getX() - 8;
            graphics.text(
                    font,
                    PocketStyle.fit(font, count, Math.max(0, right - left - 104)),
                    left + 96,
                    height - 24,
                    PocketStyle.MUTED,
                    false);
        }
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    private final class ChoiceButton extends Button {
        private final CommandChoices.Choice choice;

        ChoiceButton(CommandChoices.Choice choice) {
            super(
                    0,
                    0,
                    100,
                    28,
                    choice.name(),
                    button -> choose(choice.value()),
                    narration ->
                            UiText.component(
                                    "%s, %s", choice.name(), Component.literal(choice.value())));
            this.choice = choice;
            // A description too long for its line shows in full on hover.
            if (described(choice)
                    && font.width(choice.detail())
                            > Math.min(CommandValuePickerScreen.this.width, 600) - 60)
                setTooltip(Tooltip.create(choice.detail()));
        }

        /**
         * One line: icon, name, then what it is in quieter text on the right. The current value is
         * marked with the signal bar rather than a checkbox, since only one can be chosen.
         */
        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            boolean selected = choice.value().equals(current);
            boolean keyboard = isFocused() && minecraft.getLastInputType().isKeyboard();
            boolean hover = isHovered() || keyboard;
            if (selected) {
                graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.SIGNAL_TINT);
                graphics.fill(getX(), getY(), getX() + 2, getBottom(), PocketStyle.SIGNAL);
            } else if (hover)
                graphics.fill(getX(), getY(), getRight(), getBottom(), PocketStyle.HOVER_WASH);
            if (keyboard)
                graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
            int textX = getX() + 7;
            boolean twoLines = described;
            int textY = getY() + (twoLines ? 5 : (getHeight() - 8) / 2);
            if (icons) {
                if (!choice.icon().isEmpty() || choice.swatch() != 0)
                    CommandEditorRows.icon(
                            graphics,
                            choice.icon(),
                            choice.swatch(),
                            getX() + 6,
                            getY() + (getHeight() - 16) / 2);
                textX = getX() + 28;
            }
            // Line one: the name, and its ID on the right when the name hides it.
            String id =
                    FormRows.useful(choice.name(), Component.literal(choice.value()))
                            ? choice.value()
                            : "";
            if (!described(choice) && id.isEmpty()) id = detail();
            int idWidth = id.isEmpty() ? 0 : Math.min(font.width(id), (getRight() - textX) / 2);
            String name =
                    PocketStyle.fit(
                            font,
                            choice.name().getString(),
                            getRight() - textX - 8 - (idWidth > 0 ? idWidth + 12 : 0));
            graphics.text(
                    font,
                    name,
                    textX,
                    textY,
                    selected ? PocketStyle.SIGNAL : PocketStyle.TEXT,
                    false);
            if (idWidth > 0)
                graphics.text(
                        font,
                        PocketStyle.fit(font, id, idWidth),
                        getRight() - 7 - idWidth,
                        textY,
                        PocketStyle.MUTED,
                        false);
            // Line two: what it does.
            if (twoLines && described(choice))
                graphics.text(
                        font,
                        PocketStyle.fit(font, choice.detail().getString(), getRight() - textX - 8),
                        textX,
                        textY + 11,
                        PocketStyle.MUTED,
                        false);
        }

        /** The ID (or description) when it says more than the name does. */
        private String detail() {
            String detail = choice.detail().getString();
            if (detail.isEmpty()) detail = choice.value();
            return FormRows.useful(choice.name(), Component.literal(detail)) ? detail : "";
        }
    }
}
