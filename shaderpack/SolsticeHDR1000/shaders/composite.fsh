#version 330 compatibility
#include "lib/config.glsl"
#include "lib/color_rec2020.glsl"
#include "lib/noise.glsl"
#include "lib/shadow_util.glsl"
#include "lib/sky_atmosphere.glsl"
#include "lib/water.glsl"
#include "lib/lighting.glsl"

uniform sampler2D colortex0;  // Live HDR scene (includes post-deferred forward weather, outlines, entities, particles!)
uniform sampler2D colortex1;  // View normal + roughness (water: whitewater mask)
uniform sampler2D colortex2;  // Translucent metadata (blockLight, skyLight, type, alpha)
uniform sampler2D colortex3;  // Clean read-only opaque lit HDR Rec.2020 scene from deferred.fsh (for refraction & SSR!)
uniform sampler2D colortex4;  // Translucent surface albedo from gbuffers_water (water: .a = steepness)
uniform sampler2D depthtex0;  // Frontmost depth (includes water/glass)
uniform sampler2D depthtex1;  // Opaque depth behind translucent geometry
uniform sampler2D shadowtex0;  // Shadow map for volumetric sunbeams (all casters)
uniform sampler2D shadowtex1;  // Opaque-only shadow map for whitewater & colored godrays
uniform sampler2D shadowcolor0;// Stained-glass shadow tint for colored volumetric shafts

uniform mat4 gbufferProjection;
uniform mat4 gbufferProjectionInverse;
uniform mat4 gbufferModelViewInverse;
uniform mat4 shadowModelView;
uniform mat4 shadowProjection;

uniform vec3 sunPosition;
uniform vec3 moonPosition;
uniform vec3 shadowLightPosition;
uniform vec3 cameraPosition;
uniform float far;
uniform float near;
uniform float fogEnd;
uniform float frameTimeCounter;
uniform float sunAngle;
uniform float rainStrength;
uniform float blindness;
uniform float darknessFactor;
uniform int isEyeInWater;

in vec2 vTexCoord;

/*
const int colortex0Format = RGBA16F;
const int colortex1Format = RGBA16F;
const int colortex2Format = RGBA16F;
const int colortex3Format = RGBA16F;
const int colortex4Format = RGBA16F;
const int colortex5Format = RGBA16F;
*/

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

vec3 screenToView(vec2 uv, float depth) {
    vec3 ndc = vec3(uv, depth) * 2.0 - 1.0;
    vec4 vp = gbufferProjectionInverse * vec4(ndc, 1.0);
    return vp.xyz / vp.w;
}

bool viewToScreenSafe(vec3 viewPos, out vec3 sc) {
    vec4 clip = gbufferProjection * vec4(viewPos, 1.0);
    if (clip.w <= 0.0001) {
        sc = vec3(-1.0);
        return false;
    }
    sc = (clip.xyz / clip.w) * 0.5 + 0.5;
    return true;
}

// Screen-Space Reflections for water & glass (reflects terrain, trees, lanterns, torches, lava!)
vec4 traceWaterSSR(vec3 startViewPos, vec3 reflDirView, float jitter) {
    vec3 rayPos = startViewPos + reflDirView * 0.14;
    float stepSize = 0.42;

    for (int i = 0; i < 28; i++) {
        vec3 nextPos = rayPos + reflDirView * stepSize * (0.75 + 0.5 * jitter);
        vec3 sc;
        if (!viewToScreenSafe(nextPos, sc) || sc.x < 0.0 || sc.x > 1.0 || sc.y < 0.0 || sc.y > 1.0 || sc.z < 0.0 || sc.z > 1.0) {
            return vec4(0.0);
        }

        float sceneDepth = texture(depthtex1, sc.xy).r;
        if (sceneDepth < 0.9999) {
            vec3 sceneView = screenToView(sc.xy, sceneDepth);
            float dz = sceneView.z - nextPos.z;
            if (dz > 0.0 && dz < stepSize * 2.5 + 0.35) {
                vec3 lo = rayPos;
                vec3 hi = nextPos;
                for (int b = 0; b < 4; b++) {
                    vec3 mid = 0.5 * (lo + hi);
                    vec3 msc;
                    if (!viewToScreenSafe(mid, msc)) break;
                    float md = texture(depthtex1, msc.xy).r;
                    vec3 mv = screenToView(msc.xy, md);
                    if (mv.z > mid.z) hi = mid; else lo = mid;
                }
                vec3 hitSc;
                if (!viewToScreenSafe(hi, hitSc)) return vec4(0.0);
                vec2 edgeDist = min(hitSc.xy, 1.0 - hitSc.xy);
                float edgeFade = smoothstep(0.0, 0.08, min(edgeDist.x, edgeDist.y));
                vec3 hitCol = texture(colortex3, hitSc.xy).rgb;
                return vec4(hitCol, edgeFade);
            }
        }
        rayPos = nextPos;
        stepSize *= 1.15;
    }
    return vec4(0.0);
}

// True 3D Volumetric Godrays (crepuscular sunlight, moonlight, stained-glass & underwater shafts)
vec3 computeVolumetricRays(vec3 playerEndPos, vec3 viewDirWorld, vec3 sunDirWorld, vec3 moonDirWorld, float jitter, bool underwater) {
    if (VOLUMETRIC_RAYS <= 0.01) return vec3(0.0);

    bool isDay = sunAngle < 0.5;
    vec3 lightDirWorld = normalize(mat3(gbufferModelViewInverse) * normalize(shadowLightPosition));
    float elev = lightDirWorld.y;
    float elevFade = smoothstep(-0.03, 0.07, elev);
    if (elevFade <= 0.001) return vec3(0.0);

    float rayLimit = underwater ? 48.0 : 115.0;
    float maxDist = min(length(playerEndPos), rayLimit);
    if (maxDist < 1.5) return vec3(0.0);

    // Dual-lobe Henyey-Greenstein phase: strong forward Mie peak + broad side-scatter lobe
    float cosTheta = dot(viewDirWorld, lightDirWorld);
    float phaseFwd  = hgPhase(cosTheta, underwater ? 0.74 : 0.78);
    float phaseWide = hgPhase(cosTheta, 0.25);
    float phase = min(mix(phaseWide, phaseFwd, 0.76), 3.6);

    // Golden-hour sunrise/sunset boost for lush warm crepuscular shafts
    float goldenBoost = isDay ? (1.0 + smoothstep(0.36, 0.04, sunDirWorld.y) * 1.65) : 1.0;

    // Shadow projection is orthographic: compute endpoints once instead of 2x mat4 per step!
    vec4 sStartClip = shadowProjection * (shadowModelView * vec4(0.0, 0.0, 0.0, 1.0));
    vec4 sEndClip   = shadowProjection * (shadowModelView * vec4(viewDirWorld * maxDist, 1.0));
    vec3 sStart = sStartClip.xyz / sStartClip.w;
    vec3 sEnd   = sEndClip.xyz / sEndClip.w;

    const int STEPS = 12;
    vec3 litAccum = vec3(0.0);
    float prevT = 0.0;
    float extRate = underwater ? 0.042 : 0.012;

    for (int i = 0; i < STEPS; i++) {
        // Hybrid linear/quadratic distribution: dense near-field sampling for crisp shafts through arches & trees
        float u = (float(i) + jitter) / float(STEPS);
        float frac = mix(u, u * u, 0.42);
        float t = maxDist * frac;
        float dt = max(t - prevT, 0.0);
        prevT = t;

        vec3 sPos = mix(sStart, sEnd, frac);
        vec2 edge = abs(sPos.xy);
        float edgeFade = 1.0 - smoothstep(0.84, 0.98, max(edge.x, edge.y));
        if (edgeFade > 0.001 && abs(sPos.z) < 0.99) {
            vec2 distXY = distortShadowPos(sPos.xy);
            vec3 sCoord = vec3(distXY * 0.5 + 0.5, sPos.z * 0.5 + 0.5);
            float dAll = texture(shadowtex0, sCoord.xy).r;

            vec3 sampleTrans = vec3(0.0);
            if (sCoord.z - 0.0012 < dAll) {
                sampleTrans = vec3(1.0);
            } else if (!underwater) {
                float dOpaque = texture(shadowtex1, sCoord.xy).r;
                if (sCoord.z - 0.0012 < dOpaque) {
                    // Colored HDR volumetric shaft through stained glass!
                    vec4 sc = texture(shadowcolor0, sCoord.xy);
                    sampleTrans = mix(vec3(1.0), pow(max(sc.rgb, vec3(0.05)), vec3(1.8)), clamp(sc.a * 1.15, 0.0, 0.94));
                }
            }

            if (sampleTrans.r + sampleTrans.g + sampleTrans.b > 0.001) {
                float worldY = cameraPosition.y + viewDirWorld.y * t;
                float heightDensity = underwater ? 1.0 : mix(1.18, 0.72, clamp((worldY - 62.0) / 140.0, 0.0, 1.0));
                float ext = exp(-t * extRate);
                litAccum += sampleTrans * (dt / rayLimit) * ext * heightDensity * edgeFade;
            }
        }
    }

    vec3 lightCol;
    float baseStrength;
    if (underwater) {
        lightCol = isDay
            ? getSunLightColorRec2020(sunDirWorld.y, rainStrength) * vec3(0.32, 0.88, 1.15)
            : getMoonLightColorRec2020(moonDirWorld.y, rainStrength) * vec3(0.28, 0.65, 1.0) * 0.35;
        baseStrength = 0.75;
    } else if (isDay) {
        lightCol = getSunLightColorRec2020(sunDirWorld.y, rainStrength);
        // Crisp 3D shafts at noon, lush golden crepuscular rays at sunrise/sunset, soft mist in rain
        baseStrength = 0.42 * goldenBoost * mix(1.0, 0.72, rainStrength);
    } else {
        lightCol = getMoonLightColorRec2020(moonDirWorld.y, rainStrength);
        baseStrength = 0.11 * NIGHT_BRIGHTNESS * mix(1.0, 0.55, rainStrength);
    }

    return lightCol * litAccum * phase * baseStrength * VOLUMETRIC_RAYS * elevFade;
}

// Screen-space radial crepuscular godrays streaming through tree canopies, arches & mountain ridges
vec3 computeCrepuscularShafts(vec2 uv, vec3 viewDirWorld, vec3 sunDirWorld, vec3 moonDirWorld, float jitter) {
    if (VOLUMETRIC_RAYS <= 0.01) return vec3(0.0);

    bool useSun = sunDirWorld.y > -0.05;
    vec3 celestialViewPos = useSun ? sunPosition : moonPosition;
    vec3 celestialDirWorld = useSun ? sunDirWorld : moonDirWorld;
    float elevFade = smoothstep(-0.04, 0.05, celestialDirWorld.y);
    if (elevFade <= 0.001) return vec3(0.0);

    // Only active when looking generally toward the sun/moon
    float cosTheta = dot(viewDirWorld, celestialDirWorld);
    float facingFade = smoothstep(0.18, 0.62, cosTheta);
    if (facingFade <= 0.001) return vec3(0.0);

    vec4 clip = gbufferProjection * vec4(celestialViewPos, 1.0);
    if (clip.w <= 0.0001) return vec3(0.0);
    vec2 sunUV = (clip.xy / clip.w) * 0.5 + 0.5;

    // Limit ray march vector length so shafts stay tight & crisp
    vec2 toSun = sunUV - uv;
    float distToSun = length(toSun);
    if (distToSun > 1.15) return vec3(0.0);
    vec2 marchVec = toSun * min(1.0, 0.58 / max(distToSun, 1e-4));

    const int RADIAL_STEPS = 14;
    vec2 stepUV = marchVec / float(RADIAL_STEPS);
    vec2 sampleUV = uv + stepUV * jitter;

    vec3 accum = vec3(0.0);
    float weight = 1.0;
    float totalWeight = 0.0;

    for (int i = 0; i < RADIAL_STEPS; i++) {
        if (sampleUV.x >= 0.0 && sampleUV.x <= 1.0 && sampleUV.y >= 0.0 && sampleUV.y <= 1.0) {
            // Only sky/gaps near the sun's corona emit crepuscular rays -> keeps tree & arch silhouettes crisp!
            float sDist = length(sampleUV - sunUV);
            float corona = exp(-sDist * 4.2);
            if (corona > 0.015) {
                float d0 = texture(depthtex0, sampleUV).r;
                if (d0 >= 0.9999) {
                    accum += vec3(weight * corona);
                } else {
                    float d1 = texture(depthtex1, sampleUV).r;
                    if (d1 >= 0.9999) {
                        vec4 gSurf = texture(colortex4, sampleUV);
                        vec3 glassTint = mix(vec3(1.0), clamp(gSurf.rgb * 1.4, vec3(0.15), vec3(1.0)), clamp(gSurf.a, 0.0, 0.85));
                        accum += glassTint * (weight * corona * 0.72);
                    }
                }
            }
        }
        totalWeight += weight;
        weight *= 0.905;
        sampleUV += stepUV;
    }

    vec3 shaftMask = accum / max(totalWeight, 1e-4);
    float radialFalloff = exp(-distToSun * 1.35) * 0.90 + 0.10;
    float goldenBoost = useSun ? (1.0 + smoothstep(0.35, 0.02, sunDirWorld.y) * 0.95) : 1.0;

    vec3 rayCol = useSun
        ? getSunLightColorRec2020(sunDirWorld.y, rainStrength) * 0.62 * goldenBoost
        : getMoonLightColorRec2020(moonDirWorld.y, rainStrength) * 0.16 * NIGHT_BRIGHTNESS;

    return rayCol * shaftMask * radialFalloff * facingFade * elevFade * VOLUMETRIC_RAYS * mix(1.0, 0.45, rainStrength);
}

// Cheap 4-tap opaque shadow for whitewater (ignores water so falls never shadow themselves)
float waterfallShadow(vec3 playerPos, vec3 N, float jitter, float fallback) {
    vec3 sView = (shadowModelView * vec4(playerPos + N * 0.12, 1.0)).xyz;
    vec4 sClip = shadowProjection * vec4(sView, 1.0);
    vec3 sPos = sClip.xyz / sClip.w;
    float edgeFade = 1.0 - smoothstep(0.82, 0.99, max(abs(sPos.x), abs(sPos.y)));
    if (edgeFade <= 0.0 || abs(sPos.z) >= 1.0) return fallback;
    float lit = 0.0;
    for (int i = 0; i < 4; i++) {
        float a = (float(i) + jitter) * 1.5707963;
        vec2 uv = distortShadowPos(sPos.xy) * 0.5 + 0.5 + vec2(cos(a), sin(a)) * (1.2 / float(shadowMapResolution));
        lit += step(sPos.z * 0.5 + 0.5 - 0.0012, texture(shadowtex1, uv).r);
    }
    return mix(fallback, lit * 0.25, edgeFade);
}

void main() {
    float depth0 = texture(depthtex0, vTexCoord).r;
    float depth1 = texture(depthtex1, vTexCoord).r;

    vec3 viewPos = screenToView(vTexCoord, depth0);
    vec3 viewDirView = normalize(viewPos);
    vec3 viewDirWorld = normalize(mat3(gbufferModelViewInverse) * viewDirView);
    vec3 V = -viewDirWorld;
    vec3 playerPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz;
    float dist = length(playerPos);

    vec3 sunDirWorld   = normalize(mat3(gbufferModelViewInverse) * normalize(sunPosition));
    vec3 moonDirWorld  = normalize(mat3(gbufferModelViewInverse) * normalize(moonPosition));
    vec3 lightDirWorld = normalize(mat3(gbufferModelViewInverse) * normalize(shadowLightPosition));
    bool isDay = sunAngle < 0.5;

    float jitter = ign(gl_FragCoord.xy + vec2(fract(frameTimeCounter) * 53.0, 19.0));

    // Start from live colortex0 so post-deferred forward passes (rain, snow, outlines,
    // translucent players/slimes, particles, beacon beams, block cracks) are preserved!
    vec3 scene = texture(colortex0, vTexCoord).rgb;

    // ========== TRANSLUCENT SHADING (WATER, STAINED GLASS, ICE, PORTALS) ==========
    if (depth0 < depth1) {
        vec4 meta = texture(colortex2, vTexCoord);
        float transType = meta.b;

        if (transType > 0.30) {
            vec4 surf = texture(colortex4, vTexCoord);
            vec4 normRaw = texture(colortex1, vTexCoord);
            vec3 nView = normalize(normRaw.rgb * 2.0 - 1.0);
            vec3 nWorld = normalize(mat3(gbufferModelViewInverse) * nView);
            float blockLight = clamp(meta.r, 0.0, 1.0);
            float skyLight   = clamp(meta.g, 0.0, 1.0);

            if (transType > 0.85) {
                // --- PHYSICALLY-BASED HDR1000 REC.2020 WATER ---
                float steep = clamp(surf.a, 0.0, 1.0);    // 1 = vertical waterfall face
                float foam  = clamp(normRaw.a, 0.0, 1.0); // whitewater streaks
                bool backFacing = dot(nWorld, V) < 0.0;
                // Any face seen from inside the water (surface above, or a vertical wall of it) exits into air
                bool lookingUpFromUnderwater = (isEyeInWater == 1) && (backFacing || steep > 0.5);
                if (isEyeInWater == 1 && backFacing) {
                    nWorld = -nWorld;
                    nView = -nView;
                }

                // Detect true vertical waterfalls plunging into standing water -> subtle splash ripples & frothy foam collar!
                // Require the vertical face to rise above the pool surface so 1-block shoreline lips never trigger white triangles.
                float splashProx = 0.0;
                vec2 splashDirXZ = vec2(0.0);
                if (steep < 0.25 && !lookingUpFromUnderwater && dist < 64.0) {
                    vec3 currWorldPos = playerPos + cameraPosition;
                    float baseR = clamp(1.15 / max(-viewPos.z, 1.2), 0.006, 0.060);
                    const vec2 dirs[8] = vec2[8](
                        vec2( 0.0,  0.55), vec2( 0.0,  1.05),
                        vec2(-0.50, 0.50), vec2( 0.50, 0.50),
                        vec2(-0.90, 0.35), vec2( 0.90, 0.35),
                        vec2(-0.60, 0.95), vec2( 0.60, 0.95)
                    );
                    for (int s = 0; s < 8; s++) {
                        vec2 sUv = clamp(vTexCoord + dirs[s] * baseR, vec2(0.001), vec2(0.999));
                        float nSteep = texture(colortex4, sUv).a;
                        float nType  = texture(colortex2, sUv).b;
                        if (nType > 0.85 && nSteep > 0.75) {
                            float nDepth = texture(depthtex0, sUv).r;
                            vec3 nViewP = screenToView(sUv, nDepth);
                            float d3 = length(nViewP - viewPos);
                            if (d3 < 2.2) {
                                vec3 nWorldP = (gbufferModelViewInverse * vec4(nViewP, 1.0)).xyz + cameraPosition;
                                // Must be a real falling sheet rising above the pool (not a shallow shoreline step)
                                float rise = smoothstep(0.28, 0.75, nWorldP.y - currWorldPos.y);
                                float w = (1.0 - smoothstep(0.15, 2.2, d3)) * nSteep * rise;
                                if (w > splashProx) {
                                    splashProx = w;
                                    splashDirXZ = currWorldPos.xz - nWorldP.xz;
                                }
                            }
                        }
                    }
                    if (splashProx > 0.02) {
                        float rDist = max(length(splashDirXZ), 0.05);
                        vec2 radDir = splashDirXZ / rDist;
                        // Outward-radiating concentric splash waves + gentle churn near the plunge zone
                        float wave = sin(rDist * 13.0 - frameTimeCounter * 10.5) * exp(-rDist * 0.85);
                        float churn = (valueNoise2D(currWorldPos.xz * 4.2 - radDir * frameTimeCounter * 3.2) - 0.5) * 1.1;
                        float perturb = (wave * 0.24 + churn * 0.18) * splashProx;
                        nWorld = normalize(nWorld + vec3(radDir.x * perturb, 0.0, radDir.y * perturb));
                        nView  = normalize(transpose(mat3(gbufferModelViewInverse)) * nWorld);
                        // Delicate aerated whitewater foam ring (never opaque white polygons)
                        float bubbleNoise = valueNoise2D(currWorldPos.xz * 4.5 - radDir * frameTimeCounter * 2.6) * 0.65
                                          + valueNoise2D(currWorldPos.xz * 9.5 + vec2(frameTimeCounter * 1.8, -frameTimeCounter * 1.4)) * 0.35;
                        float coreFoam = smoothstep(0.45, 0.92, splashProx * 0.85 + (bubbleNoise - 0.45) * 0.55);
                        float ringFoam = smoothstep(0.62, 0.95, wave * 0.5 + 0.5) * splashProx * 0.32 * bubbleNoise;
                        foam = max(foam, clamp(coreFoam * 0.62 + ringFoam, 0.0, 0.72));
                    }
                }

                // Vertical faces are axis-aligned: refract only by the ripple, not by the face orientation itself
                vec3 faceN = abs(nWorld.x) > abs(nWorld.z) ? vec3(sign(nWorld.x), 0.0, 0.0) : vec3(0.0, 0.0, sign(nWorld.z));
                vec2 rippleXY = (transpose(mat3(gbufferModelViewInverse)) * (nWorld - faceN)).xy;
                vec2 refractOffset = mix(nView.xy * 0.016, rippleXY * 0.045, steep) / max(-viewPos.z * 0.18, 1.0);
                vec2 refractUv = clamp(vTexCoord + refractOffset, vec2(0.001), vec2(0.999));

                float bgDepth = texture(depthtex1, refractUv).r;
                vec3 bgViewPos = screenToView(refractUv, bgDepth);
                if (bgViewPos.z > viewPos.z - 0.02) {
                    refractUv = vTexCoord;
                    bgDepth = depth1;
                    bgViewPos = screenToView(vTexCoord, depth1);
                }

                vec3 bgScene = texture(colortex3, refractUv).rgb;
                float NdotV = max(dot(nWorld, V), 0.0);

                if (lookingUpFromUnderwater) {
                    // Underwater looking up: air above has NO Beer-Lambert water absorption;
                    // apply Snell's window (total internal reflection beyond ~48.6 deg)!
                    float snellTir = smoothstep(0.72, 0.56, NdotV);
                    vec3 uwReflect = vec3(0.015, 0.12, 0.22) * (isDay ? 0.55 : 0.08) * skyLight;
                    scene = mix(bgScene, uwReflect, snellTir * 0.85);
                } else {
                    float waterThickness = max(length(bgViewPos - viewPos), 0.15);
                    // A falling sheet is about a block thick: never absorb over the open air behind it
                    float sheet = min(waterThickness, 0.9) + min(max(waterThickness - 0.9, 0.0) * 0.06, 0.9);
                    waterThickness = mix(waterThickness, sheet, steep);
                    vec3 bgWorldPos = (gbufferModelViewInverse * vec4(bgViewPos, 1.0)).xyz + cameraPosition;

                    if (isDay && waterThickness < 14.0) {
                        float caustics = computeWaterCaustics(bgWorldPos, sunDirWorld, frameTimeCounter)
                            * smoothstep(14.0, 0.4, waterThickness)
                            * smoothstep(0.02, 0.25, sunDirWorld.y)
                            * (1.0 - rainStrength * 0.8) * skyLight * (1.0 - steep);
                        bgScene += bgScene * getSunLightColorRec2020(sunDirWorld.y, rainStrength) * caustics * 0.85;
                    }

                    vec3 absorptionCoeff = vec3(0.38, 0.115, 0.052);
                    vec3 transmittance = exp(-waterThickness * absorptionCoeff);
                    vec3 deepScatter = vec3(0.006, 0.032, 0.068) * (isDay ? 0.48 : 0.05) * skyLight;
                    vec3 refracted = bgScene * transmittance + deepScatter * (1.0 - transmittance);

                    vec3 reflDirWorld = reflect(viewDirWorld, nWorld);
                    float reflDownY = reflDirWorld.y;
                    if (reflDirWorld.y < 0.01) reflDirWorld.y = 0.01;
                    reflDirWorld = normalize(reflDirWorld);
                    vec3 skyHor = computeSkyAtmosphereRec2020(
                        normalize(vec3(reflDirWorld.x, 0.08, reflDirWorld.z)),
                        sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false
                    );
                    vec3 skyRefl = computeSkyAtmosphereRec2020(
                        reflDirWorld, sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false
                    );
                    vec4 cloudRefl = computeVolumetricCloudsRec2020(
                        reflDirWorld, cameraPosition, sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, skyHor
                    );
                    vec3 envRefl = mix(skyRefl, cloudRefl.rgb, cloudRefl.a) * pow(skyLight, 1.5);
                    // Vertical faces also reflect what lies BELOW the horizon: fade to a water/ground tone
                    envRefl = mix(envRefl, (skyHor * vec3(0.26, 0.34, 0.38)) * pow(skyLight, 1.5),
                        steep * (1.0 - smoothstep(-0.35, 0.06, reflDownY)));

                    if (isEyeInWater == 0) {
                        vec3 reflDirView = reflect(viewDirView, nView);
                        vec4 ssr = traceWaterSSR(viewPos, reflDirView, jitter);
                        // Rays bouncing back towards the camera have no valid screen data on vertical faces
                        float ssrTrust = mix(1.0, 1.0 - smoothstep(-0.35, 0.25, reflDirView.z), steep);
                        envRefl = mix(envRefl, ssr.rgb, ssr.a * 0.90 * ssrTrust);
                    }

                    // Crisp GGX Solar/Lunar Specular Sparkle (shimmering HDR1000 sun path: 700-980 nits!)
                    vec3 directCol = isDay
                        ? getSunLightColorRec2020(sunDirWorld.y, rainStrength) * 5.2
                        : getMoonLightColorRec2020(moonDirWorld.y, rainStrength) * 0.65;
                    vec3 sunGlint = computeSpecularGGX(nWorld, V, lightDirWorld, mix(0.042, 0.17, steep), vec3(0.02)) * directCol * pow(skyLight, 1.6);

                    float fresnel = clamp(0.02 + 0.98 * pow(1.0 - NdotV, 5.0), 0.02, 0.92);
                    fresnel = mix(fresnel, min(fresnel, 0.58), steep); // ripples break up grazing mirrors on falls

                    if (steep > 0.001 || foam > 0.005) {
                        // Aerated water: waterfall whitewater streaks OR standing-water splash foam collar!
                        vec3 shadowN = (steep > 0.001) ? faceN : vec3(0.0, 1.0, 0.0);
                        float fallShadow = waterfallShadow(playerPos, shadowN, jitter, smoothstep(0.35, 0.88, skyLight));
                        sunGlint *= mix(1.0, fallShadow, max(steep, splashProx * 0.5));
                        vec3 sunE = directCol * (isDay ? 0.28 : 0.35 * NIGHT_BRIGHTNESS) * fallShadow
                            * (0.25 + 0.75 * max((dot(nWorld, lightDirWorld) + 0.35) / 1.35, 0.0));
                        vec3 zenith = computeSkyAtmosphereRec2020(
                            vec3(0.0, 1.0, 0.0), sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false);
                        vec3 skyE = (zenith * 0.40 + skyHor * 0.24) * pow(skyLight, 2.35);
                        vec3 blockE = blackbodyRec2020(2250.0) * pow(blockLight, 2.8) * 0.8;
                        vec3 irradiance = sunE + skyE + blockE;
                        float bodyVeil = max(0.22 * steep, 0.18 * splashProx);
                        refracted = mix(refracted, irradiance * vec3(0.28, 0.46, 0.54), bodyVeil);
                        refracted = mix(refracted, irradiance * vec3(0.72, 0.80, 0.85), foam * 0.52);
                        fresnel *= 1.0 - 0.65 * foam;
                    }
                    scene = mix(refracted, envRefl, fresnel) + sunGlint;
                }
            } else {
                // --- ARCHITECTURAL STAINED GLASS, TINTED GLASS, ICE, NETHER PORTAL ---
                // Subtle physical glass refraction offset so panes bend background light like real glass
                vec2 glassRefractUv = clamp(vTexCoord + nView.xy * 0.007 / max(-viewPos.z * 0.22, 1.0), vec2(0.001), vec2(0.999));
                float gBgDepth = texture(depthtex1, glassRefractUv).r;
                if (screenToView(glassRefractUv, gBgDepth).z > viewPos.z - 0.02) {
                    glassRefractUv = vTexCoord;
                }
                vec3 opaqueBg = texture(colortex3, glassRefractUv).rgb;
                vec3 albedo2020 = surf.rgb;
                float alpha = clamp(meta.a, 0.05, 0.98);
                bool isPortal = transType > 0.58;

                // Crystal-clear jewel-like light filtration (no milky plastic wash!)
                vec3 filterTint = mix(vec3(1.0), clamp(albedo2020 * 1.85 + vec3(0.06), vec3(0.05), vec3(1.0)), clamp(alpha * 0.85, 0.0, 0.88));
                vec3 transmitted = opaqueBg * filterTint;

                vec3 directCol = isDay
                    ? getSunLightColorRec2020(sunDirWorld.y, rainStrength) * 3.4
                    : getMoonLightColorRec2020(moonDirWorld.y, rainStrength) * 0.32;
                vec3 surfLit = albedo2020 * (
                    directCol * max(dot(nWorld, lightDirWorld), 0.0) * 0.38
                    + vec3(0.14) * pow(skyLight, 1.8)
                    + blackbodyRec2020(2250.0) * pow(blockLight, 2.8) * 0.75
                );

                // Real Screen-Space Reflections + Sky/Cloud Reflection on glass panes!
                vec3 reflDirWorld = reflect(viewDirWorld, nWorld);
                vec3 skyRefl = computeSkyAtmosphereRec2020(reflDirWorld, sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false) * pow(skyLight, 1.5);
                vec3 glassRefl = skyRefl;
                if (!isPortal) {
                    vec3 reflDirView = reflect(viewDirView, nView);
                    vec4 ssr = traceWaterSSR(viewPos, reflDirView, jitter);
                    float ssrTrust = 1.0 - smoothstep(-0.35, 0.25, reflDirView.z);
                    glassRefl = mix(glassRefl, ssr.rgb, ssr.a * 0.88 * ssrTrust);
                }

                // Physical dielectric glass Fresnel (F0 = 0.05 -> crisp mirror sheen at grazing angles!)
                float NdotV = max(dot(nWorld, V), 0.0);
                float fresnel = clamp(0.055 + 0.945 * pow(1.0 - NdotV, 4.2), 0.055, 0.94);

                // Razor-sharp HDR GGX window glint from sun/moon + subtle warm blocklight sheen
                vec3 spec = computeSpecularGGX(nWorld, V, lightDirWorld, 0.032, vec3(0.055)) * directCol * pow(skyLight, 1.4) * 2.2;
                spec += blackbodyRec2020(2250.0) * pow(blockLight, 3.0) * fresnel * 0.35;

                if (isPortal) {
                    // Swirling 3D-parallax dimensional Nether Portal vortex (deep obsidian-indigo void + HDR plasma arcs!)
                    vec3 pWorld = playerPos + cameraPosition;
                    vec2 pPlane = (abs(nWorld.x) > abs(nWorld.z)) ? pWorld.zy : pWorld.xy;
                    vec2 pViewDir = (abs(nWorld.x) > abs(nWorld.z)) ? viewDirWorld.zy : viewDirWorld.xy;
                    float t = frameTimeCounter;

                    // Two depth-parallaxed counter-drifting swirl layers for genuine 3D portal depth
                    vec2 uv1 = pPlane * 1.35 + pViewDir * 0.28 + vec2(t * 0.22, -t * 0.34);
                    float warp = fbm2D(uv1 * 1.25, 3);
                    float layer1 = fbm2D(uv1 + vec2(cos(warp * 6.283 + t * 0.7), sin(warp * 6.283 - t * 0.6)) * 0.55, 3);

                    vec2 uv2 = pPlane * 2.20 + pViewDir * 0.62 + vec2(-t * 0.31, t * 0.26);
                    float layer2 = fbm2D(uv2 + vec2(layer1 * 1.1, -warp * 0.9), 3);

                    // Blend vanilla portal texture pattern with procedural dimensional plasma filaments
                    float texPattern = clamp(luma2020(albedo2020) * 3.2, 0.0, 1.0);
                    float plasma = clamp(layer1 * 0.55 + layer2 * 0.45, 0.0, 1.0);
                    float arcs = smoothstep(0.56, 0.88, plasma * 0.85 + texPattern * 0.28);
                    float coreSpark = pow(smoothstep(0.68, 0.96, layer2 * 0.6 + layer1 * 0.4), 2.0);

                    // Deep OLED void troughs -> rich Rec.2020 violet plasma -> electric lavender-magenta HDR arcs
                    vec3 voidDeep   = vec3(0.022, 0.002, 0.065);
                    vec3 midViolet  = vec3(0.42, 0.025, 1.25);
                    vec3 brightArc  = vec3(1.85, 0.24, 3.15);
                    vec3 hotCore    = vec3(2.80, 1.25, 4.20);

                    vec3 portalCol = mix(voidDeep, midViolet, smoothstep(0.22, 0.68, plasma));
                    portalCol = mix(portalCol, brightArc, arcs * 0.88);
                    portalCol += hotCore * coreSpark * 1.15;

                    // Subtle warped dimensional refraction of what lies behind the dark void troughs
                    vec2 pRefUv = clamp(vTexCoord + vec2(layer1 - 0.5, layer2 - 0.5) * 0.028, vec2(0.001), vec2(0.999));
                    vec3 warpedBg = texture(colortex3, pRefUv).rgb * vec3(0.55, 0.20, 0.85);
                    float opacity = clamp(0.72 + arcs * 0.26 + coreSpark * 0.15, 0.72, 0.98);
                    scene = mix(warpedBg, portalCol, opacity);
                } else {
                    // Keep stained glass clear & jewel-like (low diffuse veil) with crisp reflective glass surface!
                    scene = mix(transmitted, surfLit, alpha * 0.20);
                    scene = mix(scene, glassRefl, fresnel * 0.82) + spec;
                }
            }
        }
    }

    // ========== ATMOSPHERIC AERIAL PERSPECTIVE, MEDIUM FOG & VOLUMETRIC SUNBEAMS ==========
    // Use 0.999999 (six nines) so distant terrain at 32-64 chunks never gets mistaken for sky!
    if (isEyeInWater == 1) {
        vec3 uwFogCol = vec3(0.015, 0.14, 0.24) * mix(0.12, 0.95, smoothstep(-0.08, 0.22, sunDirWorld.y));
        float uwDensity = 1.0 - exp(-dist * 0.042);
        scene = mix(scene, uwFogCol, clamp(uwDensity, 0.0, 0.94));
        vec3 uwEnd = (depth0 < 0.999999) ? playerPos : viewDirWorld * 48.0;
        scene += computeVolumetricRays(uwEnd, viewDirWorld, sunDirWorld, moonDirWorld, jitter, true);
    } else if (isEyeInWater == 2) {
        // Submerged in lava: dense glowing 1550K Rec.2020 magma fog
        vec3 lavaFog = blackbodyRec2020(1550.0) * 1.45;
        float lavaDens = 1.0 - exp(-dist * 0.65);
        scene = mix(scene, lavaFog, clamp(lavaDens, 0.0, 0.99));
    } else if (isEyeInWater == 3) {
        // Inside powder snow: crisp cold whiteout fog
        vec3 snowFog = vec3(0.45, 0.58, 0.72) * mix(0.15, 0.85, smoothstep(-0.08, 0.22, sunDirWorld.y));
        float snowDens = 1.0 - exp(-dist * 0.85);
        scene = mix(scene, snowFog, clamp(snowDens, 0.0, 0.98));
    } else if (depth0 < 0.999999) {
        vec3 fogSky = computeSkyAtmosphereRec2020(
            normalize(vec3(viewDirWorld.x, max(viewDirWorld.y, 0.012), viewDirWorld.z)),
            sunDirWorld, moonDirWorld, rainStrength, frameTimeCounter, false
        );
        // Scale fog seamlessly to actual loaded chunk radius (8..64+ chunks) using cylindrical distance
        float edgeDist = (fogEnd > 16.0 && fogEnd < far * 1.05) ? fogEnd : far;
        float fogDist = max(length(playerPos.xz), dist * 0.85);
        float fStart = edgeDist * mix(0.48, 0.14, rainStrength);
        float fRange = max(edgeDist * 0.94 - fStart, 16.0);
        float distFog = clamp((fogDist - fStart) / fRange, 0.0, 1.0);
        distFog = distFog * distFog * (3.0 - 2.0 * distFog);

        float aerialRate = mix(0.0014, 0.0055, rainStrength) * clamp(192.0 / max(edgeDist, 64.0), 0.35, 1.25);
        float aerial = (1.0 - exp(-fogDist * aerialRate)) * 0.45;
        float totalFog = clamp(max(distFog, aerial), 0.0, 1.0);
        scene = mix(scene, fogSky, totalFog);

        scene += computeVolumetricRays(playerPos, viewDirWorld, sunDirWorld, moonDirWorld, jitter, false);
        scene += computeCrepuscularShafts(vTexCoord, viewDirWorld, sunDirWorld, moonDirWorld, jitter);
    } else {
        vec3 rayEnd = viewDirWorld * 115.0;
        scene += computeVolumetricRays(rayEnd, viewDirWorld, sunDirWorld, moonDirWorld, jitter, false) * 0.72;
        scene += computeCrepuscularShafts(vTexCoord, viewDirWorld, sunDirWorld, moonDirWorld, jitter) * 0.55;
    }

    // Blindness & Warden Darkness status effect fog
    if (blindness > 0.01) {
        float bf = clamp(smoothstep(1.5, 5.5, dist) * blindness, 0.0, 1.0);
        scene = mix(scene, vec3(0.001), bf);
    }
    if (darknessFactor > 0.01) {
        float df = clamp(smoothstep(4.0, 15.0, dist) * darknessFactor, 0.0, 0.97);
        scene = mix(scene, vec3(0.002, 0.003, 0.006), df);
    }

    outColor = vec4(max(scene, vec3(0.0)), 1.0);
}
