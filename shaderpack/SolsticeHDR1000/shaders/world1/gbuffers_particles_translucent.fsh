#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;
uniform float alphaTestRef;
uniform float sunAngle;
uniform float rainStrength;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;

/* DRAWBUFFERS:0 */
layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (tex.a < max(alphaTestRef, 0.02)) discard;

    vec3 albedo2020 = srgbToLinear2020(tex.rgb);
    float blockLight = clamp(vLmCoord.r, 0.0, 1.0);
    float skyLight   = clamp(vLmCoord.g, 0.0, 1.0);

    float dayFac = smoothstep(-0.04, 0.14, sin(sunAngle * 6.2831853));
    vec3 skyCol = mix(vec3(0.04, 0.06, 0.12) * NIGHT_BRIGHTNESS, vec3(0.95, 1.00, 1.05), dayFac) * (1.0 - rainStrength * 0.45);
    vec3 blockCol = blackbodyRec2020(2250.0) * (pow(blockLight, 2.6) * 1.8);

    // Bright flame/portal/spark particles (high blocklight or pure warm/violet chroma) glow cleanly in HDR
    float lum = luma2020(albedo2020);
    float hotEmissive = smoothstep(0.88, 1.0, blockLight) * smoothstep(0.25, 0.85, lum) * 2.2;
    vec3 lit = albedo2020 * (skyCol * pow(skyLight, 1.8) + blockCol + vec3(0.015) + vec3(hotEmissive));
    outColor = vec4(max(lit, vec3(0.0)), tex.a);
}
