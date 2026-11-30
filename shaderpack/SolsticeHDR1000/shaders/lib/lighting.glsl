#ifndef SOLSTICE_LIGHTING_GLSL
#define SOLSTICE_LIGHTING_GLSL

#include "color_rec2020.glsl"
#include "noise.glsl"

// Schlick Fresnel
vec3 fresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (1.0 - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

// Trowbridge-Reitz GGX microfacet specular BRDF
vec3 computeSpecularGGX(vec3 N, vec3 V, vec3 L, float roughness, vec3 F0) {
    vec3 H = normalize(V + L);
    float NdotL = max(dot(N, L), 0.0);
    float NdotV = max(dot(N, V), 1e-4);
    float NdotH = max(dot(N, H), 0.0);
    float VdotH = max(dot(V, H), 0.0);
    if (NdotL <= 0.0) return vec3(0.0);

    float a = max(roughness * roughness, 0.002);
    float a2 = a * a;
    float denom = NdotH * NdotH * (a2 - 1.0) + 1.0;
    float D = a2 / max(3.14159265 * denom * denom, 1e-12);

    float k = (roughness + 1.0);
    k = (k * k) / 8.0;
    float Gv = NdotV / (NdotV * (1.0 - k) + k);
    float Gl = NdotL / (NdotL * (1.0 - k) + k);
    float G = Gv * Gl;

    vec3 F = fresnelSchlick(VdotH, F0);
    vec3 spec = (D * G * F) / max(4.0 * NdotV * NdotL, 1e-4) * NdotL;
    return min(spec, vec3(32.0));
}

// Physically-motivated HDR Rec.2020 emissive radiance by material class
// Returns linear Rec.2020 radiance (where 1.0 = ~203 nits reference, 4.0..8.0 = ~650..980 nits after shoulder)
vec3 computeEmissiveRec2020(int matId, vec3 albedo2020, float blockLight) {
    float lum = luma2020(albedo2020);
    // Warm fire emissives: torches, lanterns, campfires, candles
    // Mask by hot flame pixels so wooden sticks and dark iron lantern frames stay unlit!
    if (matId == 10) {
        float flameMask = smoothstep(0.14, 0.42, lum) * smoothstep(0.02, 0.14, albedo2020.r - albedo2020.b * 0.65);
        float hot = smoothstep(0.22, 0.80, lum);
        vec3 fireTint = mix(blackbodyRec2020(1950.0), blackbodyRec2020(2650.0), hot);
        return mix(albedo2020, fireTint * max(lum, 0.35), 0.55) * flameMask * (1.8 + hot * 5.0);
    }
    // Lava & Magma: dark crust stays grounded while hot veins blaze ~850-950 nits!
    if (matId == 11) {
        float crustMask = smoothstep(0.06, 0.22, lum);
        float vein = smoothstep(0.10, 0.68, lum);
        vec3 lavaCol = mix(blackbodyRec2020(1500.0), blackbodyRec2020(2650.0), vein);
        return lavaCol * crustMask * (0.75 + vein * vein * 18.0);
    }
    // Soul fire / soul lanterns: pure wide-gamut Rec.2020 cyan-blue flames only (sticks/iron stay dark!)
    if (matId == 12) {
        float cyanMask = smoothstep(0.03, 0.16, max(albedo2020.g, albedo2020.b) - albedo2020.r * 0.85) * smoothstep(0.08, 0.30, lum);
        float hot = smoothstep(0.18, 0.78, lum);
        vec3 soulCol = mix(vec3(0.08, 0.82, 1.55), vec3(0.34, 1.12, 1.55), hot); // Paler cyan in the hot core
        return soulCol * cyanMask * (1.1 + hot * 5.2);
    }
    // Glowstone, shroomlight, lit redstone lamps, froglights
    if (matId == 13) {
        float hot = smoothstep(0.15, 0.75, lum);
        vec3 warmCol = mix(albedo2020, blackbodyRec2020(3000.0) * max(lum, 0.4), 0.35);
        return warmCol * smoothstep(0.05, 0.20, lum) * (1.35 + hot * 2.85);
    }
    // Sea lantern, end rod, beacon, conduit: crisp high-nit celestial glow
    if (matId == 14) {
        float hot = smoothstep(0.20, 0.85, lum);
        vec3 coolCol = mix(albedo2020, vec3(0.82, 1.02, 1.18) * max(lum, 0.45), 0.35);
        return coolCol * smoothstep(0.08, 0.28, lum) * (1.8 + hot * 4.4);
    }
    // Redstone ore/torch/block, nether portal, crying obsidian, amethyst, sculk:
    // Pure wide-gamut Rec.2020 ruby/violet crystals that pop jewel-like in dark caves!
    if (matId == 15) {
        float chroma = max(albedo2020.r, albedo2020.b) - albedo2020.g;
        float glowMask = smoothstep(0.045, 0.24, chroma) * smoothstep(0.015, 0.14, lum);
        float isRed = step(albedo2020.b, albedo2020.r);
        vec3 vivid = mix(
            max(albedo2020 * vec3(1.18, 0.45, 1.45), vec3(0.0)),
            max(albedo2020 * vec3(1.48, 0.35, 0.25), vec3(0.0)),
            isRed
        );
        return vivid * glowMask * (4.6 + blockLight * 2.2);
    }
    return vec3(0.0);
}

// Maps item.properties / block.properties IDs of held items to G-buffer material codes
int heldItemMatCode(int itemId) {
    if (itemId >= 10010 && itemId <= 10015) return itemId - 10000;
    if (itemId == 10021) return 11; // Lava bucket
    return 0;
}

// Material code for one pixel of a held item. Lava emission has no hue mask of its own (world lava
// and magma are hot everywhere), so keep a lava bucket's grey metal and magma cream's slime unlit.
int heldItemPixelMatCode(int itemId, vec3 albedo2020) {
    int code = heldItemMatCode(itemId);
    if (code == 11 && albedo2020.r < max(albedo2020.g, albedo2020.b) * 1.55) return 0;
    return code;
}

// Luminance-normalized Rec.2020 color of the light cast by a held item
vec3 heldLightColorRec2020(int itemId) {
    int code = heldItemMatCode(itemId);
    if (code == 11) return blackbodyRec2020(1950.0);
    if (code == 12) {
        vec3 soul = vec3(0.08, 0.82, 1.55);
        return mix(blackbodyRec2020(9500.0), soul / luma2020(soul), 0.55);
    }
    if (code == 13) return blackbodyRec2020(3000.0);
    if (code == 14) return blackbodyRec2020(6200.0);
    if (code == 15) {
        vec3 ruby = vec3(1.0, 0.085, 0.07);
        return ruby / luma2020(ruby) * 0.62; // Pure red reads far brighter than its luminance
    }
    return blackbodyRec2020(2250.0);
}

vec3 singleHeldLight(int itemId, int lightValue, float dist, float shade, bool isHand) {
    float level = float(itemId == 10021 ? 15 : lightValue);
    if (level < 0.5) return vec3(0.0);
    vec3 col = heldLightColorRec2020(itemId) * (level / 14.0);
    // The hand sits inside the light source: use a fixed soft fill instead of the dist -> 0 singularity
    if (isHand) return col * 0.20;
    // Inverse-square falloff softened for source size, windowed to exactly zero at the light radius
    float x = dist / level;
    float window = clamp(1.0 - x * x * x * x, 0.0, 1.0);
    return col * shade * (1.3 * window * window / (1.0 + 0.05 * dist * dist));
}

// Real-time light cast by whatever the player holds in either hand.
// toLight: from the surface to the light (player-space); N: world normal
vec3 computeHeldLightRec2020(
    int itemMain, int levelMain, int itemOff, int levelOff,
    vec3 toLight, vec3 N, bool isFoliage, bool isHand
) {
    float dist = max(length(toLight), 0.6);
    float ndl = max(dot(N, toLight / max(length(toLight), 1e-3)), 0.0);
    float shade = isFoliage ? 0.8 : 0.28 + 0.72 * ndl;
    return singleHeldLight(itemMain, levelMain, dist, shade, isHand)
         + singleHeldLight(itemOff, levelOff, dist, shade, isHand);
}

// Self-emissive wide-gamut Rec.2020 HDR enchantment glint from Iris's mc_sampleGlint().
// Shapes the animated wave so dark troughs keep item pixel art razor-sharp while shimmering
// ribbons glow in wide-gamut arcane violet & pearlescent crests (~280-450 nits -> HDR bloom!).
vec3 computeEnchantGlintRec2020(vec3 rawGlint, float time, vec2 uv, out float ribbonMask) {
    float peak = max(rawGlint.r, max(rawGlint.g, rawGlint.b));
    ribbonMask = pow(clamp(peak, 0.0, 1.0), 1.30);
    if (ribbonMask < 0.01) return vec3(0.0);

    float crest = smoothstep(0.28, 0.85, peak);
    vec3 base2020 = srgbToLinear2020(clamp(rawGlint, vec3(0.0), vec3(1.0)));
    float shimmer = 0.5 + 0.5 * sin(time * 2.4 + uv.x * 8.0 - uv.y * 5.0);
    vec3 arcaneViolet = mix(vec3(0.75, 0.08, 1.68), vec3(1.15, 0.14, 1.58), shimmer);
    vec3 hotCrest = vec3(1.85, 0.92, 2.55);

    vec3 glint = mix(base2020 * 2.4, arcaneViolet, 0.72) * ribbonMask * 1.55;
    glint += hotCrest * (crest * crest) * 1.45;
    return max(glint, vec3(0.0));
}

// Deep 3D-parallax cosmic abyss for End Portals & End Gateways (matCode == 30).
// 6 perspective-parallaxed starfield & nebula layers give genuine bottomless depth in OLED HDR1000!
vec3 computeEndPortalAbyssRec2020(vec3 worldPos, vec3 viewDirWorld, vec3 normalWorld, float time) {
    // Choose tangent plane matching portal orientation (horizontal End Portal or vertical End Gateway)
    vec2 baseUV;
    vec2 rayPlane;
    float rayPerp;
    if (abs(normalWorld.y) > 0.5) {
        baseUV   = worldPos.xz;
        rayPlane = viewDirWorld.xz;
        rayPerp  = max(abs(viewDirWorld.y), 0.16);
    } else if (abs(normalWorld.x) > 0.5) {
        baseUV   = worldPos.zy;
        rayPlane = viewDirWorld.zy;
        rayPerp  = max(abs(viewDirWorld.x), 0.16);
    } else {
        baseUV   = worldPos.xy;
        rayPlane = viewDirWorld.xy;
        rayPerp  = max(abs(viewDirWorld.z), 0.16);
    }

    vec3 col = vec3(0.0005, 0.0009, 0.0022); // True OLED pitch-black cosmic void

    for (int l = 0; l < 6; l++) {
        float fl = float(l);
        float layerDepth = 0.55 + fl * 1.15;
        vec2 p = baseUV + rayPlane * (layerDepth / rayPerp);

        // Per-layer rotation & slow cosmic drift so each depth plane feels alive
        float ang = fl * 0.68 + time * (0.012 - fl * 0.0014);
        float ca = cos(ang), sa = sin(ang);
        vec2 rp = mat2(ca, -sa, sa, ca) * p + vec2(fl * 7.31 + time * 0.06, -fl * 4.19 - time * 0.04);

        // Depth-tinted nebula wisps: emerald-teal near surface -> cyan-sapphire -> deep violet abyss
        float neb = fbm2D(rp * (0.55 + fl * 0.18), 3);
        float nebMask = pow(smoothstep(0.36, 0.84, neb), 1.8) * (0.34 / (1.0 + fl * 0.42));
        vec3 layerHue = mix(
            mix(vec3(0.04, 0.42, 0.36), vec3(0.06, 0.24, 0.72), clamp(fl / 3.0, 0.0, 1.0)),
            vec3(0.32, 0.05, 0.78),
            clamp((fl - 2.0) / 3.0, 0.0, 1.0)
        );
        col += layerHue * nebMask;

        // Razor-sharp twinkling HDR pinpoint stars on each parallax depth layer
        vec2 starUv = rp * (3.6 + fl * 1.45);
        vec2 cellId = floor(starUv);
        float rnd = hash12(cellId + vec2(fl * 31.7, fl * 17.3));
        if (rnd > 0.905) {
            vec2 jitterOff = vec2(hash12(cellId + 19.1), hash12(cellId + 47.3)) - 0.5;
            vec2 delta = (fract(starUv) - 0.5) - jitterOff * 0.55;
            float starCore = exp(-dot(delta, delta) * (68.0 + fl * 14.0));
            float twinkle = 0.65 + 0.35 * sin(time * (2.5 + fract(rnd * 91.3) * 3.5) + rnd * 628.0);
            float bright = pow((rnd - 0.905) / 0.095, 1.8) * 3.8 + 0.25;
            vec3 starCol = mix(layerHue * 2.8 + vec3(0.15, 0.35, 0.45), vec3(1.15, 1.35, 1.55), fract(rnd * 43.7));
            col += starCol * starCore * twinkle * bright / (1.0 + fl * 0.28);
        }
    }

    return max(col, vec3(0.0));
}

#endif
