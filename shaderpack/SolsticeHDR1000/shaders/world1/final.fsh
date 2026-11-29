#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"

uniform sampler2D colortex0; // Linear Rec.2020 physical HDR scene radiance
uniform sampler2D colortex4; // Soft optical high-threshold bloom

in vec2 vTexCoord;

out vec4 fragColor;

void main() {
    vec3 radiance = texture(colortex0, vTexCoord).rgb;
    vec3 bloom    = texture(colortex4, vTexCoord).rgb;

    // Legal GLSL guard against NaN/Inf from any pass
    if (any(isnan(radiance)) || any(isinf(radiance))) radiance = vec3(0.0);
    if (any(isnan(bloom))    || any(isinf(bloom)))    bloom    = vec3(0.0);

    // Add whisper-soft physical optical lens glow (never hazy or cloudy!)
    vec3 combined = max(radiance, vec3(0.0)) + max(bloom, vec3(0.0)) * (0.068 * BLOOM_INTENSITY);

    // Subtle, organic optical lens corner falloff (gentle 6% at extreme edges)
    vec2 centered = vTexCoord * 2.0 - 1.0;
    float vig = 1.0 - dot(centered, centered) * 0.032;
    combined *= clamp(vig, 0.92, 1.0);

    // Cinema-Grade HDR1000 Filmic Tone Mapper in Linear Rec.2020
    // Output scale: 1.0 == 100 nits, 10.0 == 1000 nits (written directly into RGBA16F MainTarget!)
    vec3 hdrRec2020_100nits = hdr1000ToneMapRec2020(
        combined,
        float(HDR_PAPER_WHITE),
        float(HDR_PEAK_NITS)
    );

    fragColor = vec4(hdrRec2020_100nits, 1.0);
}
