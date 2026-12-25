package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.BlockScanner.SavedScan;
import io.github.oqydhygf.pocket.client.scan.BlockScanner.ScanId;
import io.github.oqydhygf.pocket.client.scan.ScanCommand;
import io.github.oqydhygf.pocket.config.PocketSettings;
import io.github.oqydhygf.pocket.config.Setting;
import io.github.oqydhygf.pocket.scan.ScanPersistence;
import io.github.oqydhygf.pocket.text.UiText;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** A search library with an overview and per-block colors for each individual scan. */
public final class SavedScansScreen extends Screen {
    private static final int ACCENT = PocketStyle.SIGNAL;
    private static final int PENDING = PocketStyle.AMBER;
    private final Screen parent;
    private final BlockScanner scanner;
    private final PocketSettings settings;
    private PocketList list;
    private PocketList details;
    private EditBox search;
    private SearchClearButton clearSearch;
    private Button create, retry, back;
    private ScanId selected;

    /** Deleting and clearing cannot be undone, so they take a second click within a few seconds. */
    private String confirming;

    private int confirmUntil;
    private ScanId copiedScan;
    private int copiedUntil;
    private List<SavedScan> scans = List.of();
    private String query = "";
    private boolean wide;
    private int left, panelWidth, listWidth, detailLeft, detailWidth, ticks, footerTextRight;

    public SavedScansScreen(Screen parent, BlockScanner scanner, PocketSettings settings) {
        super(UiText.component("Saved scans"));
        this.parent = parent;
        this.scanner = scanner;
        this.settings = settings;
    }

    @Override
    public void added() {
        if (parent instanceof PocketSettingsScreen settings) settings.remember(this);
    }

    @Override
    protected void init() {
        double scroll = list == null ? 0 : list.scrollAmount();
        double detailScroll = details == null ? 0 : details.scrollAmount();
        AppTabs.add(this::addRenderableWidget, AppTabs.Tab.SCANS, parent);
        panelWidth = Math.min(width - 16, 900);
        left = (width - panelWidth) / 2;
        wide = panelWidth >= 400;
        listWidth = wide ? Math.min(280, panelWidth * 3 / 8) : panelWidth;
        detailLeft = wide ? left + listWidth + 8 : left;
        detailWidth = wide ? panelWidth - listWidth - 8 : panelWidth;
        int top = PocketStyle.CONTENT_TOP, bottom = height - 30;
        create =
                PocketStyle.button(
                                UiText.component("Create scan"),
                                button ->
                                        minecraft.gui.setScreen(
                                                new CreateScanScreen(
                                                        this, scanner, PocketClient.scanPresets())))
                        .primary()
                        .build();
        Button presets =
                PocketStyle.button(
                                UiText.component("Presets"),
                                button ->
                                        minecraft.gui.setScreen(
                                                new ScanPresetsScreen(
                                                        this, PocketClient.scanPresets())))
                        .build();
        search =
                addRenderableWidget(
                        new PocketEditBox(
                                font,
                                left + 4,
                                top + 4,
                                listWidth - 8 - 22,
                                PocketStyle.CONTROL_HEIGHT,
                                UiText.component("Search saved scans")));
        search.setMaxLength(100);
        search.setHint(UiText.component("Find a scan…"));
        search.setValue(query);
        search.setResponder(
                value -> {
                    query = value;
                    populate(false);
                });
        clearSearch = addRenderableWidget(new SearchClearButton(search));
        back =
                addRenderableWidget(
                        PocketStyle.button(
                                        UiText.component("Back to scans"),
                                        button -> {
                                            selected = null;
                                            confirming = null;
                                            copiedScan = null;
                                            populate(true);
                                            setFocused(search);
                                        })
                                .bounds(left + 4, top + 4, 100, PocketStyle.CONTROL_HEIGHT)
                                .build());
        list =
                addRenderableWidget(
                        new PocketList(
                                        minecraft,
                                        left,
                                        top + 26,
                                        listWidth,
                                        Math.max(40, bottom - top - 28))
                                .unframed());
        details =
                addRenderableWidget(
                        new PocketList(
                                        minecraft,
                                        detailLeft,
                                        wide ? top + 2 : top + 26,
                                        detailWidth,
                                        Math.max(40, bottom - top - (wide ? 4 : 28)))
                                .unframed());
        retry =
                PocketStyle.button(
                                UiText.component("Retry save"),
                                button -> scanner.retrySave(minecraft))
                        .build();
        Button done = PocketStyle.button(UiText.component("Done"), button -> onClose()).build();
        // Footer actions, right-aligned: the main one sits beside Done.
        int x = left + panelWidth;
        for (Button button : List.of(done, create, presets, retry)) {
            x -= button.getWidth();
            button.setPosition(x, height - 24);
            addRenderableWidget(button);
            x -= PocketStyle.GAP;
        }
        footerTextRight = x;
        refresh();
        list.setScrollAmount(scroll);
        details.setScrollAmount(detailScroll);
    }

    void scanCreated(ScanId id) {
        selected = id;
        query = "";
        if (list != null) list.setScrollAmount(0);
        if (details != null) details.setScrollAmount(0);
    }

    private void refresh() {
        List<SavedScan> current = scanner.savedScans(minecraft);
        if (selected != null && current.stream().noneMatch(scan -> scan.id().equals(selected))) {
            selected = null;
            copiedScan = null;
        }
        boolean changed = !current.equals(scans);
        scans = current;
        if (changed || list.children().isEmpty()) populate(true);
        updateControls();
    }

    private void populate(boolean preserveScroll) {
        if (list == null) return;
        double scroll = preserveScroll ? list.scrollAmount() : 0;
        List<PocketList.Row> rows = new ArrayList<>();
        for (SavedScan scan : scans) {
            if (!PocketSearch.matches(
                    query,
                    name(scan).getString()
                            + " "
                            + scan.query()
                            + " "
                            + scan.dimension()
                            + " "
                            + String.join(" ", scan.blocks().keySet()))) continue;
            Button select = new ScanButton(scan);
            rows.add(
                    new PocketList.Row(
                                    42,
                                    List.of(select),
                                    row -> {
                                        select.setX(row.getX());
                                        select.setY(row.getY() + 1);
                                        select.setWidth(row.getWidth());
                                    },
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                            .withFocusKey(scan.id()));
        }
        list.populate(rows);
        list.setScrollAmount(scroll);
        populateDetails();
        updateControls();
    }

    private final class ScanButton extends PocketButton {
        private final SavedScan scan;
        private final ItemStack icon;

        ScanButton(SavedScan scan) {
            super(
                    0,
                    0,
                    100,
                    40,
                    name(scan),
                    button -> {
                        if (!Objects.equals(selected, scan.id())) copiedScan = null;
                        selected = scan.id();
                        confirming = null;
                        details.setScrollAmount(0);
                        populateDetails();
                        updateControls();
                        if (!wide) SavedScansScreen.this.setFocused(details);
                    },
                    DEFAULT_NARRATION);
            this.scan = scan;
            icon =
                    scan.blocks().keySet().stream()
                            .sorted()
                            .map(SavedScansScreen::icon)
                            .filter(stack -> !stack.isEmpty())
                            .findFirst()
                            .orElse(ItemStack.EMPTY);
            setTooltip(
                    Tooltip.create(
                            Component.literal(
                                    scan.query()
                                            + "\n"
                                            + scan.dimension()
                                            + "\n"
                                            + UiText.format(
                                                    "Start: %s, %s, %s",
                                                    scan.bounds().minX(),
                                                    scan.bounds().minY(),
                                                    scan.bounds().minZ())
                                            + "\n"
                                            + UiText.format(
                                                    "End: %s, %s, %s",
                                                    scan.bounds().maxX(),
                                                    scan.bounds().maxY(),
                                                    scan.bounds().maxZ())
                                            + "\n"
                                            + status(scan))));
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            boolean chosen = Objects.equals(selected, scan.id());
            int x = getX(), y = getY(), w = getWidth();
            PocketStyle.row(graphics, x, y, w, getHeight(), isHovered(), chosen);
            if (keyboardFocused()) graphics.outline(x, y, w, getHeight(), PocketStyle.SIGNAL);
            if (!icon.isEmpty()) graphics.item(icon, x + 7, y + 12);
            int textX = icon.isEmpty() ? x + 8 : x + 30;
            graphics.text(
                    font,
                    PocketStyle.fit(font, getMessage().getString(), x + w - textX - 6),
                    textX,
                    y + 5,
                    PocketStyle.TEXT,
                    false);
            graphics.text(
                    font,
                    PocketStyle.fit(font, status(scan), x + w - textX - 6),
                    textX,
                    y + 16,
                    unfinished(scan) ? PENDING : PocketStyle.MUTED,
                    false);
            graphics.text(
                    font,
                    PocketStyle.fit(
                            font, MapScreen.dimensionName(scan.dimension()), x + w - textX - 6),
                    textX,
                    y + 27,
                    PocketStyle.MUTED,
                    false);
        }
    }

    private void populateDetails() {
        if (details == null) return;
        double scroll = details.scrollAmount();
        List<PocketList.Row> rows = new ArrayList<>();
        SavedScan scan =
                scans.stream()
                        .filter(value -> Objects.equals(value.id(), selected))
                        .findFirst()
                        .orElse(null);
        if (scan != null) {
            rows.add(header(scan));
            var b = scan.bounds();
            rows.add(
                    infoRow(
                            UiText.text("Start"),
                            b.minX() + ", " + b.minY() + ", " + b.minZ(),
                            UiText.format("Start: %s, %s, %s", b.minX(), b.minY(), b.minZ())));
            rows.add(
                    infoRow(
                            UiText.text("End"),
                            b.maxX() + ", " + b.maxY() + ", " + b.maxZ(),
                            UiText.format("End: %s, %s, %s", b.maxX(), b.maxY(), b.maxZ())));
            long sizeX = (long) b.maxX() - b.minX() + 1,
                    sizeY = (long) b.maxY() - b.minY() + 1,
                    sizeZ = (long) b.maxZ() - b.minZ() + 1;
            rows.add(
                    infoRow(
                            UiText.text("Size"),
                            sizeX + " × " + sizeY + " × " + sizeZ,
                            UiText.format("Size: %s × %s × %s blocks", sizeX, sizeY, sizeZ)));
            rows.add(
                    infoRow(
                            UiText.text("Search"),
                            scan.query(),
                            UiText.format("Search: %s", scan.query())));
            if (scan.createdAt() > 0) {
                String created =
                        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                                .withZone(ZoneId.systemDefault())
                                .format(Instant.ofEpochMilli(scan.createdAt()));
                rows.add(
                        infoRow(
                                UiText.text("Created"),
                                created,
                                UiText.format("Created: %s", created)));
            }
            rows.add(areaColorRow(scan));
            int rowWidth = Math.max(80, details.getRowWidth());
            Component showAreaText = UiText.component("Show area");
            Component hideAreaText = UiText.component("Hide area");
            int areaWidth =
                    Math.min(
                            rowWidth,
                            Math.max(
                                    76,
                                    Math.max(font.width(showAreaText), font.width(hideAreaText))
                                            + 14));
            Button area =
                    PocketStyle.button(
                                    scan.areaVisible() ? hideAreaText : showAreaText,
                                    button -> {
                                        confirming = null;
                                        scanner.setAreaVisible(
                                                minecraft, scan.id(), !scan.areaVisible());
                                        refresh();
                                    })
                            .bounds(0, 0, areaWidth, PocketStyle.CONTROL_HEIGHT)
                            .toggle()
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    scan.areaVisible()
                                                            ? "Hide this scan's area outline in the world."
                                                            : "Outline this scan's area in the world.")))
                            .build();
            PocketStyle.selected(area, scan::areaVisible);
            Component showMapText = UiText.component("Show on map");
            Component hideMapText = UiText.component("Hide on map");
            int mapWidth =
                    Math.min(
                            rowWidth,
                            Math.max(
                                    76,
                                    Math.max(font.width(showMapText), font.width(hideMapText))
                                            + 14));
            Button map =
                    PocketStyle.button(
                                    scan.mapVisible() ? hideMapText : showMapText,
                                    button -> {
                                        confirming = null;
                                        scanner.setMapVisible(
                                                minecraft, scan.id(), !scan.mapVisible());
                                        refresh();
                                    })
                            .bounds(0, 0, mapWidth, PocketStyle.CONTROL_HEIGHT)
                            .toggle()
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    scan.mapVisible()
                                                            ? "Hide this scan's area on the 2D map."
                                                            : "Outline this scan's area on the 2D map.")))
                            .build();
            PocketStyle.selected(map, scan::mapVisible);
            String command =
                    ScanCommand.forScan(
                            scan,
                            minecraft.level == null ? null : minecraft.level.registryAccess(),
                            PocketClient.scanPresets());
            boolean copied = Objects.equals(copiedScan, scan.id()) && ticks < copiedUntil;
            Component copyText = UiText.component("Copy command");
            Component copiedText = UiText.component("Copied");
            Component copyLabel =
                    copied
                            ? copiedText
                                    .copy()
                                    .withStyle(style -> style.withColor(PocketStyle.GREEN))
                            : copyText;
            int copyWidth =
                    Math.min(
                            rowWidth,
                            Math.max(
                                    84,
                                    Math.max(font.width(copyText), font.width(copiedText)) + 14));
            Component copyTooltip;
            if (command == null) {
                copyTooltip =
                        UiText.component(
                                "No command can match exactly the blocks left in this scan.");
            } else {
                var tip =
                        UiText.component(
                                "Copy a command to run this scan again with the same area and blocks.");
                if (command.length() <= CommandEditorScreen.CHAT_LIMIT)
                    tip = tip.append("\n").append(Component.literal(command));
                else
                    tip =
                            tip.append("\n")
                                    .append(
                                            UiText.component(
                                                    "Longer than chat allows (%s characters).",
                                                    command.length()));
                copyTooltip = tip;
            }
            Button copy =
                    PocketStyle.button(
                                    copyLabel,
                                    button -> {
                                        if (command == null) return;
                                        confirming = null;
                                        minecraft.keyboardHandler.setClipboard(command);
                                        copiedScan = scan.id();
                                        copiedUntil = ticks + 60;
                                        populateDetails();
                                    })
                            .bounds(0, 0, copyWidth, PocketStyle.CONTROL_HEIGHT)
                            .tooltip(Tooltip.create(copyTooltip))
                            .build();
            copy.active = command != null;
            String deleteAction = "delete:" + scan.id();
            boolean confirmDelete = deleteAction.equals(confirming);
            Component deleteText = UiText.component("Delete scan");
            Component confirmDeleteText = UiText.component("Confirm delete");
            Component deleteLabel = confirmDelete ? confirmDeleteText : deleteText;
            int deleteWidth = Math.min(rowWidth, Math.max(84, font.width(deleteLabel) + 14));
            int deleteMaxWidth =
                    Math.min(
                            rowWidth,
                            Math.max(
                                    84,
                                    Math.max(font.width(deleteText), font.width(confirmDeleteText))
                                            + 14));
            Button delete =
                    PocketStyle.button(
                                    deleteLabel,
                                    button -> {
                                        if (!confirm(deleteAction)) return;
                                        scanner.delete(minecraft, scan.id());
                                        selected = null;
                                        copiedScan = null;
                                        refresh();
                                    })
                            .danger()
                            .armed(() -> confirmDelete)
                            .bounds(0, 0, deleteWidth, PocketStyle.CONTROL_HEIGHT)
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    confirmDelete
                                                            ? "Click again to delete this scan. Deleted scans cannot be restored."
                                                            : "Remove this scan's highlights and cancel its pending chunks.")))
                            .build();
            addActionRows(rows, rowWidth, List.of(area, map, copy), delete, deleteMaxWidth);
            rows.add(PocketList.section(font, UiText.component("Blocks")));
            scan.blocks().entrySet().stream()
                    .sorted(
                            Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                                    .thenComparing(Map.Entry.comparingByKey()))
                    .forEach(entry -> rows.add(blockRow(scan, entry.getKey(), entry.getValue())));
        }
        details.populate(rows);
        details.setScrollAmount(scroll);
    }

    /**
     * The scan's actions, as many to a row as fit, with Delete at the right end of the last row
     * when it fits there at the wider of its labels, so arming it never moves the others.
     */
    private static void addActionRows(
            List<PocketList.Row> rows,
            int rowWidth,
            List<Button> buttons,
            Button delete,
            int deleteMaxWidth) {
        List<List<Button>> lines = new ArrayList<>();
        List<Button> line = new ArrayList<>();
        int used = 0;
        for (Button button : buttons) {
            if (!line.isEmpty() && used + 6 + button.getWidth() > rowWidth) {
                lines.add(line);
                line = new ArrayList<>();
            }
            used = line.isEmpty() ? button.getWidth() : used + 6 + button.getWidth();
            line.add(button);
        }
        boolean deleteFits = used + 6 + deleteMaxWidth <= rowWidth;
        if (deleteFits) line.add(delete);
        lines.add(line);
        for (int i = 0; i < lines.size(); i++) {
            List<Button> placed = List.copyOf(lines.get(i));
            rows.add(
                    new PocketList.Row(
                                    lines.size() == 1 ? 27 : 25,
                                    placed,
                                    row -> {
                                        int x = row.getX();
                                        for (Button button : placed) {
                                            if (button == delete) {
                                                button.setX(
                                                        row.getX()
                                                                + row.getWidth()
                                                                - button.getWidth());
                                            } else {
                                                button.setX(x);
                                                x += button.getWidth() + 6;
                                            }
                                            button.setY(row.getY() + 3);
                                        }
                                    },
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                            .withFocusKey(i == 0 ? "scan-actions" : "scan-actions-" + i));
        }
        if (!deleteFits) rows.add(actionRow(delete, "scan-actions-delete"));
    }

    private static PocketList.Row actionRow(Button button, String focusKey) {
        return new PocketList.Row(
                        25,
                        List.of(button),
                        row -> {
                            button.setX(row.getX());
                            button.setY(row.getY() + 2);
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                .withFocusKey(focusKey);
    }

    /**
     * One line per block type: icon, name, how many were found, then its color and a clear button.
     * Clearing asks for a second click, shown in solid red.
     */
    private PocketList.Row blockRow(SavedScan scan, String block, long count) {
        String name = blockName(block).getString();
        Button color =
                new ColorSwatchButton(
                        UiText.component("Color: %s", name),
                        () -> scanner.color(scan.id(), block),
                        PocketStyle.CONTROL_HEIGHT,
                        false,
                        button -> openColorPicker(scan.id(), block));
        color.setTooltip(
                Tooltip.create(
                        UiText.component(
                                "Outline color for %s: %s. Click to change it.",
                                name, Setting.colorHex(scanner.color(scan.id(), block)))));
        String clearAction = "clear:" + scan.id() + ":" + block;
        boolean confirmClear = clearAction.equals(confirming);
        Component clearLabel = confirmClear ? UiText.component("Clear") : Component.literal("×");
        Button remove =
                PocketStyle.button(
                                clearLabel,
                                button -> {
                                    if (!confirm(clearAction)) return;
                                    copiedScan = null;
                                    scanner.removeType(minecraft, scan.id(), block);
                                    refresh();
                                })
                        .danger()
                        .armed(() -> confirmClear)
                        .bounds(
                                0,
                                0,
                                confirmClear
                                        ? font.width(clearLabel) + 12
                                        : PocketStyle.CONTROL_HEIGHT,
                                PocketStyle.CONTROL_HEIGHT)
                        .createNarration(
                                ignored ->
                                        UiText.component(
                                                confirmClear
                                                        ? "Confirm clearing %s from this scan"
                                                        : "Clear %s from this scan",
                                                name))
                        .build();
        if (!confirmClear) ((PocketButton) remove).kind(PocketButton.Kind.QUIET);
        remove.setTooltip(
                Tooltip.create(
                        confirmClear
                                ? UiText.component(
                                        "Click again to remove %s from this scan. This cannot be undone.",
                                        name)
                                : UiText.component(
                                        "Remove %s and its pending matches from this scan.",
                                        name)));
        ItemStack icon = icon(block);
        String amount = String.format(Locale.ROOT, "%,d", count);
        return new PocketList.Row(
                        PocketStyle.CONTROL_HEIGHT + 3,
                        List.of(color, remove),
                        row -> {
                            int right = row.getX() + row.getWidth();
                            remove.setPosition(right - remove.getWidth(), row.getY() + 1);
                            color.setPosition(
                                    remove.getX() - PocketStyle.GAP - color.getWidth(),
                                    row.getY() + 1);
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            if (hovered)
                                graphics.fill(
                                        row.getX() - 4,
                                        row.getY() - 1,
                                        row.getX() + row.getWidth() + 3,
                                        row.getY() + row.getContentHeight(),
                                        PocketStyle.HOVER_WASH);
                            int textY = row.getY() + 6;
                            if (!icon.isEmpty())
                                graphics.item(icon, row.getX() + 1, row.getY() + 2);
                            int countX = color.getX() - 8 - font.width(amount);
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, name, countX - row.getX() - 30),
                                    row.getX() + 22,
                                    textY,
                                    PocketStyle.TEXT,
                                    false);
                            graphics.text(font, amount, countX, textY, PocketStyle.MUTED, false);
                        })
                .withFocusKey(block);
    }

    /**
     * The color of the scan's area, in game and on the map: a swatch with its hex in the value
     * column, which opens the color picker.
     */
    private PocketList.Row areaColorRow(SavedScan scan) {
        int labelWidth = 52;
        String label = UiText.text("Area");
        Button color =
                new ColorSwatchButton(
                        UiText.component("Area color"),
                        () -> scanner.areaColor(scan.id()),
                        86,
                        true,
                        button -> openAreaColorPicker(scan.id()));
        color.setTooltip(
                Tooltip.create(
                        UiText.component(
                                "Outline color of this scan's area, in game and on the map: %s. Click to change it.",
                                Setting.colorHex(scanner.areaColor(scan.id())))));
        return new PocketList.Row(
                        PocketStyle.CONTROL_HEIGHT + 3,
                        List.of(color),
                        row -> color.setPosition(row.getX() + labelWidth, row.getY() + 1),
                        (row, graphics, mouseX, mouseY, hovered, delta) ->
                                graphics.text(
                                        font,
                                        PocketStyle.fit(font, label, labelWidth - 6),
                                        row.getX(),
                                        row.getY() + 6,
                                        PocketStyle.MUTED,
                                        false))
                .withFocusKey("scan-area-color");
    }

    /** Returns true on the second click of the same action; the first click arms it. */
    private boolean confirm(String action) {
        if (action.equals(confirming)) {
            confirming = null;
            return true;
        }
        confirming = action;
        confirmUntil = ticks + 100;
        populateDetails();
        return false;
    }

    private void openColorPicker(ScanId id, String block) {
        Setting<Integer> value =
                Setting.color(
                        "scan.color", "Saved scans", "Outline color", "", settings.scanColor.get());
        openColorPicker(
                value,
                scanner.ownColor(id, block),
                scanner.color(id, block),
                settings.scanColor,
                color -> scanner.setColor(minecraft, id, block, color));
    }

    private void openAreaColorPicker(ScanId id) {
        Setting<Integer> value =
                Setting.color(
                        "scan.areaColor",
                        "Saved scans",
                        "Area color",
                        "",
                        settings.scanAreaColor.get());
        openColorPicker(
                value,
                scanner.ownAreaColor(id),
                scanner.areaColor(id),
                settings.scanAreaColor,
                color -> scanner.setAreaColor(minecraft, id, color));
    }

    /**
     * Edits a color that follows {@code setting} while it is not set: {@code own} is what is set,
     * if anything, and {@code apply} takes null to follow the setting.
     */
    private void openColorPicker(
            Setting<Integer> value,
            @Nullable Integer own,
            int shown,
            Setting<Integer> setting,
            Consumer<@Nullable Integer> apply) {
        value.edit(Setting.colorHex(shown));
        // The picker reports Cancel and Reset as changes too: back at the color it opened with,
        // the scan keeps what it had; at the setting's color, it follows the setting again.
        minecraft.gui.setScreen(
                new ColorPickerScreen(
                        this,
                        value,
                        () -> {
                            int color = value.get();
                            if (color == shown) apply.accept(own);
                            else apply.accept(color == setting.get() ? null : (Integer) color);
                        }));
    }

    /** Icon, name, progress and dimension, so the essentials read at a glance. */
    private PocketList.Row header(SavedScan scan) {
        ItemStack icon =
                scan.blocks().keySet().stream()
                        .sorted()
                        .map(SavedScansScreen::icon)
                        .filter(stack -> !stack.isEmpty())
                        .findFirst()
                        .orElse(ItemStack.EMPTY);
        String title = name(scan).getString();
        String progress = status(scan);
        String dimension = MapScreen.dimensionName(scan.dimension());
        int statusColor = unfinished(scan) ? PENDING : ACCENT;
        return new PocketList.Row(
                        44,
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int x = row.getX(), y = row.getY() + 4;
                            graphics.fill(x, y, x + 24, y + 24, PocketStyle.WELL);
                            graphics.outline(x, y, 24, 24, PocketStyle.LINE);
                            if (!icon.isEmpty()) graphics.item(icon, x + 4, y + 4);
                            int textX = x + 32, width = row.getWidth() - 32;
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, title, width),
                                    textX,
                                    y + 1,
                                    PocketStyle.TEXT,
                                    false);
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, progress, width),
                                    textX,
                                    y + 13,
                                    statusColor,
                                    false);
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, dimension, width),
                                    textX,
                                    y + 25,
                                    PocketStyle.MUTED,
                                    false);
                        })
                .withNarration(Component.literal(title + ". " + progress + ". " + dimension));
    }

    /** A muted label column and its value; long values wrap under the value column. */
    private PocketList.Row infoRow(String label, String value, String narration) {
        int labelWidth = 52;
        var lines =
                font.split(
                        Component.literal(value),
                        Math.max(20, details.getRowWidth() - labelWidth - 4));
        return new PocketList.Row(
                        lines.size() * 10 + 4,
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            graphics.text(
                                    font,
                                    PocketStyle.fit(font, label, labelWidth - 6),
                                    row.getX(),
                                    row.getY() + 2,
                                    PocketStyle.MUTED,
                                    false);
                            for (int i = 0; i < lines.size(); i++)
                                graphics.text(
                                        font,
                                        lines.get(i),
                                        row.getX() + labelWidth,
                                        row.getY() + 2 + i * 10,
                                        PocketStyle.TEXT,
                                        false);
                        })
                .withNarration(Component.literal(narration));
    }

    private static Component name(SavedScan scan) {
        if (!scan.query().contains(",")) {
            Identifier id = Identifier.tryParse(scan.query());
            if (id != null && BuiltInRegistries.BLOCK.getOptional(id).isPresent())
                return blockName(scan.query());
            return Component.literal(scan.query().replace("minecraft:", ""));
        }
        if (scan.blocks().size() == 1) return blockName(scan.blocks().keySet().iterator().next());
        return UiText.component("%s block types", scan.blocks().size());
    }

    private static Component blockName(String block) {
        Identifier id = Identifier.tryParse(block);
        return id == null
                ? Component.literal(block)
                : BuiltInRegistries.BLOCK
                        .getOptional(id)
                        .map(value -> Component.translatable(value.getDescriptionId()))
                        .orElseGet(() -> Component.literal(block));
    }

    private static ItemStack icon(String block) {
        Identifier id = Identifier.tryParse(block);
        return id == null
                ? ItemStack.EMPTY
                : BuiltInRegistries.BLOCK
                        .getOptional(id)
                        .map(value -> new ItemStack(value.asItem()))
                        .orElse(ItemStack.EMPTY);
    }

    private static String status(SavedScan scan) {
        if (scan.pendingChunks() > 0)
            return UiText.format(
                    "%s blocks · %s chunks remaining", scan.marks(), scan.pendingChunks());
        if (scan.scanning()) return UiText.text("Scanning loaded chunks…");
        if (scan.stopped()) return UiText.format("%s blocks · Stopped: storage full", scan.marks());
        return UiText.format("%s blocks · Complete", scan.marks());
    }

    private static boolean unfinished(SavedScan scan) {
        return scan.pendingChunks() > 0 || scan.scanning() || scan.stopped();
    }

    private void updateControls() {
        if (create == null) return;
        var status = scanner.checkStart(minecraft);
        create.active = status == BlockScanner.StartStatus.STARTED;
        create.setTooltip(create.active ? null : Tooltip.create(BlockScanner.startError(status)));
        list.visible = list.active = wide || selected == null;
        details.visible = details.active = wide || selected != null;
        search.visible = search.active = wide || selected == null;
        clearSearch.visible = search.visible && !query.isEmpty();
        back.visible = back.active = !wide && selected != null;
        retry.visible = retry.active = scanner.saveStatus() == ScanPersistence.Status.FAILED;
        String failure = scanner.saveFailure();
        retry.setTooltip(
                Tooltip.create(
                        failure == null
                                ? UiText.component("Retry saving changes kept in memory.")
                                : UiText.component("Changes remain in memory. %s", failure)));
    }

    public ScanId selectedScan() {
        return selected;
    }

    public String saveStatusText() {
        return UiText.text(
                switch (scanner.saveStatus()) {
                    case SAVED -> UiText.mark("Saved");
                    case UNSAVED -> UiText.mark("Unsaved changes");
                    case SAVING -> UiText.mark("Saving…");
                    case FAILED -> UiText.mark("Save failed — retry");
                });
    }

    @Override
    public void tick() {
        if (++ticks % 10 == 0) refresh();
        boolean changed = false;
        if (confirming != null && ticks >= confirmUntil) {
            confirming = null;
            changed = true;
        }
        if (copiedScan != null && ticks >= copiedUntil) {
            copiedScan = null;
            changed = true;
        }
        if (changed) populateDetails();
        updateControls();
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        AppTabs.extractBar(graphics, width);
        int top = PocketStyle.CONTENT_TOP, bottom = height - 30;
        if (list.visible) PocketStyle.panel(graphics, left, top, listWidth, bottom - top);
        if (details.visible)
            PocketStyle.panel(graphics, detailLeft, top, detailWidth, bottom - top);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        if (wide && selected == null)
            drawMessage(
                    graphics,
                    UiText.text("Select a scan to see its area, blocks and colors."),
                    detailLeft + 10,
                    PocketStyle.CONTENT_TOP + 10,
                    detailWidth - 20);
        if (list.visible && list.children().isEmpty()) {
            String empty =
                    !scanner.available(minecraft)
                            ? minecraft.level == null
                                    ? UiText.text("Join a world to manage its scans.")
                                    : UiText.text("Loading saved scans…")
                            : scans.isEmpty()
                                    ? UiText.text(
                                            "No saved scans yet. Choose Create scan to find blocks.")
                                    : UiText.text("No matching scans.");
            drawMessage(graphics, empty, left + 10, PocketStyle.CONTENT_TOP + 34, listWidth - 20);
        }
        String count =
                UiText.format(scans.size() == 1 ? "%s saved scan" : "%s saved scans", scans.size());
        int room = footerTextRight - left - 4;
        graphics.text(
                font,
                PocketStyle.fit(font, count, room),
                left,
                height - 19,
                PocketStyle.MUTED,
                false);
        if (scanner.available(minecraft)) {
            int statusX = left + font.width(count) + 10;
            if (statusX < footerTextRight - 20)
                graphics.text(
                        font,
                        PocketStyle.fit(font, saveStatusText(), footerTextRight - statusX - 4),
                        statusX,
                        height - 19,
                        scanner.saveStatus() == ScanPersistence.Status.FAILED
                                ? PocketStyle.RED
                                : PocketStyle.MUTED,
                        false);
        }
    }

    private void drawMessage(GuiGraphicsExtractor graphics, String text, int x, int y, int width) {
        var lines = font.split(Component.literal(text), width);
        for (int i = 0; i < lines.size(); i++)
            graphics.text(font, lines.get(i), x, y + i * 12, PocketStyle.MUTED, false);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        // In the narrow layout, Escape first returns from a scan's details to the list.
        if (event.key() == GLFW.GLFW_KEY_ESCAPE && !wide && selected != null) {
            back.onPress(event);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void removed() {
        // This screen is kept between visits and only ticks while open, so an armed Delete would
        // otherwise still be armed on the next visit.
        confirming = null;
    }

    @Override
    public void onClose() {
        scanner.retrySave(minecraft);
        minecraft.gui.setScreen(parent);
    }
}
