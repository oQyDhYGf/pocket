package io.github.oqydhygf.pocket.client.screen;

import io.github.oqydhygf.pocket.client.mixin.GuiGraphicsExtractorAccessor;
import io.github.oqydhygf.pocket.client.render.ModelPreviewRenderState;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * The real block or entity, turned by dragging or the arrow keys, with its hitbox marked. The angle
 * and the marker switch are shared by every preview of the same kind, so they stay put while
 * browsing.
 */
final class ModelPreview extends AbstractWidget {
    enum Kind {
        BLOCK,
        ENTITY
    }

    /** The eye-height marker; legends beside a preview use the same color. */
    static final int EYES = 0xFF6FB7FF;

    private static final int OUTLINE = 0xFFD0D0D4;
    private static final int TOGGLE = 9;

    private static final class View {
        float yaw = (float) Math.toRadians(-130);
        float pitch = (float) Math.toRadians(25);
        boolean markers = true;
    }

    private static final EnumMap<Kind, View> VIEWS = new EnumMap<>(Kind.class);

    static {
        for (Kind kind : Kind.values()) resetView(kind);
    }

    private final Kind kind;
    private final BlockState block;
    private final EntityRenderState entity;
    private final AABB frame;
    private final List<ModelPreviewRenderState.Line> markers;
    private final Supplier<ScreenRectangle> clip;

    /** Something besides the markers is drawn, so hiding them leaves a picture. */
    private final boolean model;

    /** Half the view's size in blocks: everything drawn, markers included, fits inside. */
    private final double radius;

    /** A press that began on the checkbox toggles it; dragging from there does not turn. */
    private boolean pressedToggle;

    private ModelPreview(
            Kind kind,
            BlockState block,
            EntityRenderState entity,
            AABB frame,
            List<ModelPreviewRenderState.Line> markers,
            Supplier<ScreenRectangle> clip,
            Component label) {
        super(0, 0, 80, 80, label);
        this.kind = kind;
        this.block = block;
        this.entity = entity;
        this.frame = frame;
        this.markers = markers;
        this.clip = clip;
        // Fluids, air, light, barriers and portals have no block model to show.
        model = entity != null || block != null && block.getRenderShape() == RenderShape.MODEL;
        Vec3 center = frame.getCenter();
        double reach = 0;
        for (int i = 0; i < 8; i++)
            reach =
                    Math.max(
                            reach,
                            center.distanceTo(
                                    new Vec3(
                                            (i & 1) == 0 ? frame.minX : frame.maxX,
                                            (i & 2) == 0 ? frame.minY : frame.maxY,
                                            (i & 4) == 0 ? frame.minZ : frame.maxZ)));
        for (var line : markers)
            reach =
                    Math.max(
                            reach,
                            Math.max(center.distanceTo(line.from()), center.distanceTo(line.to())));
        radius = Math.max(0.25, reach);
    }

    /** A block with its collision boxes and its own cell outlined. */
    static ModelPreview block(
            BlockState state, List<AABB> collision, Supplier<ScreenRectangle> clip) {
        List<ModelPreviewRenderState.Line> markers = new ArrayList<>();
        AABB cell = new AABB(0, 0, 0, 1, 1, 1);
        ModelPreviewRenderState.box(markers, cell, PocketStyle.LINE_STRONG);
        AABB frame = cell;
        // Every cell of the collision grid, like the in-world hitbox overlay; cells sharing an
        // edge draw it once.
        var edges = new LinkedHashSet<ModelPreviewRenderState.Line>();
        for (AABB box : collision) {
            List<ModelPreviewRenderState.Line> boxEdges = new ArrayList<>();
            ModelPreviewRenderState.box(boxEdges, box, PocketStyle.AMBER);
            edges.addAll(boxEdges);
            frame = frame.minmax(box);
        }
        markers.addAll(edges);
        // Without collision (buttons, flowers, torches…) the outline you aim at is the shape.
        if (collision.isEmpty())
            for (AABB box : outline(state)) {
                ModelPreviewRenderState.box(markers, box, OUTLINE);
                frame = frame.minmax(box);
            }
        return new ModelPreview(
                Kind.BLOCK, state, null, frame, markers, clip, state.getBlock().getName());
    }

    /**
     * An entity with its hitbox, eye height and facing marked like vanilla's hitbox view. {@code
     * sample} may be null outside a world; then only the markers are shown.
     */
    static ModelPreview entity(
            Entity sample,
            float width,
            float height,
            float eyeHeight,
            Supplier<ScreenRectangle> clip,
            Component label) {
        EntityRenderState state = sample == null ? null : renderState(sample);
        double half = width / 2.0;
        AABB hitbox = new AABB(-half, 0, -half, half, height, half);
        List<ModelPreviewRenderState.Line> markers = new ArrayList<>();
        ModelPreviewRenderState.box(markers, hitbox, PocketStyle.AMBER);
        Vec3[] eye = {
            new Vec3(-half, eyeHeight, -half),
            new Vec3(half, eyeHeight, -half),
            new Vec3(half, eyeHeight, half),
            new Vec3(-half, eyeHeight, half)
        };
        for (int i = 0; i < 4; i++)
            markers.add(new ModelPreviewRenderState.Line(eye[i], eye[(i + 1) % 4], EYES));
        markers.add(
                new ModelPreviewRenderState.Line(
                        new Vec3(0, eyeHeight, 0),
                        new Vec3(0, eyeHeight, half + Math.max(0.5, width)),
                        EYES));
        return new ModelPreview(Kind.ENTITY, null, state, hitbox, markers, clip, label);
    }

    private static List<AABB> outline(BlockState state) {
        try {
            return state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
        } catch (RuntimeException exception) {
            return List.of();
        }
    }

    /** Back to the starting angle with the markers shown. */
    static void resetView(Kind kind) {
        View fresh = new View();
        if (kind == Kind.ENTITY) {
            fresh.yaw = (float) Math.toRadians(-125);
            fresh.pitch = (float) Math.toRadians(15);
        }
        VIEWS.put(kind, fresh);
    }

    private static EntityRenderState renderState(Entity sample) {
        try {
            EntityRenderState state =
                    Minecraft.getInstance()
                            .getEntityRenderDispatcher()
                            .getRenderer(sample)
                            .createRenderState(sample, 1.0F);
            state.shadowPieces.clear();
            state.outlineColor = 0;
            state.lightCoords = 0xF000F0;
            // Face south (+Z), where the facing marker points.
            if (state instanceof LivingEntityRenderState living) {
                living.bodyRot = 0;
                living.yRot = 0;
                living.xRot = 0;
            }
            return state;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private View view() {
        return VIEWS.get(kind);
    }

    private boolean toggleShown() {
        return model && getHeight() >= 40;
    }

    private boolean onToggle(double mouseX, double mouseY) {
        return toggleShown()
                && mouseX >= getX() + 3
                && mouseX < getX() + 3 + TOGGLE + 4 + toggleTextWidth()
                && mouseY >= getBottom() - TOGGLE - 4
                && mouseY < getBottom() - 2;
    }

    private static int toggleTextWidth() {
        return Minecraft.getInstance().font.width(UiText.text("Hitbox"));
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        pressedToggle = onToggle(event.x(), event.y());
        if (pressedToggle) view().markers = !view().markers;
        else if (doubleClick) resetView(kind);
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dragX, double dragY) {
        if (pressedToggle) return;
        // Positive pitch looks from above; dragging up tips the top away, like turning it by hand.
        rotate((float) dragX * 0.025F, (float) dragY * 0.025F);
    }

    private void rotate(float yaw, float pitch) {
        View view = view();
        view.yaw += yaw;
        view.pitch = Math.clamp(view.pitch + pitch, (float) -Math.PI / 2, (float) Math.PI / 2);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        float step = (float) Math.toRadians(15);
        switch (event.key()) {
            case GLFW.GLFW_KEY_LEFT -> rotate(-step, 0);
            case GLFW.GLFW_KEY_RIGHT -> rotate(step, 0);
            case GLFW.GLFW_KEY_UP -> rotate(0, -step);
            case GLFW.GLFW_KEY_DOWN -> rotate(0, step);
            case GLFW.GLFW_KEY_SPACE, GLFW.GLFW_KEY_ENTER -> {
                if (!model) return false;
                view().markers = !view().markers;
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public void playDownSound(SoundManager sounds) {}

    @Override
    protected void extractWidgetRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        PocketStyle.well(graphics, getX(), getY(), getWidth(), getHeight());
        View view = view();
        List<ModelPreviewRenderState.Line> lines = view.markers || !model ? markers : List.of();
        int inner = Math.min(getWidth(), getHeight()) - 6;
        float scale = (float) (inner / (2 * radius));
        ScreenRectangle area = clip.get();
        ((GuiGraphicsExtractorAccessor) graphics)
                .pocket$guiRenderState()
                .addPicturesInPictureState(
                        new ModelPreviewRenderState(
                                block,
                                entity,
                                lines,
                                frame,
                                view.yaw,
                                view.pitch,
                                getX() + 1,
                                getY() + 1,
                                getRight() - 1,
                                getBottom() - 1,
                                scale,
                                area));
        var font = Minecraft.getInstance().font;
        // The list clips this widget; isHovered() is false where the pointer is outside it.
        boolean hover = isHovered() && onToggle(mouseX, mouseY);
        if (toggleShown()) {
            int boxX = getX() + 4, boxY = getBottom() - TOGGLE - 3;
            boolean on = view.markers;
            graphics.fill(
                    boxX,
                    boxY,
                    boxX + TOGGLE,
                    boxY + TOGGLE,
                    on ? PocketStyle.ON_FILL_GREEN : PocketStyle.OFF_FILL_RED);
            graphics.outline(
                    boxX,
                    boxY,
                    TOGGLE,
                    TOGGLE,
                    on
                            ? hover ? PocketStyle.GREEN : PocketStyle.ON_EDGE
                            : hover ? PocketStyle.RED : PocketStyle.OFF_EDGE);
            if (on)
                graphics.fill(
                        boxX + 2,
                        boxY + 2,
                        boxX + TOGGLE - 2,
                        boxY + TOGGLE - 2,
                        PocketStyle.GREEN);
            graphics.text(
                    font,
                    UiText.text("Hitbox"),
                    boxX + TOGGLE + 3,
                    boxY + 1,
                    hover ? PocketStyle.TEXT : PocketStyle.MUTED,
                    false);
        }
        if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard())
            graphics.outline(getX(), getY(), getWidth(), getHeight(), PocketStyle.SIGNAL);
        // Help sits on the checkbox, so it never covers the model while you turn it.
        if (hover)
            graphics.setTooltipForNextFrame(
                    font,
                    font.split(
                            UiText.component(
                                    "Show or hide the hitbox. Drag the preview or use the arrow keys to turn it; double-click resets the view."),
                            200),
                    mouseX,
                    mouseY);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(
                NarratedElementType.TITLE,
                model
                        ? UiText.component(
                                "%s preview. Arrow keys rotate; Space shows or hides the hitbox.",
                                getMessage())
                        : UiText.component("%s preview. Arrow keys rotate.", getMessage()));
    }
}
