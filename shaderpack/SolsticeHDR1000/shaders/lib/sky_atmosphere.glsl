#ifndef SOLSTICE_SKY_ATMOSPHERE_GLSL
#define SOLSTICE_SKY_ATMOSPHERE_GLSL

#include "color_rec2020.glsl"
#include "noise.glsl"

// Henyey-Greenstein phase function
float hgPhase(float cosTheta, float g) {
    float g2 = g * g;
    float denom = max(1.0 + g2 - 2.0 * g * cosTheta, 1e-4);
    return (1.0 - g2) / (4.0 * 3.14159265 * pow(denom, 1.5));
}

// Compute physical sun directional light color in Linear Rec.2020
vec3 getSunLightColorRec2020(float sunElevation, float rainStrength) {
    float dayFactor = smoothstep(-0.06, 0.14, sunElevation);
    float goldenFactor = smoothstep(-0.04, 0.06, sunElevation) * (1.0 - smoothstep(0.12, 0.42, sunElevation));

    vec3 noonSun    = vec3(1.05, 0.99, 0.91);     // Crisp natural ~5700K daylight
    vec3 sunsetSun  = vec3(1.88, 0.62, 0.055);    // Rich golden-amber Rec.2020 sunlight
    vec3 horizonSun = vec3(2.20, 0.32, 0.015);    // Deep fiery Rec.2020 sunset crimson-amber

    vec3 col = mix(horizonSun, sunsetSun, smoothstep(-0.03, 0.09, sunElevation));
    col = mix(col, noonSun, smoothstep(0.06, 0.34, sunElevation));
    col = mix(col, vec3(0.70, 0.76, 0.85) * 0.42, rainStrength * 0.85);
    return col * dayFactor * (1.0 + goldenFactor * 0.35);
}

vec3 getMoonLightColorRec2020(float moonElevation, float rainStrength) {
    float nightFactor = smoothstep(-0.05, 0.18, moonElevation);
    vec3 moonCol = vec3(0.22, 0.40, 0.92); // Pure cool Rec.2020 moonlight
    return moonCol * nightFactor * (1.0 - rainStrength * 0.65);
}

// Physically-inspired Rayleigh + Mie sky radiance in Linear Rec.2020
// Eliminates artificial pink haze; uses genuine Rec.2020 sapphire zenith & golden-amber sunset!
vec3 computeSkyAtmosphereRec2020(
    vec3 viewDirWorld,
    vec3 sunDirWorld,
    vec3 moonDirWorld,
    float rainStrength,
    float frameTimeCounter,
    bool includeSunAndStars
) {
    vec3 dir = normalize(viewDirWorld);
    float up = clamp(dir.y, 0.0, 1.0);
    float sunEl = sunDirWorld.y;
    float moonEl = moonDirWorld.y;
    float sunCos = dot(dir, sunDirWorld);
    float sunAzimuthAlign = clamp(sunCos * 0.5 + 0.5, 0.0, 1.0);

    float dayWeight    = smoothstep(-0.10, 0.22, sunEl);
    float sunsetWeight = smoothstep(-0.14, 0.02, sunEl) * (1.0 - smoothstep(0.08, 0.38, sunEl));
    float nightWeight  = 1.0 - smoothstep(-0.14, 0.06, sunEl);

    // Clear Midday Rayleigh sky in Rec.2020 (deep pure sapphire zenith -> luminous crisp azure horizon)
    vec3 dayZenith   = vec3(0.036, 0.22, 1.08) * 1.48;
    vec3 dayHorizon  = vec3(0.56,  0.84, 1.24) * 1.32;

    // Golden Hour / Sunset sky in Rec.2020:
    // Warm golden-amber horizon -> warm apricot mid-sky -> serene deep cobalt zenith (zero magenta band!)
    vec3 duskZenith       = vec3(0.020, 0.125, 0.62) * 0.95;
    vec3 duskHorizonSun   = vec3(2.55,  0.82,  0.03) * 1.25; // Luminous wide-gamut Rec.2020 golden-amber!
    vec3 duskHorizonAway  = vec3(0.28,  0.34,  0.52) * 0.80; // Clean cool blue-slate anti-solar horizon
    vec3 duskHorizon      = mix(duskHorizonAway, duskHorizonSun, pow(sunAzimuthAlign, 1.50));

    // Deep atmospheric night sky (genuine dark-room OLED depth!)
    vec3 nightZenith  = vec3(0.0025, 0.0065, 0.026) * NIGHT_BRIGHTNESS;
    vec3 nightHorizon = vec3(0.010,  0.022,  0.056) * NIGHT_BRIGHTNESS;

    vec3 zenith  = mix(nightZenith,  dayZenith,  dayWeight);
    vec3 horizon = mix(nightHorizon, dayHorizon, dayWeight);
    zenith  = mix(zenith,  duskZenith,  sunsetWeight * 0.92);
    horizon = mix(horizon, duskHorizon, sunsetWeight * 0.95);

    // Overcast rain sky
    vec3 rainZenith  = mix(vec3(0.012, 0.016, 0.028), vec3(0.24, 0.30, 0.38), dayWeight);
    vec3 rainHorizon = mix(vec3(0.020, 0.026, 0.040), vec3(0.42, 0.48, 0.55), dayWeight);
    zenith  = mix(zenith,  rainZenith,  rainStrength * 0.85);
    horizon = mix(horizon, rainHorizon, rainStrength * 0.85);

    // Smooth atmospheric airmass gradient + warm golden mid-band at sunset (eliminates pink crossover!)
    float airmassGrad = pow(1.0 - up, mix(2.2, 3.1, sunsetWeight));
    vec3 sky = mix(zenith, horizon, airmassGrad);
    if (sunsetWeight > 0.01) {
        float midT = (up - 0.16) / 0.16;
        float midBand = exp(-(midT * midT)) * sunsetWeight * (1.0 - rainStrength * 0.8);
        vec3 warmBridge = mix(vec3(0.18, 0.28, 0.46), vec3(1.15, 0.62, 0.12), pow(sunAzimuthAlign, 1.3));
        sky = mix(sky, sky * 0.65 + warmBridge * 0.55, midBand * 0.65);
    }

    // Ground scatter below horizon
    if (dir.y < 0.0) {
        sky *= mix(1.0, 0.28, clamp(-dir.y * 5.0, 0.0, 1.0));
    }

    // Mie forward scattering solar aureole (luminous wide-gamut halo around the sun!)
    float mieWide  = hgPhase(sunCos, 0.64);
    float mieTight = hgPhase(sunCos, 0.90);
    vec3 sunScatterCol = mix(vec3(2.40, 0.56, 0.02), vec3(1.22, 1.04, 0.82), smoothstep(-0.02, 0.30, sunEl));
    float sunVis = smoothstep(-0.10, 0.04, sunEl) * (1.0 - rainStrength * 0.85);
    sky += sunScatterCol * (mieWide * 0.55 + mieTight * 0.42) * sunVis * (1.0 + sunsetWeight * 1.65);

    // Subtle lunar halo at night
    float moonCos = dot(dir, moonDirWorld);
    float moonVis = smoothstep(-0.06, 0.12, moonEl) * nightWeight * (1.0 - rainStrength * 0.85);
    sky += vec3(0.22, 0.38, 0.82) * hgPhase(moonCos, 0.78) * 0.16 * moonVis;

    if (includeSunAndStars) {
        // Crisp HDR1000 Solar Disc with physical limb darkening (glows genuinely to ~920-1000 nits!)
        float sunAngularRadius = 0.9986;
        if (sunCos > sunAngularRadius && sunVis > 0.001) {
            float mu = sqrt(clamp((sunCos - sunAngularRadius) / (1.0 - sunAngularRadius), 0.0, 1.0));
            float limb = mix(0.50, 1.0, pow(mu, 0.48));
            vec3 discEdge = mix(vec3(2.60, 0.88, 0.08), vec3(1.30, 1.18, 1.02), smoothstep(0.0, 0.25, sunEl));
            vec3 discCore = mix(vec3(2.20, 1.48, 0.52), vec3(1.35, 1.28, 1.18), smoothstep(0.0, 0.25, sunEl));
            vec3 discCol = mix(discEdge, discCore, pow(mu, 1.4));
            sky += discCol * limb * 48.0 * sunVis;
        }

        // Crisp Moon Disc at night (~160-240 nits, luminous against deep dark night sky!)
        float moonAngularRadius = 0.9990;
        if (moonCos > moonAngularRadius && moonVis > 0.001) {
            float mu = sqrt(clamp((moonCos - moonAngularRadius) / (1.0 - moonAngularRadius), 0.0, 1.0));
            vec2 mUv = dir.xz / max(abs(dir.y) + 0.4, 0.4) * 35.0;
            float maria = mix(0.72, 1.08, fbm2D(mUv, 3));
            sky += vec3(0.95, 1.00, 1.16) * pow(mu, 0.35) * maria * 1.85 * moonVis;
        }

        // Crisp Spectral Stars + Milky Way at night
        if (nightWeight > 0.05 && dir.y > 0.02 && rainStrength < 0.8) {
            vec2 starUv = dir.xz / (dir.y + 0.35) * 195.0;
            vec2 starGrid = floor(starUv);
            float starRand = hash12(starGrid);
            if (starRand > 0.9925) {
                vec2 starCell = fract(starUv) - 0.5;
                float starDist = length(starCell);
                float starCore = exp(-starDist * starDist * 48.0);
                float twinkle = 0.72 + 0.28 * sin(frameTimeCounter * (2.4 + fract(starRand * 97.3) * 4.0) + starRand * 628.0);
                float temp = fract(starRand * 413.7);
                vec3 starCol = mix(vec3(0.55, 0.80, 1.65), vec3(1.55, 0.92, 0.45), temp);
                float brightness = pow((starRand - 0.9925) / 0.0075, 1.55) * 3.4 + 0.18;
                sky += starCol * starCore * twinkle * brightness * nightWeight * smoothstep(0.02, 0.20, dir.y) * (1.0 - rainStrength);
            }
            float mwAxis = abs(dir.x * 0.62 + dir.z * 0.78 - dir.y * 0.25);
            float mwBand = exp(-mwAxis * mwAxis * 14.0) * smoothstep(0.05, 0.35, dir.y);
            float mwDetail = fbm2D(dir.xz / (dir.y + 0.6) * 4.5, 4);
            sky += vec3(0.015, 0.020, 0.045) * mwBand * mwDetail * nightWeight * (1.0 - rainStrength) * NIGHT_BRIGHTNESS;
        }
    }

    return max(sky, vec3(0.0));
}

// Volumetric-style self-shadowed layered cumulus clouds in Linear Rec.2020
vec4 computeVolumetricCloudsRec2020(
    vec3 rayDirWorld,
    vec3 cameraWorldPos,
    vec3 sunDirWorld,
    vec3 moonDirWorld,
    float rainStrength,
    float frameTimeCounter,
    vec3 skyAmbientHorizon
) {
    if (CLOUD_DENSITY <= 0.01 || rayDirWorld.y <= 0.018) {
        return vec4(0.0);
    }

    float cloudBaseY = 265.0;
    float tHit = (cloudBaseY - cameraWorldPos.y) / max(rayDirWorld.y, 0.018);
    if (tHit < 0.0 || tHit > 16000.0) return vec4(0.0);

    vec2 p = (cameraWorldPos.xz + rayDirWorld.xz * tHit) * 0.00110;
    vec2 wind = vec2(frameTimeCounter * 0.0070, frameTimeCounter * 0.0030);

    float baseShape = fbm2D(p + wind, 4);
    float detail = fbm2D(p * 3.2 - wind * 1.4, 3);
    float coverage = mix(0.47, 0.30, rainStrength);
    float density = smoothstep(coverage, coverage + 0.34, baseShape * 0.76 + detail * 0.28);
    density *= CLOUD_DENSITY;
    if (density <= 0.002) return vec4(0.0);

    bool isDay = sunDirWorld.y > -0.05;
    vec3 lightDir = isDay ? sunDirWorld : moonDirWorld;
    vec2 lightStep = (lightDir.xz / max(abs(lightDir.y) + 0.26, 0.26)) * 0.085;

    float shadowAccum = 0.0;
    for (int i = 1; i <= 4; i++) {
        vec2 sp = p + lightStep * float(i);
        float sd = smoothstep(coverage, coverage + 0.34, fbm2D(sp + wind, 3) * 0.85 + 0.10);
        shadowAccum += sd;
    }
    float transmittance = exp(-shadowAccum * 0.85);

    // Crisp silver-lining Henyey-Greenstein forward scattering around sun
    float cosTheta = dot(rayDirWorld, lightDir);
    float phase = mix(0.62, 1.0 + hgPhase(cosTheta, 0.74) * 2.8, 0.70);
    float powder = 1.0 - exp(-density * 2.8);

    vec3 directLight = isDay
        ? getSunLightColorRec2020(sunDirWorld.y, rainStrength) * 3.2
        : getMoonLightColorRec2020(moonDirWorld.y, rainStrength) * 0.32;

    vec3 litCol = directLight * transmittance * phase * (0.52 + 0.48 * powder);
    // Cool atmospheric shadow underside (prevents flat pinkish/grey clouds!)
    vec3 coolShadowTint = mix(vec3(0.012, 0.018, 0.042), vec3(0.28, 0.42, 0.68), smoothstep(-0.08, 0.25, sunDirWorld.y));
    vec3 ambCol = mix(coolShadowTint, skyAmbientHorizon * 0.36, 0.45) * mix(0.32, 0.50, clamp(density, 0.0, 1.0));
    vec3 cloudCol = litCol + ambCol;

    float horizonFade = smoothstep(0.018, 0.15, rayDirWorld.y);
    float alpha = clamp(density * 0.90 * horizonFade, 0.0, 0.94);

    return vec4(cloudCol, alpha);
}

#endif
