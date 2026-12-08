#version 330

// Pocket 3D map: texture times tint/shade. Solid and cutout quads (ALPHA_CUTOUT) are written opaque;
// translucent quads (TRANSLUCENT) keep their alpha for blending.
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

void main() {
    vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
#ifdef ALPHA_CUTOUT
    if (color.a < ALPHA_CUTOUT) {
        discard;
    }
#endif
#ifdef TRANSLUCENT
    fragColor = color;
#else
    fragColor = vec4(color.rgb, 1.0);
#endif
}
