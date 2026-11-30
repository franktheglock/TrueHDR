#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"

uniform sampler2D colortex0;
uniform sampler2D colortex2;
uniform sampler2D colortex3;
uniform sampler2D colortex4;
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
uniform mat4 gbufferProjectionInverse;
uniform vec3 fogColor;
uniform float far;
uniform float fogEnd;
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
                scene = mix(opaqueBg, vec3(0.95, 0.08, 1.95) * 3.5, 0.72);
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
