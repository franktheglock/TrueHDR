#ifndef SOLSTICE_SHADOW_UTIL_GLSL
#define SOLSTICE_SHADOW_UTIL_GLSL

const float SHADOW_DISTORT_BIAS = 0.85;

// Perspective shadow distortion: allocates ~4x higher texel density near the player
vec2 distortShadowPos(vec2 pos) {
    float len = length(pos);
    float factor = (1.0 - SHADOW_DISTORT_BIAS) + len * SHADOW_DISTORT_BIAS;
    return pos / factor;
}

float shadowDistortFactor(vec2 pos) {
    float len = length(pos);
    return (1.0 - SHADOW_DISTORT_BIAS) + len * SHADOW_DISTORT_BIAS;
}

// Vogel disk 12-tap PCF with translucent colored shadow support and skylight fallback outside frustum
vec3 sampleSoftShadow(
    sampler2D shadowTex0,
    sampler2D shadowTex1,
    sampler2D shadowCol0,
    vec3 shadowClipPos,
    float NdotL,
    float jitterAngle,
    float softness,
    float fallbackShadow
) {
    float distort = shadowDistortFactor(shadowClipPos.xy);
    vec2 distortedXY = shadowClipPos.xy / distort;
    vec3 shadowCoord = vec3(distortedXY * 0.5 + 0.5, shadowClipPos.z * 0.5 + 0.5);

    // Edge fade cleanly outside shadow frustum (uses skylight fallback so distant caves stay dark!)
    vec2 edge = abs(shadowClipPos.xy);
    float edgeFade = 1.0 - smoothstep(0.82, 0.99, max(edge.x, edge.y));
    if (edgeFade <= 0.001 || shadowCoord.z <= 0.0 || shadowCoord.z >= 1.0) {
        return vec3(fallbackShadow);
    }

    // Adaptive depth bias scaled by distortion factor and surface slope
    float slopeBias = clamp(sqrt(max(1.0 - NdotL * NdotL, 0.0)) / max(NdotL, 0.08), 0.0, 4.0);
    float bias = (0.00055 + 0.00065 * slopeBias) * (distort * distort);
    float refDepth = shadowCoord.z - bias;

    float radius = (1.65 * softness) / float(shadowMapResolution);
    const int SAMPLES = 12;
    const float GOLDEN_ANGLE = 2.39996323;

    vec3 accum = vec3(0.0);
    for (int i = 0; i < SAMPLES; i++) {
        float r = sqrt((float(i) + 0.5) / float(SAMPLES)) * radius;
        float theta = float(i) * GOLDEN_ANGLE + jitterAngle;
        vec2 offset = vec2(cos(theta), sin(theta)) * r;
        vec2 uv = shadowCoord.xy + offset;

        float dOpaque = texture(shadowTex1, uv).r;
        float dAll = texture(shadowTex0, uv).r;

        if (refDepth <= dAll) {
            accum += vec3(1.0);
        } else if (refDepth <= dOpaque) {
            vec4 sc = texture(shadowCol0, uv);
            vec3 tint = mix(vec3(1.0), pow(max(sc.rgb, vec3(0.05)), vec3(1.8)), clamp(sc.a * 1.15, 0.0, 0.92));
            accum += tint;
        }
    }

    return mix(vec3(fallbackShadow), accum / float(SAMPLES), edgeFade);
}

#endif
