#version 330 compatibility
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;

in vec2 vTexCoord;
in vec4 vColor;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < 0.01) discard;
    // Authentic high-nit wide-gamut Rec.2020 HDR beacon beam
    vec3 beam2020 = srgbToLinear2020(tex.rgb) * 4.5;
    outColor = vec4(max(beam2020, vec3(0.0)), tex.a);
}
