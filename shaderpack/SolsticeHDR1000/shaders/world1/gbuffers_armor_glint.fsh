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

    // Preserve texture hue while shaping wave contrast so ribbons stay crisp, never milky
    vec3 base2020 = srgbToLinear2020(tex.rgb);
    float ribbon = pow(clamp(peak, 0.0, 1.0), 1.55);
    float crest  = smoothstep(0.32, 0.88, peak);

    // Subtle animated arcane iridescence shifting between royal violet and electric magenta-cyan
    float shimmer = 0.5 + 0.5 * sin(frameTimeCounter * 2.4 + vTexCoord.x * 7.5 - vTexCoord.y * 5.0);
    vec3 arcaneViolet  = mix(vec3(0.72, 0.08, 1.65), vec3(1.10, 0.14, 1.55), shimmer);
    vec3 hotCrestColor = vec3(1.85, 0.92, 2.55);

    // Combine texture color with wide-gamut Rec.2020 arcane glow (peaking ~320-480 nits -> triggers silky HDR bloom!)
    vec3 glint = mix(base2020 * 2.2, arcaneViolet, 0.72) * ribbon * 1.65;
    glint += hotCrestColor * (crest * crest) * 1.55;

    outColor = vec4(max(glint, vec3(0.0)), clamp(ribbon, 0.05, 1.0));
}
