package io.github.oqydhygf.pocket.client.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.oqydhygf.pocket.client.mixin.EntityArgumentAccessor;
import io.github.oqydhygf.pocket.text.UiText;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.arguments.AngleArgument;
import net.minecraft.commands.arguments.ComponentArgument;
import net.minecraft.commands.arguments.CompoundTagArgument;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.GameModeArgument;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.MessageArgument;
import net.minecraft.commands.arguments.NbtPathArgument;
import net.minecraft.commands.arguments.NbtTagArgument;
import net.minecraft.commands.arguments.ObjectiveArgument;
import net.minecraft.commands.arguments.ParticleArgument;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.StyleArgument;
import net.minecraft.commands.arguments.TeamArgument;
import net.minecraft.commands.arguments.TimeArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.blocks.BlockPredicateArgument;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.commands.arguments.coordinates.RotationArgument;
import net.minecraft.commands.arguments.coordinates.Vec2Argument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.commands.arguments.item.ItemPredicateArgument;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;

/** How the editor offers a command argument: a dedicated builder, a picker, or plain text. */
public enum ArgumentKind {
    /** Entity selectors, player names and score holders. */
    SELECTOR,
    /** An item ID with data components, or an item filter. */
    ITEM,
    /** A block with state properties and data, or a block filter. */
    BLOCK,
    /** Coordinates: a position, a block position, or a column. */
    POSITION,
    /** Long structured text such as NBT, text components and messages. */
    TEXT,
    /** Values with useful suggestions: registry IDs, blocks, positions, enums. */
    CHOICE,
    /** Numbers and words that are easiest to type. */
    PLAIN;

    private static final Map<Class<?>, String> LABELS =
            Map.ofEntries(
                    Map.entry(GameProfileArgument.class, UiText.mark("Players")),
                    Map.entry(ScoreHolderArgument.class, UiText.mark("Score holders")),
                    Map.entry(ItemArgument.class, UiText.mark("Item")),
                    Map.entry(ItemPredicateArgument.class, UiText.mark("Item filter")),
                    Map.entry(BlockStateArgument.class, UiText.mark("Block")),
                    Map.entry(BlockPredicateArgument.class, UiText.mark("Block filter")),
                    Map.entry(Vec3Argument.class, UiText.mark("Position")),
                    Map.entry(BlockPosArgument.class, UiText.mark("Block position")),
                    Map.entry(Vec2Argument.class, UiText.mark("X and Z")),
                    Map.entry(ColumnPosArgument.class, UiText.mark("Column")),
                    Map.entry(RotationArgument.class, UiText.mark("Rotation")),
                    Map.entry(AngleArgument.class, UiText.mark("Angle")),
                    Map.entry(CompoundTagArgument.class, UiText.mark("NBT data")),
                    Map.entry(NbtTagArgument.class, UiText.mark("NBT value")),
                    Map.entry(NbtPathArgument.class, UiText.mark("NBT path")),
                    Map.entry(ComponentArgument.class, UiText.mark("Text component")),
                    Map.entry(StyleArgument.class, UiText.mark("Text style")),
                    Map.entry(MessageArgument.class, UiText.mark("Message")),
                    Map.entry(DimensionArgument.class, UiText.mark("Dimension")),
                    Map.entry(GameModeArgument.class, UiText.mark("Game mode")),
                    Map.entry(TeamArgument.class, UiText.mark("Team")),
                    Map.entry(ObjectiveArgument.class, UiText.mark("Objective")),
                    Map.entry(ParticleArgument.class, UiText.mark("Particle")),
                    Map.entry(TimeArgument.class, UiText.mark("Time")),
                    Map.entry(UuidArgument.class, UiText.mark("UUID")),
                    Map.entry(IntegerArgumentType.class, UiText.mark("Whole number")),
                    Map.entry(LongArgumentType.class, UiText.mark("Whole number")),
                    Map.entry(FloatArgumentType.class, UiText.mark("Number")),
                    Map.entry(DoubleArgumentType.class, UiText.mark("Number")),
                    Map.entry(BoolArgumentType.class, UiText.mark("True or false")));
    private static final Map<Class<?>, Optional<Field>> REGISTRY_FIELDS = new ConcurrentHashMap<>();

    public static ArgumentKind of(ArgumentType<?> type) {
        return switch (type) {
            case EntityArgument _ -> SELECTOR;
            case GameProfileArgument _ -> SELECTOR;
            case ScoreHolderArgument _ -> SELECTOR;
            case ItemArgument _ -> ITEM;
            case ItemPredicateArgument _ -> ITEM;
            case BlockStateArgument _ -> BLOCK;
            case BlockPredicateArgument _ -> BLOCK;
            case Vec3Argument _ -> POSITION;
            case BlockPosArgument _ -> POSITION;
            case Vec2Argument _ -> POSITION;
            case ColumnPosArgument _ -> POSITION;
            case RotationArgument _ -> POSITION;
            case CompoundTagArgument _ -> TEXT;
            case NbtTagArgument _ -> TEXT;
            case ComponentArgument _ -> TEXT;
            case StyleArgument _ -> TEXT;
            case NbtPathArgument _ -> TEXT;
            case MessageArgument _ -> TEXT;
            case StringArgumentType string ->
                    string.getType() == StringArgumentType.StringType.GREEDY_PHRASE ? TEXT : PLAIN;
            case IntegerArgumentType _ -> PLAIN;
            case LongArgumentType _ -> PLAIN;
            case FloatArgumentType _ -> PLAIN;
            case DoubleArgumentType _ -> PLAIN;
            default -> CHOICE;
        };
    }

    /** A short English description of the value an argument expects. */
    public static String label(ArgumentType<?> type) {
        if (type instanceof EntityArgument entity) {
            var flags = (EntityArgumentAccessor) entity;
            if (flags.pocket$single())
                return flags.pocket$playersOnly() ? UiText.mark("Player") : UiText.mark("Entity");
            return flags.pocket$playersOnly() ? UiText.mark("Players") : UiText.mark("Entities");
        }
        if (type instanceof StringArgumentType string)
            return string.getType() == StringArgumentType.StringType.SINGLE_WORD
                    ? UiText.mark("Word")
                    : UiText.mark("Text");
        String known = LABELS.get(type.getClass());
        if (known != null) return known;
        if (registry(type) != null) return UiText.mark("ID");
        String name = type.getClass().getSimpleName().replaceAll("(ArgumentType|Argument)$", "");
        if (name.isEmpty()) return UiText.mark("Value");
        return name.replaceAll("(?<=[a-z])(?=[A-Z])", " ");
    }

    /** Filters match many things (tags, any property), unlike the values they are written like. */
    public static boolean filter(ArgumentType<?> type) {
        return type instanceof ItemPredicateArgument || type instanceof BlockPredicateArgument;
    }

    /** Free text such as a chat message: used as typed, even when it looks like NBT. */
    public static boolean message(ArgumentType<?> type) {
        return type instanceof MessageArgument || type instanceof StringArgumentType;
    }

    /** How many coordinates a position argument takes: three, or two for X and Z. */
    public static int axes(ArgumentType<?> type) {
        return type instanceof Vec2Argument
                        || type instanceof ColumnPosArgument
                        || type instanceof RotationArgument
                ? 2
                : 3;
    }

    public static boolean rotation(ArgumentType<?> type) {
        return type instanceof RotationArgument;
    }

    /** Whether a position names a block, so it is written in whole numbers. */
    public static boolean blockAligned(ArgumentType<?> type) {
        return type instanceof BlockPosArgument || type instanceof ColumnPosArgument;
    }

    /** True when an entity argument must resolve to exactly one target. */
    public static boolean single(ArgumentType<?> type) {
        return type instanceof EntityArgument entity
                && ((EntityArgumentAccessor) entity).pocket$single();
    }

    public static boolean playersOnly(ArgumentType<?> type) {
        return type instanceof GameProfileArgument
                || type instanceof EntityArgument entity
                        && ((EntityArgumentAccessor) entity).pocket$playersOnly();
    }

    /**
     * The registry a resource argument reads, so picker rows can show the right names and icons.
     * Vanilla and modded resource arguments keep it in a {@code ResourceKey} field.
     */
    public static ResourceKey<? extends Registry<?>> registry(ArgumentType<?> type) {
        Optional<Field> field =
                REGISTRY_FIELDS.computeIfAbsent(type.getClass(), ArgumentKind::registryField);
        if (field.isEmpty()) return null;
        try {
            @SuppressWarnings("unchecked")
            var key = (ResourceKey<? extends Registry<?>>) field.get().get(type);
            return key != null && key.registry().equals(Registries.ROOT_REGISTRY_NAME) ? key : null;
        } catch (ReflectiveOperationException | ClassCastException exception) {
            return null;
        }
    }

    private static Optional<Field> registryField(Class<?> owner) {
        for (Class<?> current = owner;
                current != null && current != Object.class;
                current = current.getSuperclass()) {
            Field[] fields;
            try {
                fields = current.getDeclaredFields();
            } catch (LinkageError error) {
                // A modded argument whose fields name a class that is not installed.
                return Optional.empty();
            }
            for (Field candidate : fields) {
                if (candidate.getType() != ResourceKey.class
                        || Modifier.isStatic(candidate.getModifiers())) continue;
                try {
                    candidate.setAccessible(true);
                    return Optional.of(candidate);
                } catch (RuntimeException exception) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }
}
