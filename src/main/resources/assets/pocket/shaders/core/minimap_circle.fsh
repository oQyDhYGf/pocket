#version 330

// Circular mask and 1-GUI-pixel border ring for the offscreen minimap texture.
// vertexColor.r carries the integer GUI scale (1..255) so the border stays 1 GUI pixel wide at
// every minimap size and display scale; vertexColor.a fades the whole minimap.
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

// PocketStyle.LINE (0xFF37373A).
const vec3 BORDER_COLOR = vec3(55.0, 55.0, 58.0) / 255.0;

void main() {
    vec2 p = texCoord0 * 2.0 - 1.0;
    float d = length(p);
    // Euclidean screen-pixel derivative keeps edge smoothing and border width even around the ring.
    float px = max(length(vec2(dFdx(d), dFdy(d))), 0.0001);
    float guiScale = max(round(vertexColor.r * 255.0), 1.0);
    float borderWidth = px * guiScale;
    float outerAlpha = 1.0 - smoothstep(1.0 - px, 1.0, d);
    if (outerAlpha <= 0.0) {
        discard;
    }
    float innerAlpha = 1.0 - smoothstep(1.0 - borderWidth - px, 1.0 - borderWidth, d);
    vec3 mapRgb = texture(Sampler0, texCoord0).rgb;
    vec3 rgb = mix(BORDER_COLOR, mapRgb, innerAlpha);
    fragColor = vec4(rgb, outerAlpha * vertexColor.a) * ColorModulator;
}
