#version 330 compatibility
#include "../lib/color_rec2020.glsl"
#include "../lib/lighting.glsl"

uniform sampler2D gtexture;
uniform vec4 entityColor;
uniform float alphaTestRef;
uniform float frameTimeCounter;
uniform int entityId;
uniform int currentRenderedItemId; // Per-item (Iris): never bleeds onto the arm or the other hand's item

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;
in vec3 vNormalView;

/* DRAWBUFFERS:012 */
layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outLightmap;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < max(alphaTestRef, 0.05)) discard;

    vec3 srgbCol = mix(tex.rgb, entityColor.rgb, entityColor.a);
    vec3 albedo2020 = srgbToLinear2020(srgbCol);
    float outAlpha = tex.a;
    if (mc_hasGlint()) {
        float ribbon = 0.0;
        vec3 glint = computeEnchantGlintRec2020(mc_sampleGlint(), frameTimeCounter, vTexCoord, ribbon);
        if (ribbon > 0.015) {
            albedo2020 += glint;
            outAlpha = 1.0 + clamp(ribbon, 0.05, 1.0);
        }
    }

    outAlbedo   = vec4(albedo2020, outAlpha);
    outNormal   = vec4(normalize(vNormalView) * 0.5 + 0.5, 0.65);
    int matCode = heldItemPixelMatCode(currentRenderedItemId, min(albedo2020, vec3(1.0)));
    if (matCode == 0) {
        matCode = (entityId == 10031) ? 31 : 25; // 31 = Ender Dragon, 25 = general entity
    }
    outLightmap = vec4(clamp(vLmCoord, 0.0, 1.0), float(matCode) / 255.0, 1.0);
}
