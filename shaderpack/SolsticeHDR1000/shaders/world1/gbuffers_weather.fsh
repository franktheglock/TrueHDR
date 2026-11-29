#version 330 compatibility
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;
uniform float sunAngle;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < 0.05) discard;
    float dayFactor = smoothstep(0.0, 0.1, sin(sunAngle * 6.2831853));
    vec3 col = srgbToLinear2020(tex.rgb) * mix(0.08, 0.55, dayFactor);
    outColor = vec4(col, tex.a * 0.48);
}
