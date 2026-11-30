#version 330 compatibility
#include "lib/config.glsl"
#include "lib/color_rec2020.glsl"
#include "lib/noise.glsl"
#include "lib/shadow_util.glsl"
#include "lib/sky_atmosphere.glsl"
#include "lib/lighting.glsl"

uniform sampler2D colortex0;
uniform sampler2D colortex1;
uniform sampler2D colortex2;
uniform sampler2D depthtex0;
uniform sampler2D shadowtex0;
uniform sampler2D shadowtex1;
uniform sampler2D shadowcolor0;

uniform mat4 gbufferProjection;
uniform mat4 gbufferProjectionInverse;
uniform mat4 gbufferModelViewInverse;
uniform mat4 shadowModelView;
uniform mat4 shadowProjection;

uniform vec3 sunPosition;
uniform vec3 moonPosition;
uniform vec3 shadowLightPosition;
uniform vec3 cameraPosition;
uniform float viewWidth;
uniform float viewHeight;
uniform float frameTimeCounter;
uniform float sunAngle;
uniform float rainStrength;
uniform float wetness;
uniform float nightVision;
uniform int isEyeInWater;
uniform int heldItemId;
uniform int heldItemId2;
uniform int heldBlockLightValue;
uniform int heldBlockLightValue2;
uniform vec3 relativeEyePosition; // cameraPosition - eyePosition (zero in first person)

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

// Lightweight, artifact-free 8-tap Screen-Space Ambient Occlusion (no dark halos!)
float computeSSAO(vec2 uv, vec3 viewPos, vec3 viewNormal, float jitter) {
    float dist = -viewPos.z;
    if (dist > 48.0 || dist < 0.2) return 1.0;

    float radius = clamp(0.45 * (1.0 + dist * 0.03), 0.35, 1.15);
    vec2 projScale = vec2(gbufferProjection[0][0], gbufferProjection[1][1]) * (radius / max(dist, 0.5));
    projScale = clamp(projScale, vec2(0.002), vec2(0.045));

    const int TAPS = 8;
    const float GOLDEN = 2.39996323;
    float occ = 0.0;

    for (int i = 0; i < TAPS; i++) {
        float r = sqrt((float(i) + 0.5) / float(TAPS));
        float a = float(i) * GOLDEN + jitter;
        vec2 sUv = uv + vec2(cos(a), sin(a)) * r * projScale;
        float sDepth = texture(depthtex0, sUv).r;
        if (sDepth >= 0.9999) continue;

        vec3 sPos = screenToView(sUv, sDepth);
        vec3 diff = sPos - viewPos;
        float dLen = length(diff);
        if (dLen < 0.015 || dLen > radius * 1.8) continue;

        float nDot = dot(viewNormal, diff / dLen);
        float rangeCheck = smoothstep(radius * 1.8, radius * 0.25, dLen);
        occ += clamp(nDot - 0.14, 0.0, 1.0) * rangeCheck;
    }

    float ao = 1.0 - clamp((occ / float(TAPS)) * 1.05, 0.0, 0.52);
    float fade = smoothstep(48.0, 28.0, dist);
    return mix(1.0, ao, fade);
}

void main() {
    float depth = texture(depthtex0, vTexCoord).r;
    vec3 viewPos = screenToView(vTexCoord, depth);
    vec3 viewDirView = normalize(viewPos);
    vec3 viewDirWorld = normalize(mat3(gbufferModelViewInverse) * viewDirView);

    vec3 sunDirView  = normalize(sunPosition);
    vec3 moonDirView = normalize(moonPosition);
    vec3 sunDirWorld  = normalize(mat3(gbufferModelViewInverse) * sunDirView);
    vec3 moonDirWorld = normalize(mat3(gbufferModelViewInverse) * moonDirView);

    // Precompute ambient horizon color for clouds & sky hemisphere
    vec3 skyHorizon = computeSkyAtmosphereRec2020(
        normalize(vec3(viewDirWorld.x, 0.08, viewDirWorld.z)),
        sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false
    );

    // Sky pixel: render full physical Rec.2020 atmosphere + sun/moon/stars + volumetric clouds
    if (depth >= 0.999999) {
        vec3 sky = computeSkyAtmosphereRec2020(
            viewDirWorld, sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, true
        );
        vec4 clouds = computeVolumetricCloudsRec2020(
            viewDirWorld, cameraPosition, sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, skyHorizon
        );
        vec3 finalSky = mix(sky, clouds.rgb, clouds.a);
        outColor = vec4(finalSky, 1.0);
        outOpaqueCopy = outColor;
        return;
    }

    // Read G-buffer (albedo is already Linear Rec.2020!)
    vec4 col0Raw    = texture(colortex0, vTexCoord);
    vec3 albedo2020 = min(col0Raw.rgb, vec3(1.0));
    vec3 glintEmissive = vec3(0.0);
    if (col0Raw.a > 1.01) {
        float gAmt = clamp(col0Raw.a - 1.0, 0.0, 1.2);
        glintEmissive = max(col0Raw.rgb - vec3(0.95), vec3(0.0)) * 0.65 + col0Raw.rgb * clamp(gAmt * 0.42, 0.0, 0.65);
    }
    vec4 normRaw    = texture(colortex1, vTexCoord);
    vec4 lmRaw      = texture(colortex2, vTexCoord);

    vec3 normalView = normalize(normRaw.rgb * 2.0 - 1.0);
    float roughness = clamp(normRaw.a, 0.05, 0.96);
    float blockLight = clamp(lmRaw.r, 0.0, 1.0);
    float skyLight   = clamp(lmRaw.g, 0.0, 1.0);
    int matCode      = int(lmRaw.b * 255.0 + 0.5);
    float vertexAo   = mix(0.45, 1.0, clamp(lmRaw.a, 0.0, 1.0));

    vec3 normalWorld = normalize(mat3(gbufferModelViewInverse) * normalView);
    vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
    vec3 worldPos = playerPos + cameraPosition;

    if (matCode == 30) {
        // End Portal & End Gateway: bottomless 3D-parallax cosmic starfield abyss
        vec3 abyss = computeEndPortalAbyssRec2020(worldPos, viewDirWorld, normalWorld, frameTimeCounter);
        outColor = vec4(abyss, 1.0);
        outOpaqueCopy = outColor;
        return;
    }

    // Rain wet-surface effect on upward-facing outdoor surfaces
    float puddleNoise = fbm2D(worldPos.xz * 0.22, 3);
    float wetMask = wetness * smoothstep(0.55, 0.92, skyLight) * smoothstep(0.4, 0.85, normalWorld.y);
    float puddle = smoothstep(0.44, 0.68, puddleNoise) * wetMask;
    roughness = mix(roughness, 0.14, puddle * 0.85);
    albedo2020 *= mix(1.0, 0.78, puddle * 0.6); // Wet porous materials darken naturally

    // Active shadow-casting celestial light (matches Iris shadowLightPosition switchover at sunAngle == 0.5)
    bool isDay = sunAngle < 0.5;
    vec3 lightDirView  = normalize(shadowLightPosition);
    vec3 lightDirWorld = normalize(mat3(gbufferModelViewInverse) * lightDirView);

    vec3 directColor = isDay
        ? getSunLightColorRec2020(sunDirWorld.y, rainStrength) * 3.25
        : getMoonLightColorRec2020(moonDirWorld.y, rainStrength) * 0.26 * NIGHT_BRIGHTNESS;

    float NdotL = dot(normalWorld, lightDirWorld);
    float diffTerm = max(NdotL, 0.0);

    bool isHand = depth < 0.56;

    // Real-time 12-tap Vogel-disk PCF shadow with normal offset bias (sampled on hand too so caves shade hand!)
    float jitter = ign(gl_FragCoord.xy) * 6.2831853;
    float camDist = length(playerPos);
    vec3 shadowOffsetPos = playerPos + normalWorld * (0.035 + camDist * 0.0014);
    vec3 shadowViewPos = (shadowModelView * vec4(shadowOffsetPos, 1.0)).xyz;
    vec4 shadowClip = shadowProjection * vec4(shadowViewPos, 1.0);
    vec3 shadowClipPos = shadowClip.xyz / shadowClip.w;

    float fallbackShadow = smoothstep(0.35, 0.88, skyLight);
    vec3 shadow = vec3(fallbackShadow);
    if (diffTerm > 0.001 || matCode == 1) {
        shadow = sampleSoftShadow(
            shadowtex0, shadowtex1, shadowcolor0,
            shadowClipPos, max(NdotL, 0.05), jitter, SHADOW_SOFTNESS, fallbackShadow
        );
    }

    // Direct Diffuse + Foliage Subsurface Scattering (backlit leaves glow warmly in HDR!)
    vec3 directDiffuse = albedo2020 * directColor * diffTerm * shadow;
    if (matCode == 1) {
        float backLight = pow(clamp(dot(viewDirWorld, lightDirWorld), 0.0, 1.0), 3.0);
        float wrapLight = max(0.0, (dot(normalWorld, lightDirWorld) + 0.55) / 1.55);
        vec3 sss = albedo2020 * directColor * (wrapLight * 0.24 + backLight * 0.52) * shadow;
        directDiffuse += sss;
    }

    // GGX Microfacet Specular (crisp sunlit & torchlit metallic highlights on metals, ores, glass, wet puddles!)
    vec3 V = -viewDirWorld;
    float oreShiny = (matCode == 21) ? smoothstep(0.55, 0.18, roughness) : 0.0;
    bool isHighMetal = (matCode == 23);
    float metalMask = isHighMetal ? 1.0 : ((matCode == 20) ? 0.72 : oreShiny);
    // Conductors conserve energy: reduce flat diffuse so mirror/brushed reflections dominate
    float diffuseScale = isHighMetal ? 0.36 : ((matCode == 20) ? 0.72 : mix(1.0, 0.45, oreShiny));
    directDiffuse *= diffuseScale;

    vec3 F0 = vec3(0.03);
    if (isHighMetal) {
        F0 = clamp(albedo2020 * 1.18 + vec3(0.08), vec3(0.22), vec3(0.98));
    } else if (matCode == 20) {
        // Semi-polished dielectric/stone (obsidian stays deep volcanic glass F0~0.04, not smoky grey!)
        F0 = mix(vec3(0.04), clamp(albedo2020 * 1.05, vec3(0.03), vec3(0.85)), 0.55);
    } else if (matCode == 21) {
        F0 = mix(vec3(0.03), clamp(albedo2020 * 1.25 + vec3(0.12), vec3(0.16), vec3(0.95)), oreShiny);
    } else if (matCode == 22) {
        F0 = vec3(0.06);
    }
    if (puddle > 0.05) F0 = mix(F0, vec3(0.025), puddle);
    float specBoost = isHighMetal ? 2.15 : (1.0 + metalMask * 0.65);
    vec3 directSpecular = computeSpecularGGX(normalWorld, V, lightDirWorld, roughness, F0) * directColor * shadow * specBoost;

    // Physically-grounded Sky Hemisphere Ambient in Linear Rec.2020
    vec3 skyZenithAmb = computeSkyAtmosphereRec2020(
        vec3(0.0, 1.0, 0.0), sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false
    );
    float upFactor = normalWorld.y * 0.5 + 0.5;
    vec3 skyIrradiance = mix(skyHorizon * 0.32, skyZenithAmb * 0.44 + skyHorizon * 0.22, upFactor);

    // Smooth nonlinear skylight falloff so deep caves stay authentically dark!
    float skyFalloff = pow(skyLight, 2.35);
    float ssao = (isHand ? 1.0 : computeSSAO(vTexCoord, viewPos, normalView, jitter)) * vertexAo;
    vec3 skyAmbient = albedo2020 * skyIrradiance * skyFalloff * ssao * 0.78 * diffuseScale;

    // Subtle cave bounce floor (authentic dark-room OLED depth, never crushed to pure 0 or lifted flat grey)
    vec3 caveFloor = albedo2020 * vec3(0.0022, 0.0028, 0.0042) * NIGHT_BRIGHTNESS * ssao;
    if (nightVision > 0.01) {
        caveFloor += albedo2020 * vec3(0.18, 0.20, 0.24) * nightVision;
    }

    // Warm 2250K Rec.2020 Blocklight (torches, lanterns, lava cast rich warm golden light!)
    float blCurve = pow(blockLight, 3.1) * 1.45 + pow(blockLight, 6.0) * 1.85;
    vec3 blockLightCol = blackbodyRec2020(2250.0);
    // Modulate blocklight gently by face orientation for 3D shape modeling
    float faceSculpt = 0.78 + 0.22 * abs(normalWorld.y);
    vec3 blockDiffuse = albedo2020 * blockLightCol * blCurve * faceSculpt * mix(0.65, 1.0, ssao) * diffuseScale;

    // Real-time handheld light (torches, lanterns, lava buckets...), faded in full daylight like an adapted eye
    vec3 heldLight = computeHeldLightRec2020(
        heldItemId, heldBlockLightValue, heldItemId2, heldBlockLightValue2,
        -relativeEyePosition - playerPos, normalWorld, matCode == 1, isHand
    );
    float daylight = skyFalloff * smoothstep(-0.04, 0.14, sunDirWorld.y);
    vec3 heldDiffuse = albedo2020 * heldLight * mix(0.65, 1.0, ssao) * (1.0 - 0.6 * daylight) * diffuseScale;

    // Metallic & ore sheen from handheld light + nearby warm blocklight so ores & metals gleam in caves!
    vec3 localSpec = vec3(0.0);
    if (metalMask > 0.05 || matCode == 22) {
        float specRough = isHighMetal ? max(roughness, 0.09) : max(roughness, 0.16);
        float handGain = isHighMetal ? 2.9 : 1.8;
        float blockGain = isHighMetal ? 0.95 : 0.35;
        float NdotV = max(dot(normalWorld, V), 0.0);
        float graze = isHighMetal ? (0.35 + 0.65 * pow(1.0 - NdotV, 2.5)) : (0.10 + 0.90 * pow(1.0 - NdotV, 3.5));
        vec3 handSpec = computeSpecularGGX(normalWorld, V, normalize(-relativeEyePosition - playerPos), specRough, F0) * heldLight * handGain;
        vec3 blockSpec = fresnelSchlick(NdotV, F0) * blockLightCol * blCurve * (1.0 - roughness) * blockGain * graze;
        localSpec = (handSpec + blockSpec) * max(metalMask, (matCode == 22) ? 0.65 : 0.0);
    }

    // Wet/polished/metallic/glass reflection of sky hemisphere (high-polish metals reflect sun disc & crisp horizon!)
    vec3 envSpec = vec3(0.0);
    if (roughness < 0.45) {
        vec3 reflDir = reflect(viewDirWorld, normalWorld);
        vec3 envSky = computeSkyAtmosphereRec2020(reflDir, sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, isHighMetal);
        // Subtle ground bounce on downward-facing reflection rays so vertical metal faces have rich contrast
        float groundMix = smoothstep(0.04, -0.35, reflDir.y);
        vec3 groundBounce = skyHorizon * 0.24 * (0.45 + 0.55 * daylight);
        envSky = mix(envSky, groundBounce, groundMix * 0.72);
        vec3 Fenv = fresnelSchlick(max(dot(normalWorld, V), 0.0), F0);
        float smoothFac = (1.0 - roughness) * (1.0 - roughness);
        float envGain = isHighMetal ? 1.65 : ((matCode == 20 || matCode == 21) ? 1.15 : ((matCode == 22) ? 0.95 : 0.55));
        // Keep a subtle indoor metallic sheen even at low skylight via skyFalloff floor for high-polish metals
        float envVis = isHighMetal ? mix(0.10, 1.0, skyFalloff) : skyFalloff;
        envSpec = envSky * Fenv * smoothFac * envVis * envGain;
    }

    // Emissive surface self-emission (authentic wide-gamut Rec.2020 HDR light sources!)
    vec3 emissive = computeEmissiveRec2020(matCode, albedo2020, blockLight) + glintEmissive;

    vec3 totalRadiance = directDiffuse + directSpecular + skyAmbient + caveFloor + blockDiffuse + heldDiffuse + localSpec + envSpec + emissive;
    totalRadiance = max(totalRadiance, vec3(0.0));

    outColor = vec4(totalRadiance, 1.0);
    outOpaqueCopy = outColor;
}
