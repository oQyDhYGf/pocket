package io.github.oqydhygf.pocket.client.map;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import io.github.oqydhygf.pocket.Pocket;
import io.github.oqydhygf.pocket.map.SurfaceData;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.world.attribute.EnvironmentAttributes;

/**
 * How the 2D map lights blocks by their block light, from day to night. By day, lit ground glows a
 * little warmer than the rest; at night, the map dims to moonlight but for what torches, lava and
 * other lights light. In between (dusk, dawn, rain) it is part of the way to night: its darkness,
 * from 0 (day) to 1 (night), in {@value #STAGES} even stages so it changes smoothly but seldom.
 *
 * <p>Map images keep each pixel's light in their alpha ({@link SurfaceData#rasterizeChunkArgb}) and
 * are drawn through {@link #PIPELINE}, whose shader ({@code map_2d.fsh}) lights them as {@link
 * #light} does the close-up block textures. It reads the darkness from the vertex color ({@link
 * #vertexColor}).
 */
public final class MapLighting {
    /** How many steps darkness takes from day to night. */
    public static final int STAGES = 32;

    // Keep in step with map_2d.fsh: by day, how much each channel of fully lit ground brightens...
    private static final float[] DAY_GLOW = {0.22f, 0.16f, 0.06f};
    // ...and at night, the light on unlit ground and on fully lit ground.
    private static final float[] MOONLIGHT = {0.3f, 0.33f, 0.45f};
    private static final float[] LAMPLIGHT = {1.0f, 0.93f, 0.8f};

    // The sky light of a clear day and of a clear night (rain and storms lie between).
    private static final float DAY_SKY = 15.0f;
    private static final float NIGHT_SKY = 4.0f;

    public static final RenderPipeline PIPELINE =
            RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
                    .withLocation(Pocket.id("pipeline/map_2d"))
                    .withFragmentShader(Pocket.id("core/map_2d"))
                    .build();

    private MapLighting() {}

    /** {@code darkness} (0 to 1) rounded to its stage. */
    public static float stage(float darkness) {
        return Math.round(Math.clamp(darkness, 0.0f, 1.0f) * STAGES) / (float) STAGES;
    }

    /**
     * How dark the night is in {@code level} now, 0 (day) to 1 (night), from the sky light the game
     * gives it: falling at dusk, rising at dawn, and part of the way in rain and storms. Dimensions
     * without a sky (The Nether, The End) are never dark.
     */
    public static float worldDarkness(ClientLevel level) {
        if (!level.dimensionType().hasSkyLight()) return 0.0f;
        float sky =
                level.environmentAttributes()
                        .getDimensionValue(EnvironmentAttributes.SKY_LIGHT_LEVEL);
        return Math.clamp((DAY_SKY - sky) / (DAY_SKY - NIGHT_SKY), 0.0f, 1.0f);
    }

    /**
     * The vertex color drawing a map image through {@link #PIPELINE}: its alpha fades the image
     * ({@code alpha}, 0 to 1), and its red channel carries the darkness, from white by day.
     */
    public static int vertexColor(float alpha, float darkness) {
        int a = Math.round(Math.clamp(alpha, 0.0f, 1.0f) * 255);
        int day = Math.round((1.0f - Math.clamp(darkness, 0.0f, 1.0f)) * 255);
        return a << 24 | day << 16 | 0xFFFF;
    }

    /**
     * An opaque color lit by block light {@code light} (0 to 15) at {@code darkness} (0 by day to 1
     * at night), as the map images are: for the vertex colors of the close-up block textures. Keeps
     * {@code argb}'s alpha.
     */
    public static int light(int argb, int light, float darkness) {
        if (light == 0 && darkness <= 0.0f) return argb;
        float glow = SurfaceData.lightGlow(light);
        float d = Math.clamp(darkness, 0.0f, 1.0f);
        int out = argb & 0xFF000000;
        for (int c = 0; c < 3; c++) {
            int shift = 16 - 8 * c;
            float day = 1.0f + DAY_GLOW[c] * glow;
            float night = MOONLIGHT[c] + (LAMPLIGHT[c] - MOONLIGHT[c]) * glow;
            float factor = day + (night - day) * d;
            int channel = Math.min(255, Math.round(((argb >>> shift) & 0xFF) * factor));
            out |= channel << shift;
        }
        return out;
    }
}
