#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;
uniform float frameTimeCounter;

in vec2 vTexCoord;
in vec4 vColor;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

// Self-emissive wide-gamut Rec.2020 HDR enchantment glint for held items, armor & dropped gear.
// Uses explicit linear additive blending (blend.gbuffers_armor_glint = one one zero one) so dark
// troughs leave item pixel art razor-sharp while shimmering ribbons glow & bloom in HDR1000!
void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    float peak = max(tex.r, max(tex.g, tex.b));
    if (peak < 0.015) discard;

    vec3 base2020 = srgbToLinear2020(tex.rgb);
    float ribbon = pow(clamp(peak, 0.0, 1.0), 1.85);
    float crest  = smoothstep(0.42, 0.92, peak);

    float shimmer = 0.5 + 0.5 * sin(frameTimeCounter * 2.4 + vTexCoord.x * 7.5 - vTexCoord.y * 5.0);
    vec3 arcaneViolet  = mix(vec3(0.62, 0.07, 1.38), vec3(0.95, 0.12, 1.30), shimmer);
    vec3 hotCrestColor = vec3(1.45, 0.72, 2.05);

    vec3 glint = mix(base2020 * 1.5, arcaneViolet, 0.72) * ribbon * 0.75;
    glint += hotCrestColor * (crest * crest) * 0.55;

    outColor = vec4(max(glint, vec3(0.0)), clamp(ribbon, 0.05, 1.0));
}
