#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"

uniform sampler2D colortex0;
uniform float viewWidth;
uniform float viewHeight;

in vec2 vTexCoord;

/* DRAWBUFFERS:4 */
layout(location = 0) out vec4 outBloomExtract;

// Karis-weighted soft high-threshold HDR bloom extraction:
// Only genuine high-nit light sources (> ~240 nits) bloom; diffuse surfaces stay razor sharp!
void main() {
    vec2 px = 1.0 / vec2(viewWidth, viewHeight);

    // 4-tap box prefilter to eliminate specular pixel fireflies
    vec3 s0 = texture(colortex0, vTexCoord + vec2(-0.5, -0.5) * px).rgb;
    vec3 s1 = texture(colortex0, vTexCoord + vec2( 0.5, -0.5) * px).rgb;
    vec3 s2 = texture(colortex0, vTexCoord + vec2(-0.5,  0.5) * px).rgb;
    vec3 s3 = texture(colortex0, vTexCoord + vec2( 0.5,  0.5) * px).rgb;

    float w0 = 1.0 / (1.0 + luma2020(s0));
    float w1 = 1.0 / (1.0 + luma2020(s1));
    float w2 = 1.0 / (1.0 + luma2020(s2));
    float w3 = 1.0 / (1.0 + luma2020(s3));
    vec3 col = (s0 * w0 + s1 * w1 + s2 * w2 + s3 * w3) / max(w0 + w1 + w2 + w3, 1e-4);

    float Y = luma2020(col);
    float threshold = 1.35; // ~270 nits equivalent in physical radiance
    float knee = 0.65;
    float soft = clamp(Y - threshold + knee, 0.0, 2.0 * knee);
    soft = (soft * soft) / max(4.0 * knee, 1e-4);
    float contrib = max(soft, Y - threshold) / max(Y, 1e-4);

    // Cap extreme sun disc radiance in bloom buffer so bloom stays silky & controlled
    vec3 bright = col * clamp(contrib, 0.0, 1.0);
    float bY = luma2020(bright);
    if (bY > 6.5) {
        bright *= (6.5 / bY);
    }

    outBloomExtract = vec4(max(bright, vec3(0.0)), 1.0);
}
