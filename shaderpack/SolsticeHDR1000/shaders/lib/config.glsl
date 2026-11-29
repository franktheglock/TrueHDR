#ifndef SOLSTICE_CONFIG_GLSL
#define SOLSTICE_CONFIG_GLSL

#define HDR_PEAK_NITS 1000 // [400 600 800 1000 1200 1500]
#define HDR_PAPER_WHITE 203 // [140 170 203 240 280]
#define BLOOM_INTENSITY 1.0 // [0.0 0.5 0.75 1.0 1.25 1.5]
#define SHADOW_SOFTNESS 1.0 // [0.5 0.75 1.0 1.35 1.75]
#define VOLUMETRIC_RAYS 1.0 // [0.0 0.5 1.0 1.5]
#define CLOUD_DENSITY 1.0 // [0.0 0.5 1.0 1.4]
#define WATER_DETAIL 1.0 // [0.5 1.0 1.5]
#define NIGHT_BRIGHTNESS 1.0 // [0.6 0.8 1.0 1.25 1.5]

// Shadow map resolution & distance
const int shadowMapResolution = 2048;
const float shadowDistance = 160.0;
const float shadowIntervalSize = 2.0;
const float sunPathRotation = -32.0;
const float ambientOcclusionLevel = 0.85;
const float wetnessHalflife = 60.0;
const float drynessHalflife = 60.0;

#endif
