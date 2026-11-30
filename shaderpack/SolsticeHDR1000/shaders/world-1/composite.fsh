#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"
#include "../lib/noise.glsl"

uniform sampler2D colortex0;
uniform sampler2D colortex1;
uniform sampler2D colortex2;
uniform sampler2D colortex3;
uniform sampler2D colortex4;
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
uniform mat4 gbufferProjectionInverse;
uniform mat4 gbufferModelViewInverse;
uniform vec3 cameraPosition;
uniform vec3 fogColor;
uniform float far;
uniform float fogEnd;
uniform float frameTimeCounter;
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

void main() {
    vec3 scene = texture(colortex0, vTexCoord).rgb;
    float depth0 = texture(depthtex0, vTexCoord).r;
    float depth1 = texture(depthtex1, vTexCoord).r;

    if (depth0 < depth1) {
        vec4 meta = texture(colortex2, vTexCoord);
        if (meta.b > 0.30) {
            vec3 opaqueBg = texture(colortex3, vTexCoord).rgb;
            vec4 surf = texture(colortex4, vTexCoord);
            if (meta.b > 0.58) {
                vec3 ndcP = vec3(vTexCoord, depth0) * 2.0 - 1.0;
                vec4 vpP = gbufferProjectionInverse * vec4(ndcP, 1.0);
                vec3 viewP = vpP.xyz / vpP.w;
                vec3 pWorld = (gbufferModelViewInverse * vec4(viewP, 1.0)).xyz + cameraPosition;
                vec3 viewDirW = normalize(mat3(gbufferModelViewInverse) * normalize(viewP));
                vec3 nW = normalize(mat3(gbufferModelViewInverse) * normalize(texture(colortex1, vTexCoord).rgb * 2.0 - 1.0));
                vec2 pPlane = (abs(nW.x) > abs(nW.z)) ? pWorld.zy : pWorld.xy;
                vec2 pViewDir = (abs(nW.x) > abs(nW.z)) ? viewDirW.zy : viewDirW.xy;
                float t = frameTimeCounter;

                vec2 uv1 = pPlane * 1.35 + pViewDir * 0.28 + vec2(t * 0.22, -t * 0.34);
                float warp = fbm2D(uv1 * 1.25, 3);
                float layer1 = fbm2D(uv1 + vec2(cos(warp * 6.283 + t * 0.7), sin(warp * 6.283 - t * 0.6)) * 0.55, 3);
                vec2 uv2 = pPlane * 2.20 + pViewDir * 0.62 + vec2(-t * 0.31, t * 0.26);
                float layer2 = fbm2D(uv2 + vec2(layer1 * 1.1, -warp * 0.9), 3);

                float texPattern = clamp(luma2020(surf.rgb) * 3.2, 0.0, 1.0);
                float plasma = clamp(layer1 * 0.55 + layer2 * 0.45, 0.0, 1.0);
                float arcs = smoothstep(0.56, 0.88, plasma * 0.85 + texPattern * 0.28);
                float coreSpark = pow(smoothstep(0.68, 0.96, layer2 * 0.6 + layer1 * 0.4), 2.0);

                vec3 portalCol = mix(vec3(0.022, 0.002, 0.065), vec3(0.42, 0.025, 1.25), smoothstep(0.22, 0.68, plasma));
                portalCol = mix(portalCol, vec3(1.85, 0.24, 3.15), arcs * 0.88) + vec3(2.80, 1.25, 4.20) * coreSpark * 1.15;
                vec2 pRefUv = clamp(vTexCoord + vec2(layer1 - 0.5, layer2 - 0.5) * 0.028, vec2(0.001), vec2(0.999));
                vec3 warpedBg = texture(colortex3, pRefUv).rgb * vec3(0.55, 0.20, 0.85);
                scene = mix(warpedBg, portalCol, clamp(0.72 + arcs * 0.26 + coreSpark * 0.15, 0.72, 0.98));
            } else {
                scene = mix(opaqueBg, surf.rgb, clamp(meta.a * 0.55, 0.0, 0.85));
            }
        }
    }

    float dist = 1000.0;
    if (depth0 < 0.999999) {
        vec3 ndc = vec3(vTexCoord, depth0) * 2.0 - 1.0;
        vec4 vp = gbufferProjectionInverse * vec4(ndc, 1.0);
        dist = length(vp.xyz / vp.w);
    }

    if (isEyeInWater == 2) {
        vec3 lavaFog = blackbodyRec2020(1550.0) * 1.45;
        scene = mix(scene, lavaFog, clamp(1.0 - exp(-dist * 0.65), 0.0, 0.99));
    } else if (isEyeInWater == 3) {
        scene = mix(scene, vec3(0.45, 0.50, 0.58), clamp(1.0 - exp(-dist * 0.85), 0.0, 0.98));
    } else if (depth0 < 0.999999) {
        vec3 fog2020 = max(srgbToLinear2020(fogColor) * 0.45, vec3(0.055, 0.010, 0.004));
        float edgeDist = (fogEnd > 16.0 && fogEnd < far * 1.05) ? fogEnd : far;
        float edgeFog = smoothstep(edgeDist * 0.55, edgeDist * 0.96, dist);
        float fogAmt = max(1.0 - exp(-dist * 0.0085), edgeFog);
        scene = mix(scene, fog2020, clamp(fogAmt, 0.0, 1.0));
    }

    if (blindness > 0.01) {
        scene = mix(scene, vec3(0.001), clamp(smoothstep(1.5, 5.5, dist) * blindness, 0.0, 1.0));
    }
    if (darknessFactor > 0.01) {
        scene = mix(scene, vec3(0.002, 0.001, 0.002), clamp(smoothstep(4.0, 15.0, dist) * darknessFactor, 0.0, 0.97));
    }

    outColor = vec4(max(scene, vec3(0.0)), 1.0);
}
