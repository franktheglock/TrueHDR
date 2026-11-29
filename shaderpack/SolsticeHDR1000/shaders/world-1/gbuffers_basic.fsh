#version 330 compatibility
#include "../lib/color_rec2020.glsl"

in vec4 vColor;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    outColor = vec4(srgbToLinear2020(vColor.rgb) * 0.75, vColor.a);
}
