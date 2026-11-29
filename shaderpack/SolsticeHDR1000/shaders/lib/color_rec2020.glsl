#ifndef SOLSTICE_COLOR_REC2020_GLSL
#define SOLSTICE_COLOR_REC2020_GLSL

// Exact ITU-R BT.709 (sRGB) -> ITU-R BT.2020 linear matrix (column-major)
const mat3 REC709_TO_REC2020 = mat3(
    0.6274039, 0.0690973, 0.0163914,
    0.3292830, 0.9195404, 0.0880133,
    0.0433131, 0.0113623, 0.8955953
);

// Exact ITU-R BT.2020 -> ITU-R BT.709 linear matrix (column-major)
const mat3 REC2020_TO_REC709 = mat3(
     1.6604910, -0.1245505, -0.0181508,
    -0.5876411,  1.1328999, -0.1005789,
    -0.0728499, -0.0083494,  1.1187297
);

// Exact ITU-R BT.2020 luminance weights
const vec3 LUMA_2020 = vec3(0.2627, 0.6780, 0.0593);

float luma2020(vec3 c) {
    return dot(c, LUMA_2020);
}

// Exact IEC 61966-2-1 sRGB EOTF -> Linear Rec.709
vec3 srgbToLinear709(vec3 c) {
    c = max(c, vec3(0.0));
    vec3 lo = c / 12.92;
    vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), c));
}

// Convert Minecraft sRGB texture color directly into Linear Rec.2020 albedo
vec3 srgbToLinear2020(vec3 srgb) {
    return max(REC709_TO_REC2020 * srgbToLinear709(srgb), vec3(0.0));
}

// Physically-motivated Planckian Blackbody chromaticity in Linear Rec.2020
// Pure warm reds/oranges (1300K-2200K) and deep cyan-blues (8500K-10000K) naturally
// occupy the wide Rec.2020 gamut cleanly without artificial neon oversaturation.
vec3 blackbodyRec2020(float kelvin) {
    float t = clamp(kelvin, 1000.0, 12000.0) / 100.0;
    vec3 rgb709;
    // Red
    if (t <= 66.0) {
        rgb709.r = 1.0;
    } else {
        rgb709.r = clamp(1.292936 * pow(t - 60.0, -0.13320476), 0.0, 1.0);
    }
    // Green
    if (t <= 66.0) {
        rgb709.g = clamp(0.39008158 * log(max(t, 1.0)) - 0.63184144, 0.0, 1.0);
    } else {
        rgb709.g = clamp(1.12989086 * pow(t - 60.0, -0.07551485), 0.0, 1.0);
    }
    // Blue
    if (t >= 66.0) {
        rgb709.b = 1.0;
    } else if (t <= 19.0) {
        rgb709.b = 0.0;
    } else {
        rgb709.b = clamp(0.54320679 * log(max(t - 10.0, 1.0)) - 1.19625409, 0.0, 1.0);
    }
    vec3 lin709 = pow(max(rgb709, vec3(0.0)), vec3(2.2));
    vec3 c2020 = max(REC709_TO_REC2020 * lin709, vec3(0.0));
    // Slight spectral purity extension for genuine narrow-band incandescent/fire spectra (<2600K)
    float warmFactor = smoothstep(3200.0, 1400.0, kelvin);
    if (warmFactor > 0.0) {
        float y = max(luma2020(c2020), 1e-5);
        c2020 = mix(c2020, max(c2020 + vec3(0.16, -0.04, -0.02) * y, vec3(0.0)), warmFactor * 0.65);
    }
    float lum = max(luma2020(c2020), 1e-5);
    return c2020 / lum;
}

// Cinema-Grade HDR1000 Filmic Tone Mapper in Linear Rec.2020
// Input:  unbounded physical linear Rec.2020 radiance (where 1.0 = sunlit diffuse reference white)
// Output: display-referred linear Rec.2020 in 100-nit units (1.0 = 100 nits, 10.0 = 1000 nits)
//
// Design Principles (strictly avoiding "phone photo HDR"):
//  - Deep, grounded shadows with subtle cinema toe (never lifted flat grey!)
//  - Faithful 1:1 natural diffuse midtones anchored cleanly to BT.2408 paper white (~203 nits)
//  - Smooth C1 continuous roll-off from knee (~190 nits) smoothly up to 1000 nits
//  - Natural incandescence path-to-white ONLY at high luminance (>480 nits)
//  - Zero local contrast haloing or artificial micro-contrast crunch
vec3 hdr1000ToneMapRec2020(vec3 radiance, float paperWhiteNits, float peakNits) {
    radiance = max(radiance, vec3(0.0));

    // Map physical radiance -> target nit scale (in 100-nit units: 2.03 = 203 nits, 10.0 = 1000 nits)
    float refScale = paperWhiteNits / 100.0;
    float peak = peakNits / 100.0;
    vec3 col = radiance * refScale;

    float Y = luma2020(col);
    if (Y <= 1e-6) return vec3(0.0);

    // 1. Subtle filmic shadow toe below 4 nits (0.04) for rich dark-room OLED/Mini-LED contrast
    float toe = (Y * Y) / (Y + 0.008);
    float Ytoe = mix(toe, Y, smoothstep(0.0, 0.08, Y));

    // 2. C1-continuous HDR1000 highlight shoulder starting just below diffuse white
    float knee = refScale * 0.95; // ~1.93 (193 nits)
    float Ymapped = Ytoe;
    if (Ytoe > knee) {
        float excess = Ytoe - knee;
        float headroom = max(peak - knee, 0.5);
        // Smooth Michaelis-Menten shoulder with exact C1 derivative == 1.0 at knee
        Ymapped = knee + headroom * (excess / (excess + headroom));
    }

    // Preserve chromaticity ratio cleanly across the shoulder
    vec3 outCol = col * (Ymapped / Y);

    // 3. Natural incandescence path-to-white ONLY for extreme >560 nit cores
    float desatMid = smoothstep(refScale * 2.75, peak * 1.05, Ymapped) * 0.28;
    float desatCore = smoothstep(peak * 0.72, peak * 0.99, Ymapped) * 0.42;
    outCol = mix(outCol, vec3(Ymapped), clamp(desatMid + desatCore, 0.0, 0.65));

    // 4. Hue-preserving per-channel peak ceiling at peak (1000 nits)
    float maxCh = max(outCol.r, max(outCol.g, outCol.b));
    if (maxCh > peak) {
        vec3 scaled = outCol * (peak / maxCh);
        float lostY = max(luma2020(outCol) - luma2020(scaled), 0.0);
        outCol = min(scaled + vec3(lostY * 0.45), vec3(peak));
    }

    return max(outCol, vec3(0.0));
}

#endif
