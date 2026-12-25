package io.github.oqydhygf.pocket.client.encyclopedia;

import java.util.List;
import java.util.Locale;

/**
 * One fact an encyclopedia knows about its entries. Every property is a detail row, a column, a
 * sort key and a filter, so the screens treat block and entity facts the same way.
 *
 * @param <E> what the value is read from: a block state's report or an entity type
 */
public interface EncyclopediaProperty<E> {
    /** How the value reads and which filter editor fits it. */
    enum Kind {
        /** Yes or no. */
        FLAG,
        /** A number, or a range of numbers for compound shapes. */
        NUMBER,
        /** One of a fixed set of named values, such as a piston reaction. */
        CHOICE
    }

    /** What a number measures; lengths can switch between pixels and blocks. */
    enum Unit {
        NONE,
        PIXELS,
        BLOCKS,
        TICKS
    }

    String name();

    /** A stable key, unchanged by translation. */
    default String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The translated label. */
    String label();

    /** The English group name, which screens translate when shown. */
    String group();

    /** The English category shown in the property picker; defaults to {@link #group()}. */
    default String pickerGroup() {
        return group();
    }

    /** The translated explanation, or an empty string. */
    String description();

    /** Whether a property without options is a yes or no. */
    boolean binary();

    default Kind kind() {
        return !options().isEmpty() ? Kind.CHOICE : binary() ? Kind.FLAG : Kind.NUMBER;
    }

    default Unit unit() {
        return Unit.NONE;
    }

    /** For {@link Kind#CHOICE}: the English option labels; a value's number is its index. */
    /**
     * Whether a choice's options run from low to high, such as tool tiers; others, such as map
     * colors, sort by name.
     */
    default boolean ordered() {
        return false;
    }

    default List<String> options() {
        return List.of();
    }

    MetricValue value(E entry);
}
