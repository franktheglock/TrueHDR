#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"
#include "../lib/noise.glsl"
#include "../lib/lighting.glsl"

uniform sampler2D colortex0;
uniform sampler2D colortex1;
uniform sampler2D colortex2;
uniform sampler2D depthtex0;
uniform mat4 gbufferProjection;
uniform mat4 gbufferProjectionInverse;
uniform mat4 gbufferModelViewInverse;
uniform vec3 fogColor;
uniform float nightVision;
uniform int heldItemId;
uniform int heldItemId2;
uniform int heldBlockLightValue;
uniform int heldBlockLightValue2;
uniform vec3 relativeEyePosition; // cameraPosition - eyePosition (zero in first person)
uniform vec3 cameraPosition;
uniform float frameTimeCounter;

in vec2 vTexCoord;

/*
const int colortex0Format = RGBA16F;
const int colortex1Format = RGBA16F;
const int colortex2Format = RGBA16F;
const int colortex3Format = RGBA16F;
const int colortex4Format = RGBA16F;
const int colortex5Format = RGBA16F;
*/

/* DRAWBUFFERS:03 */
layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outOpaqueCopy;

vec3 screenToView(vec2 uv, float depth) {
    vec3 ndc = vec3(uv, depth) * 2.0 - 1.0;
    vec4 vp = gbufferProjectionInverse * vec4(ndc, 1.0);
    return vp.xyz / vp.w;
}

float computeNetherSSAO(vec2 uv, vec3 viewPos, vec3 viewNormal, float jitter) {
    float dist = -viewPos.z;
    if (dist > 44.0 || dist < 0.25) return 1.0;
    float radius = clamp(0.55 * (1.0 + dist * 0.03), 0.4, 1.25);
    vec2 projScale = clamp(vec2(gbufferProjection[0][0], gbufferProjection[1][1]) * (radius / max(dist, 0.5)), vec2(0.002), vec2(0.045));
    const int TAPS = 8;
    const float GOLDEN = 2.39996323;
    float occ = 0.0;
    for (int i = 0; i < TAPS; i++) {
        float r = sqrt((float(i) + 0.5) / float(TAPS));
        float a = float(i) * GOLDEN + jitter;
        vec2 sUv = uv + vec2(cos(a), sin(a)) * r * projScale;
        float sd = texture(depthtex0, sUv).r;
        if (sd >= 0.9999) continue;
        vec3 sp = screenToView(sUv, sd);
        vec3 diff = sp - viewPos;
        float dl = length(diff);
        if (dl < 0.015 || dl > radius * 1.8) continue;
        occ += clamp(dot(viewNormal, diff / dl) - 0.14, 0.0, 1.0) * smoothstep(radius * 1.8, radius * 0.25, dl);
    }
    return mix(1.0, 1.0 - clamp((occ / float(TAPS)) * 1.1, 0.0, 0.55), smoothstep(44.0, 24.0, dist));
}

void main() {
    float depth = texture(depthtex0, vTexCoord).r;
    vec3 fog2020 = max(srgbToLinear2020(fogColor) * 0.42, vec3(0.048, 0.009, 0.004));

    if (depth >= 0.999999) {
        outColor = vec4(fog2020, 1.0);
        outOpaqueCopy = outColor;
        return;
    }

    vec3 viewPos = screenToView(vTexCoord, depth);
    vec4 col0Raw = texture(colortex0, vTexCoord);
    vec3 albedo2020 = min(col0Raw.rgb, vec3(1.0));
    vec3 glintEmissive = vec3(0.0);
    if (col0Raw.a > 1.01) {
        float gAmt = clamp(col0Raw.a - 1.0, 0.0, 1.2);
        glintEmissive = max(col0Raw.rgb - vec3(0.95), vec3(0.0)) * 0.65 + col0Raw.rgb * clamp(gAmt * 0.42, 0.0, 0.65);
    }
    vec4 normRaw = texture(colortex1, vTexCoord);
    vec3 normalView = normalize(normRaw.rgb * 2.0 - 1.0);
    float roughness = clamp(normRaw.a, 0.05, 0.96);
    vec3 normalWorld = normalize(mat3(gbufferModelViewInverse) * normalView);
    vec4 lmRaw = texture(colortex2, vTexCoord);
    float blockLight = clamp(lmRaw.r, 0.0, 1.0);
    int matCode = int(lmRaw.b * 255.0 + 0.5);
    float vertexAo = mix(0.45, 1.0, clamp(lmRaw.a, 0.0, 1.0));

    bool isHand = depth < 0.56;
    float jitter = ign(gl_FragCoord.xy) * 6.2831853;
    float ssao = (isHand ? 1.0 : computeNetherSSAO(vTexCoord, viewPos, normalView, jitter)) * vertexAo;

    // Rich volcanic Nether ambient: warm Rec.2020 ember bounce from lava below, darker obsidian ceiling
    vec3 belowGlow = blackbodyRec2020(1550.0) * 0.16 * clamp(-normalWorld.y * 0.5 + 0.5, 0.0, 1.0);
    vec3 sideFill  = fog2020 * (0.38 + 0.16 * abs(normalWorld.x));
    vec3 ambient = (sideFill + belowGlow + vec3(0.016, 0.005, 0.004)) * ssao;
    if (nightVision > 0.01) ambient += vec3(0.20, 0.15, 0.12) * nightVision;

    // Warm 1950K lava/fire blocklight bounce across basalt & netherrack
    float blCurve = pow(blockLight, 2.8) * 1.85 + pow(blockLight, 5.5) * 2.15;
    vec3 blockCol = blackbodyRec2020(2050.0) * blCurve * mix(0.65, 1.0, ssao);

    // Real-time handheld light (torches, lanterns, lava buckets...)
    vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
    if (matCode == 30) {
        vec3 viewDirW = normalize(mat3(gbufferModelViewInverse) * normalize(viewPos));
        vec3 abyss = computeEndPortalAbyssRec2020(playerPos + cameraPosition, viewDirW, normalWorld, frameTimeCounter);
        outColor = vec4(abyss, 1.0);
        outOpaqueCopy = outColor;
        return;
    }
    vec3 heldLight = computeHeldLightRec2020(
        heldItemId, heldBlockLightValue, heldItemId2, heldBlockLightValue2,
        -relativeEyePosition - playerPos, normalWorld, matCode == 1, isHand
    ) * mix(0.65, 1.0, ssao);

    // Metallic & ore glint in the Nether (gold/iron/copper/diamond/netherite blocks, ores)
    vec3 spec = vec3(0.0);
    float oreShiny = (matCode == 21) ? smoothstep(0.55, 0.18, roughness) : 0.0;
    bool isHighMetal = (matCode == 23);
    float metalMask = isHighMetal ? 1.0 : ((matCode == 20) ? 0.72 : oreShiny);
    float diffuseScale = isHighMetal ? 0.38 : ((matCode == 20) ? 0.74 : mix(1.0, 0.48, oreShiny));
    if (metalMask > 0.05) {
        vec3 V = normalize(-playerPos);
        vec3 F0 = isHighMetal
            ? clamp(albedo2020 * 1.18 + vec3(0.08), vec3(0.22), vec3(0.98))
            : mix(vec3(0.04), clamp(albedo2020 * 1.05, vec3(0.03), vec3(0.85)), 0.55);
        float specRough = isHighMetal ? max(roughness, 0.09) : max(roughness, 0.16);
        float NdotV = max(dot(normalWorld, V), 0.0);
        float graze = isHighMetal ? (0.35 + 0.65 * pow(1.0 - NdotV, 2.5)) : (0.10 + 0.90 * pow(1.0 - NdotV, 3.5));
        vec3 handSpec = computeSpecularGGX(normalWorld, V, normalize(-relativeEyePosition - playerPos), specRough, F0) * heldLight * (isHighMetal ? 2.9 : 1.8);
        vec3 lavaSpec = fresnelSchlick(NdotV, F0) * (blackbodyRec2020(1850.0) * (0.28 + blCurve * 0.72)) * (1.0 - roughness) * (isHighMetal ? 1.35 : 0.55) * graze;
        spec = (handSpec + lavaSpec) * metalMask;
    }

    vec3 emissive = computeEmissiveRec2020(matCode, albedo2020, blockLight) + glintEmissive;
    vec3 col = albedo2020 * (ambient + blockCol + heldLight) * diffuseScale + spec + emissive;

    outColor = vec4(max(col, vec3(0.0)), 1.0);
    outOpaqueCopy = outColor;
}
