package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.EncyclopediaStyle.GROUPS;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.CONTROL_HEIGHT;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.GREEN;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.RED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopedia;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockMetric;
import io.github.oqydhygf.pocket.client.encyclopedia.BlockReport;
import io.github.oqydhygf.pocket.client.encyclopedia.CollisionGeometry;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;

/** Builds property and shape rows independently of catalog/search lifecycle. */
final class EncyclopediaDetails {
    private final BlockEncyclopediaScreen screen;
    private final PocketList details;
    private final BlockEncyclopedia encyclopedia;
    private final Font font;

    EncyclopediaDetails(
            BlockEncyclopediaScreen screen,
            PocketList details,
            BlockEncyclopedia encyclopedia,
            Font font) {
        this.screen = screen;
        this.details = details;
        this.encyclopedia = encyclopedia;
        this.font = font;
    }

    List<PocketList.Row> rows(
            BlockReport report, boolean shape, String factGroup, boolean pending) {
        List<PocketList.Row> rows = new ArrayList<>();
        if (shape) addShapeRows(rows, report);
        else
            for (String group : GROUPS) {
                if (group.equals("Geometry")
                        || !factGroup.equals("All") && !factGroup.equals(group)) continue;
                rows.add(heading(group));
                if (group.equals("Physics"))
                    rows.add(
                            valueRow(
                                    "Piston reaction",
                                    switch (report.state().getPistonPushReaction()) {
                                        case NORMAL -> UiText.text("normal");
                                        case DESTROY -> UiText.text("destroy");
                                        case BLOCK -> UiText.text("block");
                                        case IGNORE -> UiText.text("ignore");
                                        case PUSH_ONLY -> UiText.text("push only");
                                    },
                                    TEXT,
                                    "Piston reaction; hardness, block entities, and piston rules also affect movability."));
                addMetricRows(rows, report, group);
            }
        if (pending) {
            rows.forEach(
                    row ->
                            row.children()
                                    .forEach(child -> ((AbstractWidget) child).active = false));
            rows.add(textRow("Preparing collision geometry…", MUTED));
        }
        return rows;
    }

    private void addShapeRows(List<PocketList.Row> rows, BlockReport report) {
        CollisionGeometry geometry = report.geometry();
        var forms = encyclopedia.variants().forms(screen.selectedBlock().entry());
        if (forms.size() > 1) {
            var next =
                    forms.get((forms.indexOf(screen.selectedBlock().entry()) + 1) % forms.size());
            String placement =
                    screen.selectedBlock().entry().equals(forms.getFirst())
                            ? UiText.mark("Default")
                            : UiText.mark("Wall");
            Button switchPlacement =
                    PocketStyle.button(
                                    UiText.component("Placement: %s", UiText.text(placement)),
                                    button -> {
                                        screen.showBoxes = false;
                                        screen.requestState(next, next.block().defaultBlockState());
                                    })
                            .bounds(0, 0, 100, CONTROL_HEIGHT)
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    "Switch to %s\n%s", next.name(), next.id())))
                            .build();
            rows.add(
                    new PocketList.Row(
                                    26,
                                    List.of(switchPlacement),
                                    row -> {
                                        switchPlacement.setX(row.getContentX());
                                        switchPlacement.setY(row.getContentY() + 2);
                                        switchPlacement.setWidth(row.getContentWidth());
                                    },
                                    (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                            .withFocusKey("placement"));
        }
        rows.add(shapeAndStateRow(report));
        if (!BlockEncyclopedia.matches(report, screen.filters()))
            rows.add(textRow("Selected state is outside the filters", AMBER));
        rows.add(heading("Geometry"));
        addMetricRows(rows, report, "Geometry");
        if (geometry == null) return;
        rows.add(heading("Face gaps"));
        for (Direction direction :
                List.of(
                        Direction.UP,
                        Direction.DOWN,
                        Direction.NORTH,
                        Direction.SOUTH,
                        Direction.WEST,
                        Direction.EAST)) {
            CollisionGeometry.FaceGaps gaps = geometry.face(direction);
            String label =
                    switch (direction) {
                        case UP -> UiText.mark("Top");
                        case DOWN -> UiText.mark("Bottom");
                        case NORTH -> UiText.mark("North");
                        case SOUTH -> UiText.mark("South");
                        case WEST -> UiText.mark("West");
                        case EAST -> UiText.mark("East");
                    };
            rows.add(
                    valueRow(
                            label,
                            gaps.value().display(),
                            TEXT,
                            UiText.format(
                                    "Exposed collision surface gaps in pixels.\nOpen face area: %s%%\nFull boundary face: %s\n%s",
                                    MetricValue.format(gaps.openFraction() * 100),
                                    UiText.text(report.fullFace(direction) ? "yes" : "no"),
                                    gaps.value().display())));
        }
        Button expand =
                PocketStyle.disclosureButton(
                        font,
                        UiText.component("Internal hitboxes (%s)", geometry.internalBoxes().size()),
                        () -> screen.showBoxes,
                        button -> {
                            double scroll = details.scrollAmount();
                            screen.showBoxes = !screen.showBoxes;
                            screen.refreshDetails();
                            details.setScrollAmount(scroll);
                        });
        rows.add(
                new PocketList.Row(
                                26,
                                List.of(expand),
                                row -> {
                                    expand.setX(row.getContentX());
                                    expand.setY(row.getContentY() + 2);
                                    expand.setWidth(row.getContentWidth());
                                },
                                (row, graphics, mouseX, mouseY, hovered, delta) -> {})
                        .withFocusKey("collision-boxes"));
        if (screen.showBoxes) {
            int index = 0;
            rows.add(
                    textRow(
                            "Occupied cells in Minecraft's collision grid, without merging. One block = 16 px.",
                            MUTED));
            for (AABB box : geometry.internalBoxes()) {
                rows.add(
                        valueRow(
                                UiText.format("Box %s", ++index),
                                coordinate(box.getXsize())
                                        + " x "
                                        + coordinate(box.getYsize())
                                        + " x "
                                        + coordinate(box.getZsize())
                                        + " px",
                                AMBER,
                                "Coordinates and dimensions in pixels; one block = 16 px."));
                rows.add(
                        textRow(
                                "X "
                                        + coordinate(box.minX)
                                        + ".."
                                        + coordinate(box.maxX)
                                        + "  Y "
                                        + coordinate(box.minY)
                                        + ".."
                                        + coordinate(box.maxY)
                                        + "  Z "
                                        + coordinate(box.minZ)
                                        + ".."
                                        + coordinate(box.maxZ),
                                MUTED));
                rows.add(
                        textRow(
                                UiText.format(
                                        "Gaps: T %s  B %s  W %s  E %s  N %s  S %s",
                                        coordinate(1 - box.maxY),
                                        coordinate(box.minY),
                                        coordinate(box.minX),
                                        coordinate(1 - box.maxX),
                                        coordinate(box.minZ),
                                        coordinate(1 - box.maxZ)),
                                MUTED));
            }
        }
    }

    private PocketList.Row shapeAndStateRow(BlockReport report) {
        List<Property<?>> properties = new ArrayList<>(report.state().getProperties());
        int previewWidth = Math.min(150, Math.max(90, details.getRowWidth() / 3));
        int columns = Math.max(1, (details.getRowWidth() - previewWidth - 7) / 91);
        int rowHeight =
                Math.max(previewWidth + 4, 29 + ((properties.size() + columns - 1) / columns) * 26);
        List<AbstractWidget> widgets = new ArrayList<>();
        ModelPreview preview =
                ModelPreview.block(
                        report.state(),
                        report.geometry() == null ? List.of() : report.geometry().internalBoxes(),
                        () ->
                                new ScreenRectangle(
                                        details.getX(),
                                        details.getY(),
                                        details.getWidth(),
                                        details.getHeight()));
        Button reset =
                PocketStyle.button(
                                UiText.component("Reset"),
                                button -> {
                                    ModelPreview.resetView(ModelPreview.Kind.BLOCK);
                                    screen.selectState(
                                            screen.selectedBlock()
                                                    .entry()
                                                    .block()
                                                    .defaultBlockState());
                                })
                        .bounds(0, 0, 38, CONTROL_HEIGHT)
                        .tooltip(
                                Tooltip.create(
                                        UiText.component(
                                                "Restore this block's default state and the preview's view.")))
                        .build();
        widgets.add(reset);
        for (Property<?> property : properties) {
            widgets.add(
                    PocketStyle.button(
                                    propertyLabel(report.state(), property),
                                    button -> screen.selectState(report.state().cycle(property)))
                            .bounds(0, 0, 90, CONTROL_HEIGHT)
                            .tooltip(
                                    Tooltip.create(
                                            UiText.component(
                                                    propertyLabel(report.state(), property)
                                                                    .getString()
                                                            + "\n"
                                                            + UiText.format(
                                                                    "Next: %s",
                                                                    nextValue(
                                                                            report.state(),
                                                                            property)))))
                            .build());
        }
        // Last, so the property buttons keep their indexes.
        widgets.add(preview);
        return new PocketList.Row(
                        rowHeight,
                        widgets,
                        row -> {
                            preview.setRectangle(
                                    previewWidth,
                                    previewWidth,
                                    row.getContentX(),
                                    row.getContentY() + 2);
                            int x = row.getContentX() + previewWidth + 5,
                                    available = row.getContentWidth() - previewWidth - 5;
                            reset.setX(row.getContentRight() - 39);
                            reset.setY(row.getContentY() + 2);
                            int controlWidth = (available - (columns - 1) * 3) / columns;
                            for (int i = 1; i < widgets.size() - 1; i++) {
                                AbstractWidget widget = widgets.get(i);
                                widget.setWidth(controlWidth);
                                widget.setX(x + ((i - 1) % columns) * (controlWidth + 3));
                                widget.setY(row.getContentY() + 27 + ((i - 1) / columns) * 26);
                            }
                        },
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int x = row.getContentX(), y = row.getContentY();
                            int stateIndex =
                                    screen.selectedBlock().entry().states().indexOf(report.state())
                                            + 1;
                            graphics.text(
                                    font,
                                    stateIndex
                                            + "/"
                                            + screen.selectedBlock().entry().states().size()
                                            + "  ·  "
                                            + (report.geometry() == null
                                                    ? UiText.text("N/A")
                                                    : UiText.format(
                                                            report.geometry().internalBoxes().size()
                                                                            == 1
                                                                    ? "%s box"
                                                                    : "%s boxes",
                                                            report.geometry()
                                                                    .internalBoxes()
                                                                    .size())),
                                    x + previewWidth + 7,
                                    y + 8,
                                    MUTED);
                            if (properties.isEmpty())
                                graphics.text(
                                        font,
                                        UiText.text("No properties"),
                                        x + previewWidth + 7,
                                        y + 31,
                                        MUTED);
                        })
                .withFocusKey("state-properties");
    }

    private void addMetricRows(List<PocketList.Row> rows, BlockReport report, String group) {
        List<EncyclopediaRows.Cell> cells =
                Arrays.stream(BlockMetric.values())
                        .filter(metric -> metric.group().equals(group))
                        .map(metric -> metricCell(report, metric))
                        .toList();
        EncyclopediaRows.addCells(rows, font, details, cells, screen.width);
    }

    private EncyclopediaRows.Cell metricCell(BlockReport report, BlockMetric metric) {
        MetricValue value = report.value(metric);
        int color = !value.available() ? MUTED : metric.binary() ? value.yes() ? GREEN : RED : TEXT;
        String display =
                value.display()
                        + (List.of(BlockMetric.WIDTH, BlockMetric.HEIGHT, BlockMetric.DEPTH)
                                        .contains(metric)
                                ? " px"
                                : "");
        return new EncyclopediaRows.Cell(
                metric.label(),
                display,
                color,
                metric.description()
                        + (report.note(metric).isEmpty() ? "" : "\n" + report.note(metric))
                        + "\n"
                        + UiText.format("Value: %s", display));
    }

    private PocketList.Row heading(String text) {
        return EncyclopediaRows.heading(font, text);
    }

    private PocketList.Row valueRow(String label, String value, int color, String tooltip) {
        return valueRow(
                List.of(
                        new EncyclopediaRows.Cell(
                                UiText.text(label), value, color, UiText.text(tooltip))));
    }

    private PocketList.Row valueRow(List<EncyclopediaRows.Cell> cells) {
        return EncyclopediaRows.values(font, details, cells, screen.width);
    }

    private PocketList.Row textRow(String text, int color) {
        return EncyclopediaRows.text(font, details, text, color);
    }

    private static String coordinate(double value) {
        return MetricValue.format(value * 16);
    }

    private static <T extends Comparable<T>> Component propertyLabel(
            BlockState state, Property<T> property) {
        return UiText.component(
                property.getName() + ": " + property.getName(state.getValue(property)));
    }

    private static <T extends Comparable<T>> String nextValue(
            BlockState state, Property<T> property) {
        return property.getName(state.cycle(property).getValue(property));
    }
}
