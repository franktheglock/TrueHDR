#version 330 compatibility
#include "../lib/config.glsl"
#include "../lib/color_rec2020.glsl"
#include "../lib/water.glsl"

uniform sampler2D gtexture;
uniform mat4 gbufferModelView;
uniform float frameTimeCounter;
uniform float rainStrength;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;
in vec3 vNormalView;
in vec3 vNormalWorld;
in vec3 vWorldPos;
in vec3 vViewPos;
flat in float vMatCode;

/* DRAWBUFFERS:412 */
layout(location = 0) out vec4 outSurface;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outMeta;

// Writes clean translucent surface attributes (water, stained glass, ice, nether portal)
// into colortex4/1/2 (NOT colortex0!), leaving colortex0 intact for post-deferred forward
// passes (weather, block outlines, translucent entities/particles, beacon beams).
void main() {
    float blockLight = clamp(vLmCoord.r, 0.0, 1.0);
    float skyLight   = clamp(vLmCoord.g, 0.0, 1.0);
    int code = int(vMatCode + 0.5);

    if (code == 2) {
        // Waterfall faces keep their real (horizontal) orientation; only level water uses +Y waves
        float steep, foam;
        vec3 waterNormalWorld = computeWaterSurfaceNormal(
            vWorldPos, normalize(vNormalWorld), frameTimeCounter, rainStrength, steep, foam);
        vec3 waterNormalView  = normalize(mat3(gbufferModelView) * waterNormalWorld);
        // Blending is off for this program: the alphas carry waterfall steepness / whitewater mask
        outSurface = vec4(0.05, 0.25, 0.35, steep);
        outNormal  = vec4(waterNormalView * 0.5 + 0.5, foam);
        // .z = 0.95 identifies Water in composite.fsh
        outMeta    = vec4(blockLight, skyLight, 0.95, 1.0);
        return;
    }

    vec4 tex = texture(gtexture, vTexCoord) * vColor;
    if (code == 4) {
        // Clear glass & glass_pane: keep interior pane (don't discard alpha=0) so the whole
        // pane gets real Fresnel, SSR reflections, refraction & HDR sun glints in composite.fsh.
        vec3 clearTint = vec3(0.84, 0.93, 0.97); // Subtle soda-lime glass tint
        vec3 albedo2020 = (tex.a < 0.01) ? clearTint : mix(clearTint, srgbToLinear2020(tex.rgb), 0.72);
        float glassAlpha = (tex.a < 0.01) ? 0.06 : clamp(tex.a * 0.42, 0.14, 0.42);
        outSurface = vec4(albedo2020, glassAlpha);
        outNormal  = vec4(normalize(vNormalView) * 0.5 + 0.5, 0.04);
        outMeta    = vec4(blockLight, skyLight, 0.45, glassAlpha);
        return;
    }

    if (tex.a < 0.01) discard;

    vec3 albedo2020 = srgbToLinear2020(tex.rgb);
    outSurface = vec4(albedo2020, tex.a);
    outNormal  = vec4(normalize(vNormalView) * 0.5 + 0.5, 0.08);
    // .z = 0.65 identifies Nether Portal; .z = 0.45 identifies Stained Glass / Ice
    float transType = (code == 15) ? 0.65 : 0.45;
    outMeta    = vec4(blockLight, skyLight, transType, tex.a);
}
