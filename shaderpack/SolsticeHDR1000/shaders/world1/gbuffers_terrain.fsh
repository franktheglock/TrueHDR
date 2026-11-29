#version 330 compatibility
#include "../lib/color_rec2020.glsl"

uniform sampler2D gtexture;
uniform float alphaTestRef;

in vec2 vTexCoord;
in vec2 vLmCoord;
in vec4 vColor;
in vec3 vNormalView;
flat in float vMatCode;
in vec3 vWorldPos;

/* DRAWBUFFERS:012 */
layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outLightmap;

void main() {
    vec4 tex = texture(gtexture, vTexCoord);
    if (tex.a < alphaTestRef) discard;

    // Separate vertex AO from biome tint safely
    vec3 srgbAlbedo = tex.rgb * vColor.rgb;
    vec3 albedo2020 = srgbToLinear2020(srgbAlbedo);

    vec3 n = normalize(vNormalView);
    float matEnc = clamp(vMatCode / 255.0, 0.0, 1.0);

    // Procedural roughness per material class
    int code = int(vMatCode + 0.5);
    float roughness = 0.82;
    if (code == 20) {
        roughness = 0.16; // Semi-polished stone/crystal (quartz, obsidian, amethyst, prismarine)
    } else if (code == 23) {
        // High-polish metals & gems (iron, copper, gold, diamond, emerald, netherite):
        // recessed dark border grooves stay slightly rougher while polished faces shine mirror-bright!
        float lum = luma2020(albedo2020);
        roughness = mix(0.20, 0.06, smoothstep(0.06, 0.36, lum));
    } else if (code == 21) {
        // Ore blocks: isolate metallic/crystalline mineral veins from matte stone/deepslate host rock!
        float maxC = max(albedo2020.r, max(albedo2020.g, albedo2020.b));
        float minC = min(albedo2020.r, min(albedo2020.g, albedo2020.b));
        float chroma = maxC - minC;
        float lum = luma2020(albedo2020);
        // Colored ores (gold/copper/diamond/emerald/lapis) OR bright iron/quartz flecks OR glossy black coal
        float veinMask = max(
            smoothstep(0.030, 0.115, chroma),
            max(smoothstep(0.24, 0.42, lum), (1.0 - smoothstep(0.012, 0.042, lum)) * 0.72)
        );
        roughness = mix(0.84, 0.12, clamp(veinMask, 0.0, 1.0));
    } else if (code == 22) {
        roughness = 0.05; // Clear glass frame & sheen pixels
    } else if (code == 1) {
        roughness = 0.72; // Foliage
    }

    outAlbedo   = vec4(albedo2020, 1.0);
    outNormal   = vec4(n * 0.5 + 0.5, roughness);
    // Always output alpha=1.0 so no pass ever accidentally alpha-blends matCode/lightmap!
    outLightmap = vec4(clamp(vLmCoord, 0.0, 1.0), matEnc, 1.0);
}
