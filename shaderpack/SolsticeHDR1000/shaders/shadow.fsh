#version 330 compatibility

uniform sampler2D gtexture;
uniform float alphaTestRef;

in vec2 vTexCoord;
in vec4 vColor;
in float vIsWater;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 shadowCol;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < max(alphaTestRef, 0.05)) discard;
    if (vIsWater > 0.5) {
        shadowCol = vec4(0.45, 0.78, 0.88, 0.32);
    } else {
        shadowCol = tex;
    }
}
