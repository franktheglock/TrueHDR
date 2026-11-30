#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"
#include "../lib/lighting.glsl"

uniform sampler2D gtexture;
uniform float sunAngle;
uniform float rainStrength;
uniform float frameTimeCounter;
uniform int currentRenderedItemId; // Per-item (Iris): never bleeds onto the arm or the other hand's item
uniform int heldItemId;
uniform int heldItemId2;
uniform int heldBlockLightValue;
uniform int heldBlockLightValue2;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;
in vec3 vNormalWorld;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < 0.02) discard;

    vec3 albedo2020 = srgbToLinear2020(tex.rgb);
    float blockLight = clamp(vLmCoord.r, 0.0, 1.0);
    float skyLight   = clamp(vLmCoord.g, 0.0, 1.0);
    float dayFac = smoothstep(-0.04, 0.14, sin(sunAngle * 6.2831853));
    vec3 skyCol = mix(vec3(0.04, 0.06, 0.12) * NIGHT_BRIGHTNESS, vec3(0.95, 1.00, 1.06), dayFac) * (1.0 - rainStrength * 0.45);
    vec3 blockCol = blackbodyRec2020(2250.0) * (pow(blockLight, 2.8) * 1.5);
    float sculpt = 0.72 + 0.28 * (normalize(vNormalWorld).y * 0.5 + 0.5);

    vec3 lit = albedo2020 * (skyCol * pow(skyLight, 2.0) + blockCol + vec3(0.018)) * sculpt;
    lit += albedo2020 * computeHeldLightRec2020(
        heldItemId, heldBlockLightValue, heldItemId2, heldBlockLightValue2,
        vec3(0.0), vec3(0.0), false, true
    );
    lit += computeEmissiveRec2020(heldItemPixelMatCode(currentRenderedItemId, albedo2020), albedo2020, blockLight);
    if (mc_hasGlint()) {
        float ribbon = 0.0;
        lit += computeEnchantGlintRec2020(mc_sampleGlint(), frameTimeCounter, vTexCoord, ribbon);
    }
    outColor = vec4(max(lit, vec3(0.0)), tex.a);
}
