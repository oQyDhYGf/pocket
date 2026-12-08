package io.github.oqydhygf.pocket.client.screen;

/**
 * A vanilla text field that wraps its text over several lines instead of scrolling sideways. The
 * command block screen's command box uses it so long commands can be read whole.
 */
public interface WrapsLines {
    void pocket$setWrapped(boolean wrapped);

    boolean pocket$wrapped();

    /** The lines the current text needs, so the screen can make room. */
    int pocket$neededLines();
}
