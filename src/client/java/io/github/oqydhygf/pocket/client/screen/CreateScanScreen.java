package io.github.oqydhygf.pocket.client.screen;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.scan.BlockListArgument;
import io.github.oqydhygf.pocket.client.scan.BlockScanner;
import io.github.oqydhygf.pocket.client.scan.ScanPositions;
import io.github.oqydhygf.pocket.scan.ScanPresetStore;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongPredicate;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** Direct scan creation with target selection and optional inclusive start/end positions. */
public final class CreateScanScreen extends Screen {
    private final Screen back;
    private final SavedScansScreen parent;
    private final @Nullable LongPredicate onlyChunks;
    private final BlockScanner scanner;
    private final ScanPresetStore presets;
    private List<String> selected = List.of();
    private ScanBlockPicker picker;
    private int formX, formWidth, pickerWidth, top, bottom;
    private boolean wide;
    private List<String> shownSelection = List.of();
    private String preset = UiText.mark("Use a preset");
    private final String[][] coordinates = new String[2][3];
    private boolean area;
    private boolean positionsInitialized;
    private PocketList form;
    private Button create;
    private ValidationFeedback feedback;
    private BlockListArgument.Blocks targets;
    private BlockScanner.Bounds bounds;
    private Component startError;
    private Component validationError = Component.empty();
    private Component createHint;
    private ClientLevel validatedLevel;
    private boolean valid;
    private int left, panelWidth;

    CreateScanScreen(SavedScansScreen parent, BlockScanner scanner, ScanPresetStore presets) {
        this(parent, parent, scanner, presets, null);
    }

    private CreateScanScreen(
            Screen back,
            SavedScansScreen parent,
            BlockScanner scanner,
            ScanPresetStore presets,
            @Nullable LongPredicate onlyChunks) {
        super(UiText.component("Create scan"));
        this.back = back;
        this.parent = parent;
        this.scanner = scanner;
        this.presets = presets;
        this.onlyChunks = onlyChunks;
    }

    /**
     * Scan setup for chunks picked on the map: the area starts as the box around them, and only the
     * chunks {@code onlyChunks} accepts (packed as {@link net.minecraft.world.level.ChunkPos#pack})
     * are searched in it. Cancel goes back to {@code back}; a created scan opens in the saved
     * scans.
     */
    public static CreateScanScreen forChunks(
            Screen back, BlockScanner.Bounds box, LongPredicate onlyChunks) {
        var screen =
                new CreateScanScreen(
                        back,
                        PocketClient.settingsHub().savedScans(),
                        PocketClient.scans(),
                        PocketClient.scanPresets(),
                        onlyChunks);
        screen.area = true;
        screen.setCoordinates(0, new BlockPos(box.minX(), box.minY(), box.minZ()));
        screen.setCoordinates(1, new BlockPos(box.maxX(), box.maxY(), box.maxZ()));
        screen.positionsInitialized = true;
        return screen;
    }

    public List<String> selectedSelectors() {
        return selected;
    }

    /**
     * Two columns: what to find (the block and tag picker, with presets) on the left, and where to
     * look on the right. On narrow screens the area form sits under the picker.
     */
    @Override
    protected void init() {
        panelWidth = Math.min(width - 16, 900);
        left = (width - panelWidth) / 2;
        wide = panelWidth >= 520;
        top = 24;
        bottom = height - 30;
        pickerWidth = wide ? panelWidth * 3 / 5 : panelWidth;
        formX = wide ? left + pickerWidth + PocketStyle.GROUP : left;
        formWidth = wide ? panelWidth - pickerWidth - PocketStyle.GROUP : panelWidth;
        if (!positionsInitialized && minecraft.player != null) {
            BlockPos pos = minecraft.player.blockPosition();
            setCoordinates(0, pos.offset(-16, -8, -16));
            setCoordinates(1, pos.offset(16, 8, 16));
            positionsInitialized = true;
        }
        if (picker == null) picker = new ScanBlockPicker(selected);
        List<String> names =
                presets.presets().keySet().stream().filter(presets::canUseName).sorted().toList();
        int pickerTop = top;
        if (!names.isEmpty()) {
            Button select =
                    CategoryDropdownScreen.button(
                            this,
                            UiText.mark("Scan preset"),
                            names,
                            preset,
                            value -> {
                                preset = value;
                                picker.replaceSelection(
                                        List.of(presets.presets().get(value).split("[,\\s]+")));
                                selected = picker.selectedSelectors();
                            },
                            left,
                            top,
                            pickerWidth);
            select.setTooltip(
                    Tooltip.create(UiText.component("Start from a preset's blocks and tags.")));
            addRenderableWidget(select);
            pickerTop += PocketStyle.CONTROL_HEIGHT + PocketStyle.GAP;
        }
        int pickerBottom = wide ? bottom : top + (bottom - top) * 11 / 20;
        picker.mount(
                minecraft,
                font,
                widget -> addRenderableWidget(widget),
                left,
                pickerTop,
                pickerWidth,
                pickerBottom,
                () -> {
                    selected = picker.selectedSelectors();
                    startError = null;
                    validate();
                });
        int formTop = wide ? top : pickerBottom + PocketStyle.GROUP;
        double scroll = form == null ? 0 : form.scrollAmount();
        form =
                addRenderableWidget(
                        new PocketList(
                                minecraft,
                                formX,
                                formTop,
                                formWidth,
                                Math.max(40, bottom - formTop)));
        feedback = addRenderableWidget(new ValidationFeedback(font));
        feedback.setRectangle(formWidth, 32, formX, bottom - 32);
        addRenderableWidget(
                PocketStyle.button(UiText.component("Cancel"), button -> onClose())
                        .bounds(left, height - 24, 64, PocketStyle.CONTROL_HEIGHT)
                        .build());
        create =
                addRenderableWidget(
                        PocketStyle.button(UiText.component("Create scan"), button -> create())
                                .primary()
                                .build());
        create.setPosition(left + panelWidth - create.getWidth(), height - 24);
        createHint = null;
        selected = picker.selectedSelectors();
        populate();
        form.setScrollAmount(scroll);
        validate();
        setInitialFocus(picker.search());
    }

    private void populate() {
        List<PocketList.Row> rows = new ArrayList<>();
        rows.add(PocketList.section(font, UiText.component("Where to look")));
        Button loaded =
                PocketStyle.button(
                                UiText.component("Loaded chunks"),
                                button -> {
                                    area = false;
                                    startError = null;
                                    populate();
                                    validate();
                                })
                        .segment()
                        .build();
        Button region =
                PocketStyle.button(
                                UiText.component("Area"),
                                button -> {
                                    area = true;
                                    startError = null;
                                    populate();
                                    validate();
                                })
                        .segment()
                        .build();
        PocketStyle.selected(loaded, () -> !area);
        PocketStyle.selected(region, () -> area);
        rows.add(
                new PocketList.Row(
                                PocketStyle.CONTROL_HEIGHT + 4,
                                List.of(loaded, region),
                                row -> {
                                    int w = (row.getWidth() + 1) / 2;
                                    loaded.setRectangle(
                                            w,
                                            PocketStyle.CONTROL_HEIGHT,
                                            row.getX(),
                                            row.getY() + 2);
                                    region.setRectangle(
                                            row.getWidth() - w + 1,
                                            PocketStyle.CONTROL_HEIGHT,
                                            row.getX() + w - 1,
                                            row.getY() + 2);
                                },
                                (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                        .withFocusKey("scope"));
        if (area) {
            if (onlyChunks != null)
                rows.add(
                        text(
                                UiText.text(
                                        "Only the chunks selected on the map are searched in this area."),
                                PocketStyle.TEXT));
            rows.add(positionRow(0));
            rows.add(positionRow(1));
            rows.add(
                    text(
                            UiText.text(
                                    "Both corners are included. Unloaded chunks are checked when they load."),
                            PocketStyle.MUTED));
        } else
            rows.add(
                    text(
                            UiText.text("Searches every chunk loaded around you."),
                            PocketStyle.MUTED));
        rows.add(PocketList.section(font, UiText.component("Selected")));
        if (selected.isEmpty())
            rows.add(
                    text(
                            UiText.text("Check blocks or tags on the left to search for them."),
                            PocketStyle.MUTED));
        else rows.add(text(String.join(", ", selected), PocketStyle.TEXT));
        double scroll = form.scrollAmount();
        form.populate(rows);
        form.setScrollAmount(scroll);
    }

    private PocketList.Row positionRow(int index) {
        List<EditBox> fields = new ArrayList<>();
        String[] axes = {"X", "Y", "Z"};
        List<FormRows.Control> controls = new ArrayList<>();
        for (int axis = 0; axis < 3; axis++) {
            int coordinate = axis;
            EditBox field =
                    new PocketEditBox(
                            font,
                            0,
                            0,
                            40,
                            PocketStyle.CONTROL_HEIGHT,
                            UiText.component(
                                    "%s %s",
                                    UiText.text(index == 0 ? "Start" : "End"), axes[axis]));
            field.setMaxLength(20);
            field.setHint(Component.literal(axes[axis]));
            field.setValue(coordinates[index][axis]);
            field.setResponder(
                    value -> {
                        coordinates[index][coordinate] = value;
                        startError = null;
                        validate();
                    });
            fields.add(field);
            controls.add(FormRows.Control.flex(field));
        }
        Button here =
                PocketStyle.button(
                                UiText.component("Here"),
                                button -> {
                                    if (minecraft.player == null) return;
                                    setCoordinates(index, minecraft.player.blockPosition());
                                    for (int axis = 0; axis < 3; axis++)
                                        fields.get(axis).setValue(coordinates[index][axis]);
                                })
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Use the block you stand on. Fields also take ~ and ^ coordinates.")))
                        .build();
        controls.add(new FormRows.Control(here, here.getWidth()));
        return CommandEditorRows.field(
                font,
                UiText.component(index == 0 ? "Start" : "End"),
                Component.empty(),
                PocketStyle.TEXT,
                index,
                controls);
    }

    private void setCoordinates(int index, BlockPos pos) {
        coordinates[index][0] = Integer.toString(pos.getX());
        coordinates[index][1] = Integer.toString(pos.getY());
        coordinates[index][2] = Integer.toString(pos.getZ());
    }

    private PocketList.Row text(String value, int color) {
        return PocketList.text(font, form.getRowWidth(), Component.literal(value), color);
    }

    private void validate() {
        validatedLevel = minecraft.level;
        Component error = Component.empty();
        targets = null;
        bounds = null;
        if (minecraft.level == null || minecraft.player == null)
            error = UiText.component("Join a world to scan blocks.");
        else {
            try {
                if (!selected.isEmpty())
                    targets =
                            new BlockListArgument(minecraft.level.registryAccess())
                                    .parseQuery(String.join(",", selected));
                if (area) {
                    var origin = minecraft.player.position();
                    var rotation = new Vec2(minecraft.player.getXRot(), minecraft.player.getYRot());
                    bounds =
                            BlockScanner.Bounds.between(
                                    ScanPositions.parse(
                                            String.join(" ", coordinates[0]), origin, rotation),
                                    ScanPositions.parse(
                                            String.join(" ", coordinates[1]), origin, rotation));
                }
                if (targets != null && targets.values().isEmpty())
                    error = UiText.component("No blocks match this search.");
                else if (BlockScanner.areaTooLarge(bounds))
                    error = BlockScanner.startError(BlockScanner.StartStatus.AREA_TOO_LARGE);
            } catch (CommandSyntaxException exception) {
                error = Component.literal(exception.getRawMessage().getString());
            }
        }
        valid = error.getString().isEmpty() && targets != null && !targets.values().isEmpty();
        validationError = error;
        updateCreateState();
        feedback.setMessage(startError != null ? startError : error);
        feedback.visible = !feedback.getMessage().getString().isEmpty();
        form.setHeight(Math.max(40, bottom - (feedback.visible ? 36 : 0) - form.getY()));
        if (form.children().size() > 0 && !selected.equals(shownSelection)) {
            shownSelection = selected;
            populate();
        }
    }

    private void updateCreateState() {
        var status = scanner.checkStart(minecraft);
        create.active = valid && status == BlockScanner.StartStatus.STARTED;
        Component hint =
                status == BlockScanner.StartStatus.LIBRARY_FULL
                                || status == BlockScanner.StartStatus.STORAGE_FULL
                        ? BlockScanner.startError(status)
                        : !valid
                                ? validationError.getString().isEmpty()
                                        ? UiText.component("Choose at least one block or tag.")
                                        : validationError
                                : status != BlockScanner.StartStatus.STARTED
                                        ? BlockScanner.startError(status)
                                        : null;
        if (!Objects.equals(hint, createHint)) {
            create.setTooltip(hint == null ? null : Tooltip.create(hint));
            createHint = hint;
        }
    }

    private void create() {
        validate();
        if (!create.active) return;
        var result =
                scanner.start(
                        minecraft,
                        targets.selection(),
                        bounds,
                        targets.query(),
                        area ? onlyChunks : null);
        if (result.accepted()) {
            parent.scanCreated(result.id());
            minecraft.gui.setScreen(parent);
        } else {
            startError = BlockScanner.startError(result.status());
            validate();
        }
    }

    @Override
    public void tick() {
        if (minecraft.level != validatedLevel) validate();
        else updateCreateState();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && create.active
                && getFocused() == form
                && form.getFocused() != null
                && form.getFocused().getFocused() instanceof EditBox) {
            create();
            return true;
        }
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && picker.toggleFirst()) return true;
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.title(graphics, font, getTitle(), left - 8, 0, panelWidth);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        picker.extractEmpty(graphics);
        String count = UiText.format("%s selected", selected.size());
        graphics.text(
                font,
                count,
                create.getX() - 8 - font.width(count),
                height - 24 + 5,
                PocketStyle.MUTED,
                false);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(back);
    }
}
