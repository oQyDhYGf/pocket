#version 330

// Pocket 2D map images, lit by the block light each pixel keeps in its alpha: from 128/255 (unlit)
// up to 1 (fully lit), and below 128/255 only where the image fades out at the edge of what was
// explored. By day, lit ground glows a little warmer; at night, the map dims to moonlight but for
// what is lit. The vertex color's alpha fades the image and its red channel tells how dark the
// night is: 1 by day, 0 at night. The colors match MapLighting.
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
};

uniform sampler2D Sampler0;

in vec2 texCoord0;
in vec4 vertexColor;

out vec4 fragColor;

const float LIT_ALPHA = 128.0 / 255.0;
const vec3 DAY_GLOW = vec3(0.22, 0.16, 0.06);
const vec3 MOONLIGHT = vec3(0.3, 0.33, 0.45);
const vec3 LAMPLIGHT = vec3(1.0, 0.93, 0.8);

void main() {
    vec4 texel = texture(Sampler0, texCoord0);
    if (texel.a == 0.0) {
        discard;
    }
    float cover = min(texel.a / LIT_ALPHA, 1.0);
    float glow = clamp((texel.a - LIT_ALPHA) / (1.0 - LIT_ALPHA), 0.0, 1.0);
    float darkness = 1.0 - vertexColor.r;
    vec3 day = vec3(1.0) + DAY_GLOW * glow;
    vec3 night = mix(MOONLIGHT, LAMPLIGHT, glow);
    vec3 light = mix(day, night, darkness);
    fragColor = vec4(min(texel.rgb * light, 1.0), cover * vertexColor.a) * ColorModulator;
}
