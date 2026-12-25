package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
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
    private static final CopyOnWriteArrayList<Identifier> TEXTURES =
            new CopyOnWriteArrayList<>(List.of(TextureAtlas.LOCATION_BLOCKS));

    private MapTextures() {}

    /** A GPU texture of colors, to be filled in and drawn. */
    static GpuTexture create(String label, int width, int height) {
        return RenderSystem.getDevice()
                .createTexture(
                        () -> label,
                        GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.RGBA8_UNORM,
                        width,
                        height,
                        1,
                        1);
    }

    /** The slot of a texture, registering it on first use. Thread-safe. */
    public static int slot(Identifier texture) {
        TEXTURES.addIfAbsent(texture);
        return TEXTURES.indexOf(texture);
    }

    private static @Nullable Identifier texture(int slot) {
        return slot >= 0 && slot < TEXTURES.size() ? TEXTURES.get(slot) : null;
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
