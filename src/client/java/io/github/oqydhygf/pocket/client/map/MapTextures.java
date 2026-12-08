package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Textures 3D map quads are drawn from, by slot: slot 0 is the block atlas, others are the atlases
 * and textures block entities draw with (chests, shulker boxes, banners, skulls...). Slots are
 * append-only for the session, so meshes built at any time stay valid; the texture behind a slot is
 * looked up when drawing, so it follows resource reloads.
 */
public final class MapTextures {
    public static final int BLOCKS = 0;

    @SuppressWarnings("deprecation") // The block atlas's texture location.
    private static volatile Identifier[] textures = {TextureAtlas.LOCATION_BLOCKS};

    private MapTextures() {}

    /** The slot of a texture, registering it on first use. Thread-safe. */
    public static int slot(Identifier texture) {
        Identifier[] current = textures;
        for (int i = 0; i < current.length; i++) {
            if (current[i].equals(texture)) return i;
        }
        synchronized (MapTextures.class) {
            current = textures;
            for (int i = 0; i < current.length; i++) {
                if (current[i].equals(texture)) return i;
            }
            Identifier[] next = Arrays.copyOf(current, current.length + 1);
            next[current.length] = texture;
            textures = next;
            return current.length;
        }
    }

    private static @Nullable Identifier texture(int slot) {
        Identifier[] current = textures;
        return slot >= 0 && slot < current.length ? current[slot] : null;
    }

    /** The texture behind a slot, or {@code null} when it cannot be drawn. Render thread only. */
    public static @Nullable GpuTextureView view(int slot) {
        Identifier id = texture(slot);
        if (id == null) return null;
        try {
            AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(id);
            return texture.getTextureView();
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
