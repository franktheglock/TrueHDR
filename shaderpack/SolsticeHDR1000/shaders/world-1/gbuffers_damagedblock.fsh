#version 330 compatibility
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;

in vec2 vTexCoord;
in vec4 vColor;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < 0.02) discard;
    outColor = vec4(srgbToLinear2020(tex.rgb) * 0.25, tex.a);
}
