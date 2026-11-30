#ifndef SOLSTICE_WATER_GLSL
#define SOLSTICE_WATER_GLSL

#include "noise.glsl"

// Multi-octave animated wave height for physically-based water normals
float waterWaveHeight(vec2 xz, float time) {
    vec2 p1 = xz * 0.42 + vec2(time * 0.55, time * 0.28);
    vec2 p2 = xz * 0.95 + vec2(-time * 0.42, time * 0.61);
    vec2 p3 = xz * 2.15 + vec2(time * 0.85, -time * 0.72);

    float h = 0.0;
    h += sin(p1.x * 1.4 + p1.y * 0.8) * 0.30;
    h += (valueNoise2D(p1) - 0.5) * 0.48;
    h += (valueNoise2D(p2) - 0.5) * 0.24 * WATER_DETAIL;
    h += (valueNoise2D(p3) - 0.5) * 0.10 * WATER_DETAIL;
    return h;
}

// Compute perturbed world-space water normal via central differences
vec3 computeWaterWorldNormal(vec3 worldPos, float time, float rainStrength) {
    float eps = 0.06;
    float hL = waterWaveHeight(worldPos.xz - vec2(eps, 0.0), time);
    float hR = waterWaveHeight(worldPos.xz + vec2(eps, 0.0), time);
    float hD = waterWaveHeight(worldPos.xz - vec2(0.0, eps), time);
    float hU = waterWaveHeight(worldPos.xz + vec2(0.0, eps), time);

    float strength = 0.14 * WATER_DETAIL * (1.0 + rainStrength * 0.45);
    vec3 n = normalize(vec3((hL - hR) * strength / (2.0 * eps), 1.0, (hD - hU) * strength / (2.0 * eps)));

    // Subtle raindrop ripple rings during rain
    if (rainStrength > 0.05) {
        vec2 cell = floor(worldPos.xz * 1.6);
        vec2 local = fract(worldPos.xz * 1.6) - 0.5;
        float t = fract(time * 1.4 + hash12(cell));
        float dist = length(local);
        float ring = sin((dist - t * 0.45) * 42.0) * exp(-dist * 7.0) * (1.0 - t) * smoothstep(0.0, 0.1, t);
        n.xz += normalize(local + vec2(1e-4)) * ring * 0.14 * rainStrength;
        n = normalize(n);
    }

    return n;
}

// Falling-sheet height field. uv.x runs across the face, uv.y is world height; adding time to the
// height coordinate scrolls every streak DOWN the face (faster for the finer octaves, as in real falls).
float waterfallHeight(vec2 uv, float time) {
    float x = uv.x + 0.09 * sin((uv.y + time * 3.8) * 0.55 + uv.x * 1.3);
    float h = valueNoise2D(vec2(x * 1.9, (uv.y + time * 3.8) * 0.42)) * 0.55;
    h += valueNoise2D(vec2(x * 4.7 + 13.7, (uv.y + time * 4.7) * 0.80)) * 0.30 * WATER_DETAIL;
    h += valueNoise2D(vec2(x * 10.5 + 41.3, (uv.y + time * 5.4) * 1.50)) * 0.15 * WATER_DETAIL;
    return h;
}

// World-space normal of a vertical / steep flowing face, perturbed in its own tangent plane.
// foam returns the whitewater streak mask for composite.
vec3 computeWaterfallWorldNormal(vec3 worldPos, vec3 geomN, float time, out float foam) {
    vec3 T = cross(vec3(0.0, 1.0, 0.0), geomN);
    T = dot(T, T) > 1e-5 ? normalize(T) : vec3(1.0, 0.0, 0.0);
    vec3 B = cross(geomN, T);
    vec2 uv = vec2(dot(worldPos, T), worldPos.y);

    const float eps = 0.05;
    float hC = waterfallHeight(uv, time);
    float hX = waterfallHeight(uv + vec2(eps, 0.0), time);
    float hY = waterfallHeight(uv + vec2(0.0, eps), time);
    vec2 grad = vec2(hX - hC, hY - hC) / eps * (0.12 * WATER_DETAIL);

    float ragged = valueNoise2D(vec2(uv.x * 0.85 + 7.1, (uv.y + time * 3.1) * 0.20));
    foam = smoothstep(0.50, 0.80, hC / (0.55 + 0.45 * WATER_DETAIL) + (ragged - 0.5) * 0.34);
    return normalize(geomN - T * grad.x - B * grad.y);
}

// Horizontal wave normal on (mostly) level water, waterfall normal on vertical faces.
// steep is 0 on level & gently sloped water, and 1 on true vertical waterfall faces.
vec3 computeWaterSurfaceNormal(vec3 worldPos, vec3 geomN, float time, float rainStrength, out float steep, out float foam) {
    steep = 1.0 - smoothstep(0.25, 0.55, abs(geomN.y));
    foam = 0.0;
    vec3 levelN = computeWaterWorldNormal(worldPos, time, rainStrength);
    // Preserve gentle geometric slope on shallow flowing shoreline water without turning it into whitewater
    if (abs(geomN.y) < 0.99 && steep < 1.0) {
        levelN = normalize(vec3(levelN.x + geomN.x * 0.45, levelN.y, levelN.z + geomN.z * 0.45));
    }
    if (steep <= 0.0) return levelN;
    vec3 fallN = computeWaterfallWorldNormal(worldPos, geomN, time, foam);
    foam *= steep;
    if (steep >= 1.0) return fallN;
    return normalize(mix(levelN, fallN, steep));
}

// Animated underwater caustic pattern
float computeWaterCaustics(vec3 worldPos, vec3 sunDir, float time) {
    vec2 uv = worldPos.xz - sunDir.xz * (worldPos.y / max(sunDir.y, 0.25)) * 0.35;
    float n1 = valueNoise2D(uv * 1.15 + vec2(time * 0.45, time * 0.25));
    float n2 = valueNoise2D(uv * 1.65 - vec2(time * 0.35, -time * 0.40));
    float ridge = 1.0 - abs(n1 - n2) * 2.2;
    return pow(clamp(ridge, 0.0, 1.0), 4.0);
}

#endif
