package io.github.oqydhygf.pocket.client.screen;

import java.util.Objects;
import java.util.function.Function;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;

/** Reattach keyboard focus to the replacement row, never to a removed widget's callback. */
final class ListFocus<E extends ContainerObjectSelectionList.Entry<E>> {
    private final Object key;
    private final int child;

    ListFocus(ContainerObjectSelectionList<E> list, Function<E, Object> keys) {
        E row = list.getFocused();
        // A row can hold list focus with none of its controls focused: nothing to reattach then.
        var control = row == null ? null : row.getFocused();
        key = control == null ? null : keys.apply(row);
        child = control == null ? -1 : row.children().indexOf(control);
        list.setFocused(null);
    }

    /** Mouse dispatch assigns focus after callbacks, which may already have rebuilt the rows. */
    static <E extends ContainerObjectSelectionList.Entry<E>> void repair(
            ContainerObjectSelectionList<E> list, Function<E, Object> keys) {
        if (list.getFocused() != null && !list.children().contains(list.getFocused()))
            new ListFocus<>(list, keys).restore(list, keys);
    }

    void restore(ContainerObjectSelectionList<E> list, Function<E, Object> keys) {
        if (key == null || child < 0) return;
        for (E row : list.children()) {
            if (Objects.equals(key, keys.apply(row)) && !row.children().isEmpty()) {
                list.setFocused(row);
                // A control the rebuild dropped, such as a used reset button, passes focus back.
                row.setFocused(row.children().get(Math.min(child, row.children().size() - 1)));
                return;
            }
        }
    }
}
