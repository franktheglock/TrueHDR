#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"
#include "../lib/lighting.glsl"

uniform sampler2D gtexture;
uniform vec4 entityColor;
uniform float alphaTestRef;
uniform float sunAngle;
uniform float rainStrength;
uniform float frameTimeCounter;
uniform vec3 shadowLightPosition;
uniform mat4 gbufferModelViewInverse;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;
in vec3 vNormalWorld;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < max(alphaTestRef, 0.02)) discard;

    vec3 srgbCol = mix(tex.rgb, entityColor.rgb, entityColor.a);
    vec3 albedo2020 = srgbToLinear2020(srgbCol);

    float blockLight = clamp(vLmCoord.r, 0.0, 1.0);
    float skyLight   = clamp(vLmCoord.g, 0.0, 1.0);
    vec3 lightDirWorld = normalize(mat3(gbufferModelViewInverse) * normalize(shadowLightPosition));
    float ndl = max(dot(normalize(vNormalWorld), lightDirWorld), 0.0);

    float dayFac = smoothstep(-0.04, 0.14, sin(sunAngle * 6.2831853));
    vec3 skyCol = mix(vec3(0.035, 0.055, 0.11) * NIGHT_BRIGHTNESS, vec3(0.75, 0.85, 0.98), dayFac) * (1.0 - rainStrength * 0.45);
    vec3 dirCol = mix(vec3(0.06, 0.10, 0.24) * NIGHT_BRIGHTNESS, vec3(1.65, 1.48, 1.28), dayFac) * (1.0 - rainStrength * 0.70);
    vec3 blockCol = blackbodyRec2020(2250.0) * (pow(blockLight, 3.0) * 1.45 + pow(blockLight, 6.0) * 1.6);

    vec3 lit = albedo2020 * ((dirCol * ndl + skyCol * 0.52) * pow(skyLight, 2.0) + blockCol + vec3(0.015));
    if (mc_hasGlint()) {
        float ribbon = 0.0;
        lit += computeEnchantGlintRec2020(mc_sampleGlint(), frameTimeCounter, vTexCoord, ribbon);
    }
    outColor = vec4(max(lit, vec3(0.0)), tex.a);
}
