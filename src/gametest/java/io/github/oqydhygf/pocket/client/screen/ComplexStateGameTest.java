package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.gametest.GameTestSupport.check;

import io.github.oqydhygf.pocket.client.encyclopedia.BlockEncyclopedia;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.lwjgl.glfw.GLFW;

/** A complex uncached state exercises the same pending-report path as modded blocks. */
public final class ComplexStateGameTest implements ModInitializer {
    private static Block fixture;
    private static int movementReads;
    private static boolean failMovement;

    public static Block movementFixture(boolean fail) {
        movementReads = 0;
        failMovement = fail;
        return fixture;
    }

    public static int movementReads() {
        return movementReads;
    }

    @Override
    public void onInitialize() {
        fixture =
                Registry.register(
                        BuiltInRegistries.BLOCK,
                        Identifier.fromNamespaceAndPath("pocket-gametest", "complex-state"),
                        new ComplexBlock());
    }

    private static final class ComplexBlock extends Block {
        private static final VoxelShape COMPLEX = complexShape();

        ComplexBlock() {
            super(
                    BlockBehaviour.Properties.of()
                            .dynamicShape()
                            .setId(
                                    ResourceKey.create(
                                            Registries.BLOCK,
                                            Identifier.fromNamespaceAndPath(
                                                    "pocket-gametest", "complex-state"))));
            registerDefaultState(defaultBlockState().setValue(BlockStateProperties.LIT, false));
        }

        @Override
        public float getSpeedFactor() {
            movementReads++;
            if (failMovement) throw new IllegalStateException("Injected movement query failure");
            return 1;
        }

        @Override
        protected void createBlockStateDefinition(
                StateDefinition.Builder<Block, BlockState> builder) {
            builder.add(BlockStateProperties.LIT);
        }

        @Override
        protected VoxelShape getCollisionShape(
                BlockState state, BlockGetter level, BlockPos position, CollisionContext context) {
            return state.getValue(BlockStateProperties.LIT) ? COMPLEX : Shapes.block();
        }

        private static VoxelShape complexShape() {
            VoxelShape shape = Shapes.empty();
            for (int i = 0; i < 40; i++) {
                double coordinate = i / 40.0;
                shape =
                        Shapes.or(
                                shape,
                                Shapes.box(
                                        coordinate,
                                        coordinate,
                                        coordinate,
                                        coordinate + 0.01,
                                        coordinate + 0.01,
                                        coordinate + 0.01));
            }
            return shape;
        }
    }

    public static void verify(ClientGameTestContext context) {
        context.setScreen(() -> new BlockEncyclopediaScreen(null));
        context.waitFor(
                client -> ((BlockEncyclopediaScreen) client.gui.screen()).indexingComplete());
        context.clickScreenButton("Shape");
        var state =
                context.computeOnClient(
                        client -> {
                            var block = fixture;
                            var index = BlockEncyclopedia.instance();
                            var screen = (BlockEncyclopediaScreen) client.gui.screen();
                            screen.selectBlock(
                                    new BlockEncyclopedia.Match(
                                            new BlockEncyclopedia.Entry(
                                                    block, "pocket-gametest:complex-state"),
                                            index.report(block.defaultBlockState())));
                            return block.defaultBlockState()
                                    .setValue(BlockStateProperties.LIT, true);
                        });
        context.runOnClient(
                client -> {
                    var screen = (BlockEncyclopediaScreen) client.gui.screen();
                    var list =
                            screen.children().stream()
                                    .filter(PocketList.class::isInstance)
                                    .map(PocketList.class::cast)
                                    .toList();
                    var property =
                            list.stream()
                                    .flatMap(rows -> rows.children().stream())
                                    .flatMap(row -> row.children().stream())
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .filter(
                                            button ->
                                                    button.getMessage()
                                                            .getString()
                                                            .equals("lit: false"))
                                    .findFirst()
                                    .orElseThrow();
                    property.onPress(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
                    check(
                            screen.selectedBlock().report().state() != state,
                            "An uncached complex state must defer the report instead of building geometry on the client thread");
                });
        context.waitFor(
                client ->
                        ((BlockEncyclopediaScreen) client.gui.screen())
                                        .selectedBlock()
                                        .report()
                                        .state()
                                == state,
                200);
        context.runOnClient(
                client ->
                        check(
                                ((BlockEncyclopediaScreen) client.gui.screen())
                                                .selectedBlock()
                                                .report()
                                                .geometry()
                                                .boxes()
                                                .size()
                                        == 40,
                                "State editing must complete the asynchronous report and retain every collision box"));
        context.setScreen(() -> null);
    }
}
