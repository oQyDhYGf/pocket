package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

final class EncyclopediaStyle {
    private static final Identifier SLOT = Identifier.withDefaultNamespace("container/slot");
    static final List<String> GROUPS =
            List.of(
                    UiText.mark("Shape"),
                    UiText.mark("Support"),
                    UiText.mark("Physics"),
                    UiText.mark("Redstone"),
                    UiText.mark("Updates"),
                    UiText.mark("Light"),
                    UiText.mark("Material"));

    /** The ▴/▾ button beside a sort control; {@code flip} reverses the order it shows. */
    static Button reverseSortButton(BooleanSupplier descending, Runnable flip, int x, int y) {
        return PocketStyle.button(
                        sortArrow(descending.getAsBoolean()),
                        button -> {
                            flip.run();
                            button.setMessage(sortArrow(descending.getAsBoolean()));
                        })
                .bounds(x, y, 19, PocketStyle.CONTROL_HEIGHT)
                .tooltip(Tooltip.create(UiText.component("Reverse sort order")))
                .createNarration(
                        ignored ->
                                UiText.component(
                                        descending.getAsBoolean()
                                                ? "Sort descending"
                                                : "Sort ascending"))
                .build();
    }

    private static Component sortArrow(boolean descending) {
        return Component.literal(descending ? "▾" : "▴");
    }

    /**
     * The "?" button explaining how values were measured and the Done button, at the bottom right
     * of a panel ending at {@code right}.
     */
    static void footer(
            Screen screen,
            Consumer<Button> add,
            String context,
            String narration,
            int right,
            int y) {
        add.accept(
                PocketStyle.button(
                                UiText.component("?"),
                                button ->
                                        InfoPopupScreen.open(
                                                screen,
                                                UiText.mark("Measurement context"),
                                                context))
                        .bounds(right - 94, y, 19, PocketStyle.CONTROL_HEIGHT)
                        .tooltip(Tooltip.create(UiText.component(context)))
                        .createNarration(ignored -> UiText.component(narration))
                        .build());
        add.accept(
                PocketStyle.button(UiText.component("Done"), button -> screen.onClose())
                        .bounds(right - 70, y, 62, PocketStyle.CONTROL_HEIGHT)
                        .build());
    }

    static void slot(GuiGraphicsExtractor graphics, int x, int y, int size) {
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT, x, y, size, size);
    }

    static void shape(
            GuiGraphicsExtractor graphics, List<AABB> boxes, int cx, int cy, double scale) {
        box(graphics, new AABB(0, 0, 0, 1, 1, 1), cx, cy, scale, PocketStyle.LINE);
        for (AABB box : boxes) box(graphics, box, cx, cy, scale, PocketStyle.AMBER);
    }

    /**
     * Isometric drawing of colored boxes, scaled and centered to fit the given area. Coordinates
     * are in blocks, like {@link #shape}.
     */
    static void fitted(
            GuiGraphicsExtractor graphics,
            List<AABB> boxes,
            List<Integer> colors,
            int x,
            int y,
            int width,
            int height,
            double maxScale) {
        double minPx = Double.MAX_VALUE, maxPx = -Double.MAX_VALUE;
        double minPy = Double.MAX_VALUE, maxPy = -Double.MAX_VALUE;
        for (AABB box : boxes)
            for (int i = 0; i < 8; i++) {
                double bx = (i & 1) == 0 ? box.minX : box.maxX;
                double by = (i & 2) == 0 ? box.minY : box.maxY;
                double bz = (i & 4) == 0 ? box.minZ : box.maxZ;
                double px = bx - bz, py = (bx + bz) * 0.45 - by;
                minPx = Math.min(minPx, px);
                maxPx = Math.max(maxPx, px);
                minPy = Math.min(minPy, py);
                maxPy = Math.max(maxPy, py);
            }
        double scale =
                Math.min(
                        maxScale,
                        Math.min(
                                (width - 8) / Math.max(0.01, maxPx - minPx),
                                (height - 8) / Math.max(0.01, maxPy - minPy)));
        int cx = (int) Math.round(x + width / 2.0 - (minPx + maxPx) / 2 * scale);
        int cy = (int) Math.round(y + height / 2.0 - (minPy + maxPy) / 2 * scale);
        for (int i = 0; i < boxes.size(); i++)
            box(graphics, boxes.get(i), cx, cy, scale, colors.get(i));
    }

    /**
     * An item for menu icons. Registry components bind when joining a world; outside one, a
     * menu-only stack needs just the item model, without changing the real registry.
     */
    static ItemStack menuStack(Item item) {
        var holder = BuiltInRegistries.ITEM.wrapAsHolder(item);
        return holder.areComponentsBound()
                ? new ItemStack(holder)
                : new ItemStack(
                        Holder.direct(
                                item,
                                DataComponentMap.builder()
                                        .set(
                                                DataComponents.ITEM_MODEL,
                                                BuiltInRegistries.ITEM.getKey(item))
                                        .build()));
    }

    private static void box(
            GuiGraphicsExtractor graphics, AABB box, int cx, int cy, double scale, int color) {
        int[][] points = new int[8][];
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? box.minX : box.maxX;
            double y = (i & 2) == 0 ? box.minY : box.maxY;
            double z = (i & 4) == 0 ? box.minZ : box.maxZ;
            points[i] =
                    new int[] {
                        cx + (int) Math.round((x - z) * scale),
                        cy + (int) Math.round((x + z) * scale * 0.45 - y * scale)
                    };
        }
        for (int i = 0; i < 8; i++)
            for (int bit : new int[] {1, 2, 4}) {
                if ((i & bit) == 0)
                    line(
                            graphics,
                            points[i][0],
                            points[i][1],
                            points[i | bit][0],
                            points[i | bit][1],
                            color);
            }
    }

    private static void line(
            GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, int color) {
        int dx = Math.abs(x1 - x0), sx = x0 < x1 ? 1 : -1;
        int dy = -Math.abs(y1 - y0), sy = y0 < y1 ? 1 : -1;
        int error = dx + dy;
        while (true) {
            graphics.fill(x0, y0, x0 + 1, y0 + 1, color);
            if (x0 == x1 && y0 == y1) break;
            int doubled = 2 * error;
            if (doubled >= dy) {
                error += dy;
                x0 += sx;
            }
            if (doubled <= dx) {
                error += dx;
                y0 += sy;
            }
        }
    }
}
