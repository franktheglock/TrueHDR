# Shaderpack Author's Guide: Building Native HDR1000 Shaderpacks for TrueHDR

A practical, copy-pasteable engineering guide for **Iris / OptiFine shaderpack authors** who want their pack to output *real* HDR — not tone-mapped SDR pretending to be HDR — on Minecraft 26.3 with **TrueHDR**.

Everything below is what was actually required to build and ship **SolsticeHDR1000**, the bundled reference pack. Where a shortcut looks tempting and breaks, it says so.

---

## Contents

1. [How TrueHDR handshakes with your shaderpack](#1-how-truehdr-handshakes-with-your-shaderpack)
2. [The output contract (what `final.fsh` must write)](#2-the-output-contract-what-finalfsh-must-write)
3. [Critical Iris pipeline requirements (real pitfalls)](#3-critical-iris-pipeline-requirements-real-pitfalls)
4. [Cinema-grade HDR1000 grading & tone mapping](#4-cinema-grade-hdr1000-grading--tone-mapping)
5. [Testing & verifying with TrueHDR's built-in tools](#5-testing--verifying-with-truehdrs-built-in-tools)
6. [Appendix: file tree, zip recipe, checklist](#6-appendix-file-tree-zip-recipe-checklist)

---

## 1. How TrueHDR handshakes with your shaderpack

### 1.1 The declaration file

Drop a **`hdr1000.properties`** file next to your shaders — either at `shaders/hdr1000.properties` (preferred) or at the pack root as `hdr1000.properties`. TrueHDR looks for both, in both a folder-installed pack and a `.zip`.

`shaders/hdr1000.properties`:

```properties
# TrueHDR Shaderpack Capability Declaration
# Tells TrueHDR mod that final.fsh outputs linear ITU-R BT.2020 HDR1000
# directly into MainTarget (RGBA16F), scaled so 1.0 = 100 nits (10.0 = 1000 nits).
hdr.format=LINEAR_REC2020_100NITS
hdr.peakNits=1000
hdr.paperWhiteNits=203
```

| Key | Read by TrueHDR? | Meaning |
|---|---|---|
| `hdr.format` | **Yes** | The machine-readable handshake. Must be `LINEAR_REC2020_100NITS` (case-insensitive). |
| `hdr.peakNits` | No (metadata) | Document your designed peak. Keep it equal to what your tone mapper targets. |
| `hdr.paperWhiteNits` | No (metadata) | Document your BT.2408 diffuse anchor. Keep it equal to `HDR_PAPER_WHITE` in your pack. |

Two behaviors worth knowing precisely:

* **An empty `hdr.format=` is also accepted** as compatible. That's a deliberate leniency for packs that ship the file only to document peak/paper-white. Don't rely on it: write the value.
* **Any other value means "not native"** and TrueHDR treats your output as plain sRGB SDR (it will convert and anchor it at paper white, which will look wrong for an HDR pack — flat, dim highlights, no headroom).

The user's `/hdr peak` / `/hdr paper` config values always win over these numbers for the actual pipeline. The properties file describes *your design*; the config describes *their hardware*.

### 1.2 Detection, and `mode`

Detection runs every frame through a reflection bridge into Iris (`IrisApi.isShaderPackInUse()`, `Iris.getCurrentPackName()`, `Iris.getShaderpacksDirectory()`), and the pack is only re-inspected when the shaders-enabled flag or the pack name changes. Consequences for you:

* Switching packs or toggling shaders off/on takes effect **immediately** — no restart, no `/reload`.
* Only the **currently active** pack is inspected. Nothing is pre-scanned or cached across packs.
* `/hdr mode` changes invalidate the cache (`IrisCompat.invalidate()`), so users can force a re-check.

`mode` decides how the scene buffer is interpreted:

| `mode` | Scene interpretation | When to use |
|---|---|---|
| `AUTO` (default) | Native linear Rec.2020 **iff** the active pack declares `hdr1000.properties`; otherwise sRGB SDR | Normal operation |
| `HDR1000_NATIVE` | Always linear Rec.2020 (`1.0 = 100 nits`) | For your pack during development, or if you ship without the properties file |
| `SDR_CALIBRATED` | Always sRGB SDR | Debugging a pack that shouldn't be HDR-managed |

**Test both `AUTO` and `HDR1000_NATIVE`.** If they don't look identical with your pack active, your declaration file is missing/misplaced and `AUTO` silently fell back to SDR interpretation — the single most common "my HDR pack looks washed out" bug.

### 1.3 What TrueHDR does with your frame

```text
final.fsh  ──►  MainTarget (RGBA16F, linear Rec.2020, 1.0 = 100 nits)
                     │
                     ├─ scene captured before any 2D GUI draw
                     └─ HUD drawn to an isolated RGBA8 target
                                     │
                    TrueHDR composite:
                      · PQ (ST.2084) OETF on scene + UI nits
                      · 10-bit TPDF dither in PQ space
                      · or color-managed Rec.2020→Rec.709 SDR fallback (F8 / SDR display)
                                     │
                    HDR10 swapchain (R10G10B10A2_UNORM, PQ/Rec.2020, ST.2086 metadata)
```

You are responsible for exactly one thing: **nits, in linear Rec.2020, in `final.fsh`**. TrueHDR owns encoding, presentation, UI, dithering and fallback.

---

## 2. The output contract (what `final.fsh` must write)

### 2.1 Format and range

* TrueHDR upgrades `MainTarget` to **`GL_RGBA16F`** (half float) for you — `MixinMainTarget` / `MixinRenderTarget` / `MixinGlDevice` re-back the texture while preserving RenderPearl frontend metadata.
* **Do not clamp at `1.0`.** There is no clamp. Half-float gives you ~65k of range; use `0.0 … ~12.0` and let highlights live.
* For *your own* Iris buffers (`colortex0..N`) you must still declare `RGBA16F` yourself (see §3.1).

### 2.2 Color space and scale

**Linear ITU-R BT.2020 (Rec.2020), display-referred, where `1.0 = 100 nits`.**

| Buffer value | Nits | Reference |
|---|---|---|
| `0.0` | 0 | Black |
| `0.5` | 50 | Deep shadow detail |
| `1.0` | 100 | — |
| **`2.03`** | **203** | **BT.2408 HDR diffuse reference white** |
| `4.8` | 480 | Solid specular / small light source |
| `6.0` | 600 | Torch core, lantern flame |
| `10.0` | 1000 | HDR1000 peak |

Anchoring diffuse midtones at `2.03` is what makes the image read as *correctly exposed HDR* rather than "SDR with a bright sun". At `1.0` (100 nits) your grass looks under-lit next to a 203-nit desktop white; at `10.0` it looks like a phone photo.

### 2.3 What you must **not** do in `final.fsh`

| ❌ Do not | Why |
|---|---|
| Apply sRGB gamma / `linearToSrgb()` | TrueHDR assumes linear light; gamma here double-encodes and crushes shadows |
| Apply PQ / ST.2084 yourself | TrueHDR applies the exact OETF (and 10-bit TPDF dither in PQ space) after UI compositing |
| Bake a "display" tone map to 0–1 | There is no display yet at this point. Tone map *to nits*, not to code values |
| Blur/add UI, crosshairs, or subtitles | TrueHDR isolates and composites the HUD in nits; your copy would double-render it |
| Clamp with `clamp(c, 0.0, 1.0)` "for safety" | Clamping is the exact bug this mod exists to avoid |
| Add film grain / dither in `final` | TrueHDR already dithers in PQ; stacking noise here creates visible low-nit crawling |

### 2.4 A minimal, correct `final.fsh`

```glsl
#version 330 compatibility
#include "lib/config.glsl"
#include "lib/color_rec2020.glsl"

uniform sampler2D colortex0;   // linear Rec.2020 physical scene radiance (1.0 = 100 nits)
uniform sampler2D colortex4;   // optional optical bloom buffer

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    vec3 radiance = texture(colortex0, vTexCoord).rgb;
    vec3 bloom    = texture(colortex4, vTexCoord).rgb;

    // NaN/Inf guard — see §3.6, this is not optional
    if (any(isnan(radiance)) || any(isinf(radiance))) radiance = vec3(0.0);
    if (any(isnan(bloom))    || any(isinf(bloom)))    bloom    = vec3(0.0);

    vec3 combined = max(radiance, vec3(0.0)) + max(bloom, vec3(0.0)) * 0.068;

    // Tone map to NITS (not to 0..1!). Output: 1.0 = 100 nits, 10.0 = 1000 nits.
    vec3 hdr2020 = hdr1000ToneMapRec2020(combined, float(HDR_PAPER_WHITE), float(HDR_PEAK_NITS));

    fragColor = vec4(hdr2020, 1.0);   // no gamma. no PQ. no clamp.
}
```

---

## 3. Critical Iris pipeline requirements (real pitfalls)

Everything in this section cost real debugging time on SolsticeHDR1000. They are ordered roughly by how badly they break HDR output.

### 3.1 Declare `RGBA16F` buffer formats **in GLSL**, not in `shaders.properties`

`shaders.properties` cannot set buffer formats. Iris resolves `colortexNFormat` by scanning the **program source** for `const int colortexNFormat = RGBA16F;`. In the shipped pack these constants live inside a `/* ... */` block so the tokens are present in the source for Iris's const parser while staying inert GLSL:

```glsl
/*
const int colortex0Format = RGBA16F;
const int colortex1Format = RGBA16F;
const int colortex2Format = RGBA16F;
const int colortex3Format = RGBA16F;
const int colortex4Format = RGBA16F;
const int colortex5Format = RGBA16F;
*/
```

Declare them in **every pass that needs the buffer** (`deferred.fsh`, `composite.fsh`, and the dimension copies). If you omit the declaration in one pass, Iris may hand that pass an `RGBA8` view and your carefully preserved 600-nit specular silently clips to 1.0 — with no error, no warning, and no log line.

While you're here, note the same comment-directive mechanism for draw buffers (`/* DRAWBUFFERS:012 */`) — it must sit **directly** above the `layout(location = ...) out` declarations it refers to.

### 3.2 Use exact conversion matrices and the exact sRGB EOTF

Anything derived from an sRGB texture, sky gradient, or vanilla color needs the **exact IEC 61966-2-1** transfer function. `pow(c, 2.2)` lifts blacks by ~5–8% and desaturates shadows — in SDR that reads as "crunchy contrast"; at 1000 nits with deep OLED blacks it reads as *broken*: milky, flat, and obviously lifted.

```glsl
// Exact ITU-R BT.709 (sRGB) -> ITU-R BT.2020 linear (column-major)
const mat3 REC709_TO_REC2020 = mat3(
    0.6274039, 0.0690973, 0.0163914,
    0.3292830, 0.9195404, 0.0880133,
    0.0433131, 0.0113623, 0.8955953
);

// Exact ITU-R BT.2020 -> ITU-R BT.709 linear (column-major)
const mat3 REC2020_TO_REC709 = mat3(
     1.6604910, -0.1245505, -0.0181508,
    -0.5876411,  1.1328999, -0.1005789,
    -0.0728499, -0.0083494,  1.1187297
);

// Exact ITU-R BT.2020 luminance weights — use these, not 0.2126/0.7152/0.0722
const vec3 LUMA_2020 = vec3(0.2627, 0.6780, 0.0593);

float luma2020(vec3 c) { return dot(c, LUMA_2020); }

// Exact IEC 61966-2-1 sRGB EOTF -> linear Rec.709
vec3 srgbToLinear709(vec3 c) {
    c = max(c, vec3(0.0));
    vec3 lo = c / 12.92;
    vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), c));
}

// Minecraft sRGB texture colour -> linear Rec.2020 albedo
vec3 srgbToLinear2020(vec3 srgb) {
    return max(REC709_TO_REC2020 * srgbToLinear709(srgb), vec3(0.0));
}
```

Two more traps:

* Using **Rec.709 luma** while working in Rec.2020. Your highlight shoulder and bloom threshold will then skew: greens bloom less, blues more. Always `LUMA_2020`.
* Forgetting that `REC2020_TO_REC709` **can produce negatives** (that's what the GAMUT debug view visualizes). Guard with `max(..., 0.0)` only where you actually need a legal Rec.709 value, and never clamp early in the scene buffer — the negative lobes are the wide-gamut information.

> A `pow(c, 2.2)` shortcut is tolerable only inside an *artistic* chromaticity ramp, such as the Planckian blackbody helper in §4.4, where the curve is a look, not a signal decode. Never for albedo, sky, or block textures.

### 3.3 Discrete material IDs and normals: kill the alpha corruption

If you pass material families or normals through G-buffer channels, Iris's alpha handling will corrupt them. The pack ships these exact settings in `shaders.properties`:

```properties
# Disable blending on opaque G-buffers (and especially colortex1/colortex2 normals & material IDs)
# so alpha/AO values never corrupt discrete material codes or surface normals
separateAo=false

blend.gbuffers_terrain=off
blend.gbuffers_entities.colortex1=off
blend.gbuffers_entities.colortex2=off
blend.gbuffers_block.colortex1=off
blend.gbuffers_block.colortex2=off
blend.gbuffers_hand.colortex1=off
blend.gbuffers_hand.colortex2=off
blend.gbuffers_textured.colortex1=off
blend.gbuffers_textured.colortex2=off
```

Why each one:

* **`separateAo=false`** — with `true`, Iris patches AO into a separate pass, which can write a coverage alpha into your normal/material buffers. `matId` values shift by one, or normals come back with a stray `0.8` alpha. Cured by turning it off.
* **`blend.<pass>.colortex1/2=off`** — blending a discrete code with whatever was already there (`src*alpha + dst*(1-alpha)`) turns `matId = 11` (lava) into `9.6` next to a translucent neighbor. Non-integer material codes then fail every `if (matId == 11)` test, so lava stops glowing in exactly the places it matters.
* **Per-buffer syntax matters.** `blend.gbuffers_entities=off` disables blending for the whole program and can break genuinely translucent content. Target `colortex1`/`colortex2` explicitly.

And in GLSL, **always** pass discrete data through `flat` varyings:

```glsl
// vertex
flat out float vMatCode;

// fragment
flat in float vMatCode;
int code = int(vMatCode + 0.5);
```

Without `flat`, the code is interpolated between vertices of different materials. A stone block next to a redstone-ore block produces `matId ≈ 12.5` across the shared triangle — a gradient of garbage emissive values. This bug looks like "random glowing seams", and it is purely an interpolation artifact.

### 3.4 Preserve post-deferred translucent content (the `colortex0` / `3` / `4` pattern)

This is the most common structural mistake: writing translucent surfaces into `colortex0` during `gbuffers_water`, which destroys the lit opaque scene that everything downstream needs.

The pack's contract:

| Buffer | Contents | Written by |
|---|---|---|
| `colortex0` | **Final lit opaque HDR scene** (only written by `composite`, `DRAWBUFFERS:0`) | `composite.fsh` |
| `colortex1` | view-space normals (`RGBA16F`) | gbuffers / `gbuffers_water` |
| `colortex2` | meta: material code, lightmap, flags (`RGBA16F`) | gbuffers / `gbuffers_water` |
| `colortex3` | **clean read-only copy** of the lit opaque scene, for refraction / SSR / bloom-safe sampling | `deferred.fsh` (`DRAWBUFFERS:03`) |
| `colortex4` | translucent surface attributes (water albedo, `.a` = steepness/foam mask); later reused as the bloom pyramid | `gbuffers_water`, `composite1/2/3` |
| `colortex5` | aux copy for the separable bloom blur | `composite2` |

The translucent pass therefore writes `/* DRAWBUFFERS:412 */` with blending **off**:

```glsl
/* DRAWBUFFERS:412 */
layout(location = 0) out vec4 outSurface;   // -> colortex4
layout(location = 1) out vec4 outNormal;    // -> colortex1
layout(location = 2) out vec4 outMeta;      // -> colortex2
```

```properties
# gbuffers_water writes translucent attributes to colortex4/1/2 (not colortex0!) with blending off
blend.gbuffers_water=off
```

Two consequences that matter in an HDR pack specifically:

1. **`colortex0` must survive untouched** after your deferred pass. Minecraft forward-renders weather, block outlines, translucent entities, particles, beacon beams and the hand *after* deferred — they land in `colortex0` and must be visible. If `gbuffers_water` clobbered `colortex0`, those effects disappear, or appear only where your water didn't draw.
2. **Keep a clean opaque copy (`colortex3`)** so refraction, SSR and bloom can sample the scene *without* reading partially-composited translucency — otherwise water refracts itself and SSR eats its own reflections, producing recursive smearing that reads as "algorithm ghosting" in motion.

Note that `gbuffers_water` also floods waterfalls: keep real face orientation for fall faces and only apply the `+Y` wave normal to level water (the pack's `computeWaterSurfaceNormal` splits `steep`/`foam` for exactly this reason).

### 3.5 Dimension folders: no root fallback, `../` includes, UTF-8 no BOM, POSIX zip

Iris 1.11.x resolves per-dimension programs from **`world-1/`** (Nether) and **`world1/`** (The End), and **does not inherit** from the pack root. If `world-1/final.fsh` doesn't exist, that dimension either fails to load the pack or silently renders without your `final` pass — which, in an HDR pack, means raw ungraded radiance goes straight to the swapchain.

Rules that keep this sane:

* Keep a complete set: `deferred`, `composite`, `composite1..3`, `final`, all `gbuffers_*`, `shadow` in **each** dimension folder you support.
* Includes are relative to the **file**, so subfolder files need `../lib/...`:

  ```glsl
  // shaders/world1/composite.fsh
  #include "../lib/config.glsl"
  #include "../lib/color_rec2020.glsl"
  ```

* **Strict UTF-8 *without* BOM.** Iris's `jcpp` preprocessor chokes on a BOM at the start of an included file (typically as a confusing "unexpected token" on line 1). Windows PowerShell `Out-File`/`Set-Content` add BOMs by default — write with `[System.Text.UTF8Encoding]::new($false)` or plain `UTF8Encoding(false)` in your build script.
* **Ship the zip with POSIX forward-slash entry names.** `Compress-Archive` on Windows produces backslash entries that some Iris builds fail to resolve, so the pack "installs" but renders nothing. Build the archive with Python's `zipfile` or `zip -r`, never with Explorer's "Send to → Compressed folder" for release artifacts. See §6.2.
* Keep the `shaders/` folder at the archive root: `MyPack.zip → shaders/shaders.properties`, not `MyPack.zip → MyPack/shaders/...`.

### 3.6 Guard NaN/Inf at every hand-off

In half-float HDR, one `0.0/0.0` in a specular denominator becomes `NaN`, propagates through bloom, and — after the PQ OETF — presents as a solid white or black rectangle that survives only until you look at a different angle. It will not throw, and it will not be obvious in SDR testing.

```glsl
if (any(isnan(c)) || any(isinf(c))) c = vec3(0.0);
```

Where to put it, at minimum:

* start of `deferred.fsh` on every sampled G-buffer,
* immediately after any `pow()`, `normalize()`, `log()`, or division by a dot product,
* in `final.fsh` on **every** input, before the tone mapper (see §2.4).

TrueHDR also guards internally and counts offenders, so `nanPixelCount` in `*_stats.json` is your audit trail: it must be `0`. A non-zero count means your pack produced them, not the mod.

---

## 4. Cinema-grade HDR1000 grading & tone mapping

SDR shaderpack habits produce "phone photo HDR": everything mid-grey, highlights clipped, shadows lifted, and the whole image glowing. Here's what to do instead.

### 4.1 Anchor diffuse midtones to BT.2408 (~203 nits)

Decide that sunlit diffuse surfaces land at **203 nits = 2.03** in buffer units, and grade everything relative to that. Structure to aim for:

| Band | Nits | Content |
|---|---|---|
| Toe / shadows | 0 – 4 | Deep, grounded; OLED/Mini-LED black stays black |
| Shadow detail | 4 – 40 | Readable but dark; never lifted flat grey |
| Diffuse range | 40 – 203 | Grass, stone, wood — the bulk of the image |
| Specular | 203 – 600 | Water glints, polished metal, sunlit leaves |
| Emissive | 400 – 1000 | Torch cores, lava veins, soul fire, end rods |

If you're porting an existing pack, the most reliable path is: keep your existing HDR linear radiance math, then **scale so diffuse white lands at `paperWhiteNits / 100.0`** and add the shoulder — instead of rewriting the lighting.

### 4.2 Deep shadow toe, no flat grey

A linear toe in a bright display reads as fog. Use a quadratic-style toe that only bites below a few nits, then cross-fades back to linear so there's no visible band:

```glsl
float toe   = (Y * Y) / (Y + 0.008);           // gentle, never zero
float Ytoe  = mix(toe, Y, smoothstep(0.0, 0.08, Y));  // C0/C1-safe blend out by 8 nits
```

`Y` here is luminance in **100-nit units** (`2.03` = 203 nits), so `0.08` ≈ 8 nits.

### 4.3 C¹-continuous highlight shoulder up to peak

The shoulder must meet the linear section with **derivative 1.0** at the knee, or you get a visible crease across skies and skin. A Michaelis–Menten shoulder does this exactly:

```glsl
float knee     = refScale * 0.95;                              // ≈ 193 nits for 203-nit paper white
float headroom = max(peak - knee, 0.5);                         // peak = peakNits / 100.0
float excess   = Ytoe - knee;
float Ymapped  = knee + headroom * (excess / (excess + headroom));
```

Then reapply the mapped luminance to the **original chromaticity** so hues don't drift as they brighten:

```glsl
vec3 outCol = col * (Ymapped / Y);
```

Only at genuinely extreme luminance do you allow a path to white (specular cores, lava, the sun) — otherwise your fire and rubies desaturate far too early:

```glsl
float desatMid  = smoothstep(refScale * 2.75, peak * 1.05, Ymapped) * 0.28;  // ≈ >560 nits
float desatCore = smoothstep(peak * 0.72,     peak * 0.99, Ymapped) * 0.42;  // near peak
outCol = mix(outCol, vec3(Ymapped), clamp(desatMid + desatCore, 0.0, 0.65));
```

And finish with a **hue-preserving per-channel ceiling**, not a per-channel clamp:

```glsl
float maxCh = max(outCol.r, max(outCol.g, outCol.b));
if (maxCh > peak) {
    vec3 scaled = outCol * (peak / maxCh);
    float lostY = max(luma2020(outCol) - luma2020(scaled), 0.0);
    outCol = min(scaled + vec3(lostY * 0.45), vec3(peak));
}
```

A plain `min(c, vec3(peak))` shifts hues at the ceiling (a 1000-nit orange becomes yellow-white) and produces "highlight banding" that no amount of dithering fixes.

### 4.4 Physically-motivated Planckian emissives (wide-gamut Rec.2020)

This is where wide gamut earns its keep. Torches, lava, soul fire, redstone and the sun should have **different** chromaticities, and several of them genuinely outside Rec.709:

| Source | Blackbody / tint | Buffer nits |
|---|---|---|
| Torch, campfire, lantern flame | 1950 K → 2650 K by hotness | ~200–700 |
| Lava / magma veins | 1500 K → 2650 K | ~850–950 |
| Soul fire / soul lantern | Wide-gamut cyan `(0.08, 0.82, 1.55)` | ~450–900 |
| Glowstone, shroomlight | ~3000 K | ~300–600 |
| Sea lantern, end rod, beacon | Cool celestial `(0.82, 1.02, 1.18)` | ~450–900 |
| Redstone, portal, amethyst | Ruby/violet chroma extension | ~500–900 |

```glsl
// Planckian blackbody chromaticity in linear Rec.2020 (normalized to Y = 1)
vec3 blackbodyRec2020(float kelvin) {
    float t = clamp(kelvin, 1000.0, 12000.0) / 100.0;
    vec3 rgb709;
    if (t <= 66.0) rgb709.r = 1.0;
    else           rgb709.r = clamp(1.292936 * pow(t - 60.0, -0.13320476), 0.0, 1.0);
    if (t <= 66.0) rgb709.g = clamp(0.39008158 * log(max(t, 1.0)) - 0.63184144, 0.0, 1.0);
    else           rgb709.g = clamp(1.12989086 * pow(t - 60.0, -0.07551485), 0.0, 1.0);
    if (t >= 66.0)      rgb709.b = 1.0;
    else if (t <= 19.0) rgb709.b = 0.0;
    else                rgb709.b = clamp(0.54320679 * log(max(t - 10.0, 1.0)) - 1.19625409, 0.0, 1.0);

    vec3 lin709 = pow(max(rgb709, vec3(0.0)), vec3(2.2));  // artistic ramp, not a signal decode
    vec3 c2020 = max(REC709_TO_REC2020 * lin709, vec3(0.0));

    // Extend spectral purity for genuine narrow-band incandescent sources (< 2600 K)
    float warm = smoothstep(3200.0, 1400.0, kelvin);
    if (warm > 0.0) {
        float y = max(luma2020(c2020), 1e-5);
        c2020 = mix(c2020, max(c2020 + vec3(0.16, -0.04, -0.02) * y, vec3(0.0)), warm * 0.65);
    }
    return c2020 / max(luma2020(c2020), 1e-5);
}
```

Two rules that prevent the "everything is neon" failure mode:

* **Mask by hot pixels, not by block ID.** A torch's *stick* and a lantern's *iron frame* are in the same block as the flame. Drive emissive by luminance/chroma masks (`smoothstep`) so wood and metal stay unlit, and only the flame gets 600 nits.
* **Keep dark crusts grounded.** Lava's basalt crust should sit near 20–40 nits while veins hit 900. Uniform-bright lava is the classic tell of a fake-HDR shader.

### 4.5 High-threshold optical bloom (> 250–270 nits)

Bloom at SDR threshold (`1.0` in a 0–1 pipeline) makes the whole image hazy. In nits, "bright enough to bloom" means **above ~250–270 nits** — i.e. above your paper white plus real headroom, so only genuine light sources halo:

```glsl
// Karis-weighted prefilter (kills specular fireflies), then soft-knee threshold
float w0 = 1.0 / (1.0 + luma2020(s0));   // ... per tap
vec3  col = (s0*w0 + s1*w1 + s2*w2 + s3*w3) / max(w0 + w1 + w2 + w3, 1e-4);

float Y         = luma2020(col);
float threshold = 1.35;                  // ≈ 270 nits in physical radiance units
float knee      = 0.65;
float soft      = clamp(Y - threshold + knee, 0.0, 2.0 * knee);
soft            = (soft * soft) / max(4.0 * knee, 1e-4);
float contrib   = max(soft, Y - threshold) / max(Y, 1e-4);

vec3 bright = col * clamp(contrib, 0.0, 1.0);
float bY = luma2020(bright);
if (bY > 6.5) bright *= (6.5 / bY);       // cap the sun disc so bloom stays silky
```

Keep the composite weight low (`combined += bloom * 0.068`) and use a separable 13-tap Gaussian on a half-res chain. In HDR, *restraint* in bloom is what separates "cinematic" from "gaming monitor demo".

### 4.6 A complete starter tone mapper

```glsl
// Input : unbounded linear Rec.2020 radiance (1.0 = sunlit diffuse reference white)
// Output: display-referred linear Rec.2020 in 100-nit units (2.03 = 203 nits, 10.0 = 1000 nits)
vec3 hdr1000ToneMapRec2020(vec3 radiance, float paperWhiteNits, float peakNits) {
    radiance = max(radiance, vec3(0.0));

    float refScale = paperWhiteNits / 100.0;
    float peak     = peakNits / 100.0;
    vec3  col      = radiance * refScale;

    float Y = luma2020(col);
    if (Y <= 1e-6) return vec3(0.0);

    // 1. grounded cinema toe
    float toe  = (Y * Y) / (Y + 0.008);
    float Ytoe = mix(toe, Y, smoothstep(0.0, 0.08, Y));

    // 2. C1 shoulder with unit derivative at the knee
    float knee    = refScale * 0.95;
    float mapped  = Ytoe;
    if (Ytoe > knee) {
        float excess   = Ytoe - knee;
        float headroom = max(peak - knee, 0.5);
        mapped = knee + headroom * (excess / (excess + headroom));
    }

    // 3. luminance-only remap preserves chromaticity across the shoulder
    vec3 outCol = col * (mapped / Y);

    // 4. incandescence path to white only at extreme luminance
    float desatMid  = smoothstep(refScale * 2.75, peak * 1.05, mapped) * 0.28;
    float desatCore = smoothstep(peak * 0.72,     peak * 0.99, mapped) * 0.42;
    outCol = mix(outCol, vec3(mapped), clamp(desatMid + desatCore, 0.0, 0.65));

    // 5. hue-preserving ceiling
    float maxCh = max(outCol.r, max(outCol.g, outCol.b));
    if (maxCh > peak) {
        vec3 scaled = outCol * (peak / maxCh);
        float lostY = max(luma2020(outCol) - luma2020(scaled), 0.0);
        outCol = min(scaled + vec3(lostY * 0.45), vec3(peak));
    }

    return max(outCol, vec3(0.0));
}
```

Expose peak and paper white as Iris settings so users can match their panel:

```glsl
// lib/config.glsl
#define HDR_PEAK_NITS 1000   // [400 600 800 1000 1200 1500]
#define HDR_PAPER_WHITE 203  // [140 170 203 240 280]

// shaders.properties
// screen = HDR_PEAK_NITS HDR_PAPER_WHITE BLOOM_INTENSITY ...
```

---

## 5. Testing & verifying with TrueHDR's built-in tools

### 5.1 The one-line sanity check

`/hdr status` must show a **native pack active**, e.g.:

```text
... | Enabled=true | Mode=AUTO | NativeHDRPack=true (MyPack) | Peak=1000.0nit PaperWhite=203.0nit UI=220.0nit
```

If `NativeHDRPack=false`, fix §1.1 before looking at anything else. Everything you see is being interpreted as SDR.

### 5.2 `F10` — the four debug views

| View | Use it to verify |
|---|---|
| `HEATMAP` | Exposure *numerically*. Black → green at 203 nits → amber → red → white at 1000. Your diffuse grass should sit green; your torch flame yellow/red; **nothing important should be solid white** (that's your tone mapper clipping) |
| `GAMUT` | That you actually use wide gamut. Magenta pixels = outside Rec.709. Soul fire, lava cores, redstone, deep sky gradients should light up; grey everywhere else means you're still effectively Rec.709 |
| `SPLIT` | Left: SDR-managed Rec.709 at paper white. Right: HDR1000. Check that the HDR side keeps detail the SDR side loses (cloud edges, sunlit sand, water glints) and that **both sides show the same exposure**. If the HDR side looks uniformly brighter, your midtones are anchored above 203 nits |
| `PATTERN` | Hardware calibration, independent of your pack. Compare the labelled 203 bar against the SDR-white strip: they should match. If 203 vs 480 looks identical, your display is clamping well below the configured peak |

`PATTERN` is deliberately scene-independent and absolute (bars at 0 / 80 / 203 / 480 / 600 / 800 / 1000 nits; the bottom strip shows Rec.709 primaries above the same drives in Rec.2020). Use it to separate "my shader is wrong" from "my monitor is clamping".

### 5.3 `F8` — the color-managed SDR fallback check

Press `F8` with your pack active. You should get a *good SDR image*, not a dim grey one:

* diffuse midtones roughly unchanged (the Rec.2020→Rec.709 shoulder only bites above 0.80 of paper white),
* highlights rolled off smoothly, not clipped to a hard edge,
* no hue shift in saturated emissives,
* HUD still crisp and correctly weighted.

Two failure signatures to look for:

| Symptom on `F8` | Cause |
|---|---|
| Whole image dark and desaturated | You applied PQ or an extra gamma in `final.fsh` (§2.3) |
| Flat grey wash, no depth in shadows | Your toe lowered the signal floor and then got re-encoded — check you never output negative or `< 1e-5` values that nail to black |
| HUD brighter in SDR than HDR | You composited UI into `colortex0` yourself (§3.4) |

### 5.4 `F9` — the quantitative bundle

Writes to `hdr_captures/` (OpenGL) as `hdr_<yyyyMMdd_HHmmss>_*`, or `hdr_vk_<yyyyMMdd_HHmmss>_*` on the Vulkan backend:

| File | Contents |
|---|---|
| `*_hdr10_pq16.png` | **True 16-bit RGB PNG**, ST.2084-encoded, with a `cICP` chunk `[9, 16, 0, 1]` (BT.2020 primaries, PQ transfer, RGB, full range) |
| `*_sdr_preview.png` | Rec.709 SDR preview for normal viewers and docs |
| `*_heatmap.png` | False-color nits map with a baked 0→1000 nit legend strip |
| `*_gamut.png` | Rec.2020 wide-gamut excursion map |
| `*_stats.json` | The numbers — this is what you iterate against |

`*_stats.json` fields:

```json
{
  "width": 2560, "height": 1440,
  "isLinearRec2020Input": true,
  "shaderPack": "MyPack",
  "paperWhiteNits": 203.0,
  "dxgiStatus": "GPU=... | Display=... (10bpc, DXGI_CS=12, Min=0.0513nit, Max=1156.2nit) | ... PQ_Rec2020=ACTIVE | HDR10_Meta=SET",
  "nits": {
    "min": 0.49, "p10": 13.74, "median_p50": 84.22, "mean": 108.73,
    "p95": 323.66, "p99": 481.01, "p99_9": 837.62, "max": 886.89,
    "maxChannelRec2020": [1000.00, 859.38, 1000.00]
  },
  "headroomPercent": {
    "above_203_nits_sdr_white": 16.14,
    "above_paper_white": 16.14,
    "above_400_nits": 2.48, "above_700_nits": 0.13, "above_900_nits": 0.00
  },
  "wideGamutOutsideRec709Percent": 3.54,
  "nanPixelCount": 0
}
```

**Targets for a healthy daylight frame:**

| Metric | Healthy | Meaning |
|---|---|---|
| `isLinearRec2020Input` | `true` | The handshake worked. `false` = your pack is being read as SDR |
| `nanPixelCount` | **`0`** | No NaN/Inf escaped your passes (§3.6) |
| `nits.min` | ~0.2–1.0 | Deep but not crushed; exactly `0.0` across the frame means you're clipping the toe |
| `nits.p10` | ~5–25 | Shadows with actual detail |
| `nits.median_p50` | ~60–120 | Diffuse midtones around the BT.2408 anchor (a *sunset* or *night* frame should be lower — that's correct) |
| `nits.p95` | ~250–400 | Some real specular/emissive content exists |
| `nits.max` | ~0.85–1.0 × peak | You approach the ceiling but don't blanket it |
| `wideGamutOutsideRec709Percent` | ~1–6% in vivid scenes, ~0 in fog/overcast | You're using Rec.2020 deliberately |
| `headroomPercent.above_900_nits` | small but non-zero when there are torches/lava/sun | Real HDR highlights |

**Targets for an emissive-heavy frame** (cave with one torch, lava sea): `p50` drops (dark scene), `max` climbs to ~0.9 × peak, `above_700_nits` rises a few percent. If `max` stays pinned at exactly `peakNits` across every frame, you're clamping instead of shoulder-mapping.

**Nits check on the PNG itself:** open `*_hdr10_pq16.png` on an HDR display. If Windows Photos renders it dark, the `cICP` chunk was stripped (some tools re-encode PNGs and drop ancillary chunks) — check with `pngcheck -v` or Python's `PIL`/`pypng` that `cICP` is present.

### 5.5 Suggested iteration loop

1. `/hdr mode hdr1000_native` while developing, so the handshake can't confuse a format bug with a detection bug.
2. `/hdr debug pattern` → verify your display/PC pipeline is sane (203 vs SDR white strip match).
3. `/hdr debug heatmap` → fix exposure: diffuse at 203 nits, nothing important at white.
4. `/hdr debug gamut` → confirm emissives are wide gamut, then check hue drift near the ceiling.
5. `F8` → confirm the SDR fallback is a *good* SDR image, not a dim one.
6. `F9` in day / sunset / night / cave / lava scenes → keep all five `*_stats.json` side by side and diff the `nits` block after every tone-mapping tweak.
7. Switch `/hdr mode auto`, restart the pack selection, and confirm `/hdr status` still reports `NativeHDRPack=true`.

---

## 6. Appendix: file tree, zip recipe, checklist

### 6.1 Minimum viable native HDR pack

```text
MyPack/
├── shaders/
│   ├── hdr1000.properties          # hdr.format=LINEAR_REC2020_100NITS (+ documented peak/paper white)
│   ├── shaders.properties          # separateAo=false, blend.*.colortex1/2=off, screen = ...
│   ├── block.properties            # material families for emissive masking (optional but recommended)
│   ├── lib/
│   │   ├── config.glsl             # HDR_PEAK_NITS / HDR_PAPER_WHITE / look settings
│   │   ├── color_rec2020.glsl      # matrices, LUMA_2020, srgbToLinear709, blackbody, tone mapper
│   │   └── lighting.glsl           # GGX + emissive Rec.2020 by material class
│   ├── deferred.fsh/.vsh           # lighting; writes colortex0 + clean copy in colortex3
│   ├── composite.fsh/.vsh          # transparency, SSR, volumetrics -> colortex0
│   ├── composite1.fsh/.vsh         # bloom prefilter (threshold ≈ 270 nits) -> colortex4
│   ├── composite2.fsh/.vsh         # horizontal blur -> colortex5
│   ├── composite3.fsh/.vsh         # vertical blur -> colortex4
│   ├── final.fsh/.vsh              # tone map to NITS -> RGBA16F MainTarget
│   ├── gbuffers_*.fsh/.vsh         # RGBA16F declarations, flat material codes
│   ├── shadow.fsh/.vsh
│   ├── world-1/                    # Nether: complete copy, ../lib includes
│   └── world1/                     # The End: complete copy, ../lib includes
└── (optional) hdr1000.properties   # pack-root fallback copy
```

### 6.2 Building a POSIX zip

```python
# tools/zip_pack.py  —  forward-slash entries, no BOM issues, deterministic order
import os, sys, zipfile

src, dst = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(dst, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for root, dirs, files in os.walk(src):
        dirs.sort(); files.sort()
        for name in files:
            path = os.path.join(root, name)
            arc = os.path.relpath(path, src).replace(os.sep, "/")
            zf.write(path, arc)
print("wrote", dst)
```

Verify before publishing:

```bash
python -c "import zipfile;print([i.filename for i in zipfile.ZipFile('MyPack.zip').infolist()][:5])"
# entries must look like 'shaders/shaders.properties', never 'shaders\\shaders.properties'
```

### 6.3 Ship checklist

- [ ] `shaders/hdr1000.properties` present with `hdr.format=LINEAR_REC2020_100NITS`
- [ ] `hdr.peakNits` / `hdr.paperWhiteNits` match your `HDR_PEAK_NITS` / `HDR_PAPER_WHITE` settings
- [ ] Every pass that touches a colortex declares its `RGBA16F` format
- [ ] `final.fsh` outputs linear Rec.2020 nits — **no** gamma, **no** PQ, **no** clamp
- [ ] `separateAo=false`, per-buffer blend off on `colortex1/2`, `blend.gbuffers_water=off`
- [ ] Material codes passed via `flat` varyings and masked by hot-pixel luminance, not block ID
- [ ] `gbuffers_water` writes `412`, never `0`; `colortex3` kept as the clean opaque copy
- [ ] `world-1/` and `world1/` complete, includes using `../lib/...`
- [ ] All files UTF-8 **without BOM**; release zip built with forward slashes
- [ ] NaN/Inf guards at inputs, after `pow`/`normalize`/dot divisions, and in `final`
- [ ] `/hdr status` reports `NativeHDRPack=true` in `AUTO` mode
- [ ] `F9` bundle: `nanPixelCount == 0`, `p50` near the paper-white anchor, `max` near (not pinned to) peak, healthy `wideGamutOutsideRec709Percent`
- [ ] `F8` fallback looks like a good SDR image, not a dim one
- [ ] `F10 PATTERN` bars: 203 matches the SDR-white strip, 1000 is distinguishable

---

*Written against TrueHDR 1.0.0 for Minecraft 26.3 (`truehdr-1.0.0.jar`, `config/truehdr.json`). The declaration filename `hdr1000.properties` and the `LINEAR_REC2020_100NITS` format token are intentionally stable identifiers kept for compatibility with existing packs and tools.*
