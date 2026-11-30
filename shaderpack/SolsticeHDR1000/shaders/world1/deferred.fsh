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
uniform float frameTimeCounter;
uniform float nightVision;
uniform int heldItemId;
uniform int heldItemId2;
uniform int heldBlockLightValue;
uniform int heldBlockLightValue2;
uniform vec3 relativeEyePosition; // cameraPosition - eyePosition (zero in first person)
uniform vec3 cameraPosition;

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

float computeEndSSAO(vec2 uv, vec3 viewPos, vec3 viewNormal, float jitter) {
    float dist = -viewPos.z;
    if (dist > 38.0 || dist < 0.25) return 1.0;
    float radius = clamp(0.45 * (1.0 + dist * 0.025), 0.35, 1.0);
    vec2 projScale = clamp(vec2(gbufferProjection[0][0], gbufferProjection[1][1]) * (radius / max(dist, 0.5)), vec2(0.002), vec2(0.038));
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
        if (dl < 0.02 || dl > radius * 1.7) continue;
        occ += clamp(dot(viewNormal, diff / dl) - 0.18, 0.0, 1.0) * smoothstep(radius * 1.7, radius * 0.25, dl);
    }
    // Gentle, natural grounding occlusion (never heavy black seams on terrain ledges!)
    return mix(1.0, 1.0 - clamp((occ / float(TAPS)) * 0.65, 0.0, 0.30), smoothstep(38.0, 18.0, dist));
}

void main() {
    float depth = texture(depthtex0, vTexCoord).r;
    vec3 viewPos = screenToView(vTexCoord, depth);
    vec3 viewDirWorld = normalize(mat3(gbufferModelViewInverse) * normalize(viewPos));

    if (depth >= 0.999999) {
        // Deep OLED obsidian cosmic void + authentic wide-gamut Rec.2020 violet/indigo nebula
        vec2 uv = viewDirWorld.xz / (abs(viewDirWorld.y) + 0.42);
        float neb1 = fbm2D(uv * 1.8 + vec2(frameTimeCounter * 0.004, 0.0), 4);
        float neb2 = fbm2D(uv * 4.2 - vec2(0.0, frameTimeCounter * 0.003), 3);
        float yBand = viewDirWorld.y * 2.4;
        float band = exp(-(yBand * yBand));

        vec3 voidCol = vec3(0.0012, 0.0006, 0.0038);
        vec3 nebViolet = vec3(0.24, 0.018, 0.58) * pow(neb1 * neb2, 1.55) * (0.45 + 0.85 * band);
        vec3 nebCyan   = vec3(0.025, 0.14, 0.36) * pow(neb2, 3.2) * band * 0.30;

        // Razor-sharp circular pinpoint stars (smooth radial Gaussian core, zero blocky squares!)
        vec2 starUv = (abs(viewDirWorld.y) > 0.6)
            ? viewDirWorld.xz / (abs(viewDirWorld.y) + 0.35) * 185.0
            : vec2(atan(viewDirWorld.z, viewDirWorld.x) * 95.0, viewDirWorld.y * 295.0);
        vec2 starGrid = floor(starUv);
        float sr = hash12(starGrid);
        vec3 stars = vec3(0.0);
        if (sr > 0.9915) {
            vec2 cell = fract(starUv) - 0.5;
            float d2 = dot(cell, cell);
            float core = exp(-d2 * 52.0);
            float twinkle = 0.78 + 0.22 * sin(frameTimeCounter * (2.2 + fract(sr * 83.1) * 3.5) + sr * 628.0);
            float temp = fract(sr * 317.9);
            vec3 starCol = mix(vec3(0.60, 0.45, 1.75), vec3(1.25, 1.15, 1.50), temp);
            stars = starCol * core * twinkle * (pow((sr - 0.9915) / 0.0085, 1.5) * 3.6 + 0.18);
        }

        // Refined cosmic violet eclipse with delicate inner corona ring + soft atmospheric glow
        vec3 eclipseDir = normalize(vec3(-0.62, 0.36, -0.69));
        float eCos = dot(viewDirWorld, eclipseDir);
        float angleFromEdge = acos(clamp(eCos, -1.0, 1.0)); // radians
        const float DISC_R = 0.068; // ~3.9 deg radius
        vec3 eclipseCol = vec3(0.0);
        if (angleFromEdge > DISC_R) {
            float d = angleFromEdge - DISC_R;
            // Thin razor-bright inner corona ring + soft exponential outer glow + subtle wispy rays
            float innerRing = exp(-d * 145.0) * 3.6;
            float midCorona = exp(-d * 26.0) * 0.85;
            float outerHalo = exp(-d * 7.5) * 0.28;
            float rayAngle = atan(viewDirWorld.y - eclipseDir.y, viewDirWorld.x - eclipseDir.x);
            float rays = 0.85 + 0.15 * sin(rayAngle * 7.0 + frameTimeCounter * 0.15) * cos(rayAngle * 4.0);
            eclipseCol = vec3(1.45, 0.82, 2.35) * innerRing
                       + vec3(0.75, 0.18, 1.65) * midCorona * rays
                       + vec3(0.32, 0.04, 0.72) * outerHalo;
        } else {
            // Soft limb edge darkening into pitch-black eclipse void
            float edge = smoothstep(DISC_R - 0.004, DISC_R, angleFromEdge);
            eclipseCol = vec3(0.55, 0.15, 1.15) * edge * 0.35;
        }

        outColor = vec4(max(voidCol + nebViolet + nebCyan + stars + eclipseCol, vec3(0.0)), 1.0);
        outOpaqueCopy = outColor;
        return;
    }

    vec4 col0Raw = texture(colortex0, vTexCoord);
    vec3 albedo2020 = min(col0Raw.rgb, vec3(1.0));
    vec3 glintEmissive = vec3(0.0);
    if (col0Raw.a > 1.01) {
        float gAmt = clamp(col0Raw.a - 1.0, 0.0, 1.2);
        glintEmissive = max(col0Raw.rgb - vec3(0.95), vec3(0.0)) * 0.65 + col0Raw.rgb * clamp(gAmt * 0.42, 0.0, 0.65);
    }
    vec3 normalView = normalize(texture(colortex1, vTexCoord).rgb * 2.0 - 1.0);
    vec3 normalWorld = normalize(mat3(gbufferModelViewInverse) * normalView);
    vec4 lmRaw = texture(colortex2, vTexCoord);
    float blockLight = clamp(lmRaw.r, 0.0, 1.0);
    int matCode = int(lmRaw.b * 255.0 + 0.5);
    float vertexAo = mix(0.42, 1.0, clamp(lmRaw.a, 0.0, 1.0));

    bool isHand = depth < 0.56;
    float jitter = ign(gl_FragCoord.xy) * 6.2831853;
    float ssao = (isHand ? 1.0 : computeEndSSAO(vTexCoord, viewPos, normalView, jitter)) * vertexAo;

    // Dramatic, sculptural End lighting (keeps v1's deep contrast & bold obsidian towers!)
    // High overhead eclipse key light + consistent vertical-face differentiation so every
    // side of every End stone layer reads as solid stone (never blending/looking clear!)
    vec3 endKeyDir = normalize(vec3(-0.32, 0.85, -0.42));
    float ndl = max(dot(normalWorld, endKeyDir), 0.0);
    // Subtle directional face separation on vertical faces (+X vs +Z) without washing out shadows
    float sideSculpt = 0.62 + 0.38 * (normalWorld.y * 0.5 + 0.5);
    float azimuthRelief = 0.90 + 0.10 * dot(normalWorld.xz, normalize(vec2(-0.6, -0.8)));

    vec3 direct  = vec3(0.36, 0.27, 0.58) * ndl * mix(0.70, 1.0, vertexAo);
    vec3 ambient = vec3(0.052, 0.038, 0.092) * sideSculpt * azimuthRelief * ssao;
    if (nightVision > 0.01) ambient += vec3(0.20, 0.18, 0.28) * nightVision;

    // Monolithic dark obsidian pillars + dramatic eclipse rim/scale lighting on Ender Dragon & End entities
    vec3 V = -viewDirWorld;
    vec3 spec = vec3(0.0);
    float NdotV = max(dot(normalWorld, V), 0.0);
    if (matCode == 20) {
        spec = computeSpecularGGX(normalWorld, V, endKeyDir, 0.44, vec3(0.03)) * vec3(0.22, 0.12, 0.42);
        float rim = pow(1.0 - NdotV, 4.5);
        spec += vec3(0.018, 0.005, 0.048) * rim;
    } else if (matCode == 31 || matCode == 25) {
        // Ender Dragon (31) & End entities (25): crisp eclipse corona rim-light + glossy scale sheen
        // so the dark dragon silhouette & wings stand out clearly against the cosmic nebula sky!
        float isDragon = (matCode == 31) ? 1.0 : 0.42;
        vec3 eclipseDir = normalize(vec3(-0.62, 0.36, -0.69));
        float rim = pow(1.0 - NdotV, mix(3.0, 2.1, isDragon));
        float keyRim = 0.55 + 0.45 * max(dot(normalWorld, eclipseDir), 0.0);
        spec += vec3(0.46, 0.24, 0.95) * rim * keyRim * mix(0.28, 0.95, isDragon);
        spec += computeSpecularGGX(normalWorld, V, eclipseDir, 0.32, vec3(0.07)) * vec3(0.85, 0.55, 1.45) * isDragon;
        // Subtle lift on dragon wing/body scales so dark charcoal textures stay readable at a distance
        ambient += vec3(0.022, 0.014, 0.045) * isDragon;
    }

    float blCurve = pow(blockLight, 2.8) * 1.55 + pow(blockLight, 5.5) * 1.75;
    vec3 blockCol = vec3(0.95, 0.85, 1.20) * blCurve * mix(0.72, 1.0, ssao);
    // Real-time handheld light (torches, lanterns, lava buckets...)
    vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
    if (matCode == 30) {
        vec3 abyss = computeEndPortalAbyssRec2020(playerPos + cameraPosition, viewDirWorld, normalWorld, frameTimeCounter);
        outColor = vec4(abyss, 1.0);
        outOpaqueCopy = outColor;
        return;
    }
    vec3 heldLight = computeHeldLightRec2020(
        heldItemId, heldBlockLightValue, heldItemId2, heldBlockLightValue2,
        -relativeEyePosition - playerPos, normalWorld, matCode == 1, isHand
    ) * mix(0.65, 1.0, ssao);

    vec3 emissive = computeEmissiveRec2020(matCode, albedo2020, blockLight) + glintEmissive;

    // Make bright magenta/purple End Crystal cores, Ender Dragon & Enderman eyes pop cleanly in HDR Rec.2020
    float magentaChroma = min(albedo2020.r, albedo2020.b) - albedo2020.g;
    if ((matCode == 0 || matCode == 25 || matCode == 31) && magentaChroma > 0.14) {
        emissive += vec3(1.85, 0.22, 2.55) * smoothstep(0.14, 0.40, magentaChroma) * 4.5;
    }

    vec3 col = albedo2020 * (direct + ambient + blockCol + heldLight) + spec + emissive;
    outColor = vec4(max(col, vec3(0.0)), 1.0);
    outOpaqueCopy = outColor;
}
