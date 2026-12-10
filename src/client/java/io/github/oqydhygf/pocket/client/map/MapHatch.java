package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;

/**
 * A tile of white diagonal stripes on clear, for marking parts of the 2D map: tinted with a color
 * and repeated, one tile texel to a screen pixel, so the stripes keep their width at every zoom.
 */
public final class MapHatch {
    /** Screen pixels from one stripe to the next, along a row. */
    public static final int PERIOD = 8;

    /** How many of those pixels a stripe covers. */
    private static final int STRIPE = 2;

    private GpuTexture texture;
    private GpuTextureView view;

    /** The tile, made the first time it is asked for. */
    public GpuTextureView view() {
        if (view != null && !view.isClosed()) return view;
        close();
        var device = RenderSystem.getDevice();
        texture =
                device.createTexture(
                        () -> "pocket map hatch",
                        GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.RGBA8_UNORM,
                        PERIOD,
                        PERIOD,
                        1,
                        1);
        view = device.createTextureView(texture);
        try (NativeImage image = new NativeImage(PERIOD, PERIOD, false)) {
            for (int y = 0; y < PERIOD; y++) {
                for (int x = 0; x < PERIOD; x++) {
                    // Rising to the right: x + y steps along each stripe.
                    image.setPixel(x, y, Math.floorMod(x + y, PERIOD) < STRIPE ? 0xFFFFFFFF : 0);
                }
            }
            device.createCommandEncoder().writeToTexture(texture, image);
        }
        return view;
    }

    public void close() {
        if (view != null && !view.isClosed()) view.close();
        if (texture != null && !texture.isClosed()) texture.close();
        view = null;
        texture = null;
    }
}
