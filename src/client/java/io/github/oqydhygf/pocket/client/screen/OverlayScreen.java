package io.github.oqydhygf.pocket.client.screen;

import net.minecraft.client.gui.screens.Screen;

/**
 * A screen drawn over another one (a dropdown list, a popup) that shows the screen underneath as
 * its background, so it should look the same behind it, dim layer included.
 */
public interface OverlayScreen {
    /** The screen this one is drawn over. */
    Screen underlay();

    /** The first screen under any stack of overlays. */
    static Screen root(Screen screen) {
        Screen root = screen;
        while (root instanceof OverlayScreen overlay) root = overlay.underlay();
        return root;
    }
}
