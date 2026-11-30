<p align="center">
  <img src="assets/icon.png" alt="TrueHDR Icon" width="128" />
</p>

# TrueHDR

> **True 10-bit HDR10 output for Minecraft 26.3** — real `Rec.2020 + SMPTE ST.2084 PQ` at 1000 nits through a zero-copy DXGI swapchain (OpenGL/Iris) or native Vulkan, paired with the bespoke **SolsticeHDR1000** shaderpack. No fake bloom, no Reshade, no post-process "HDR filter".

**Loaders:** Fabric · **Minecraft:** 26.3 · **Java:** 25+ · **Environment:** Client-only · **License:** MIT

---

## Gallery (SDR vs. HDR1000 Live Split)

| Lakeside Sanctuary (Day) | Golden-Hour Harbour (Sunset) |
|---|---|
| ![Lakeside Sanctuary](docs/media/1_lakeside_sanctuary_2_mid_wipe.png) | ![Golden-Hour Harbour](docs/media/2_golden_hour_harbour_2_mid_wipe.png) |

| Lantern Courtyard (Night) | Lava Falls Cavern |
|---|---|
| ![Lantern Courtyard](docs/media/3_lantern_courtyard_2_mid_wipe.png) | ![Lava Falls Cavern](docs/media/4_lava_falls_cavern_2_mid_wipe.png) |

| Nether Bastion |
|---|
| ![Nether Bastion](docs/media/5_nether_bastion_2_mid_wipe.png) |

> **Demo Video (1080p60 HEVC Main 10 HDR10 PQ & SDR Preview):** Upload `truehdr_demo_hdr10.mp4` to YouTube (for native browser HDR10 playback) and/or attach it to a GitHub Release, then link it here.

---

## What TrueHDR Actually Does

Minecraft renders in 8-bit SDR and clamps every pixel at `1.0`. Windows then squeezes that into an HDR desktop with a fake SDR-to-HDR mapping, producing everything people hate about "HDR gaming": milky blacks, flat whites, clipped highlights, and a desktop that shifts brightness whenever the sun comes out.

TrueHDR replaces the *presentation path*, not the pixels:

1. Upgrades the world render target to **16-bit half-float (`GL_RGBA16F`)** so highlights are never clamped.
2. Keeps the scene in **linear ITU-R BT.2020**, where `1.0` = 100 nits and `10.0` = 1000 nits.
3. Encodes the final image with the exact **SMPTE ST.2084 (PQ) OETF** + per-channel 10-bit TPDF dithering and presents it through a real **`R10G10B10A2_UNORM` HDR10 swapchain** tagged `DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020`, with **SMPTE ST.2086 + MaxCLL/MaxFALL** metadata.
4. Composites the 2D HUD in **isolated linear Rec.2020 light** at a comfortable, configurable nit level (`uiNits`, default `220 nits`) so menus and text stay razor-sharp instead of blowing out to white.

Everything is measured in **nits**: diffuse daylight sits near BT.2408's `203-nit` reference white, torch and lava cores climb past `600–850 nits`, and specular/sun highlights reach `1000 nits`.

| What TrueHDR is **not** | Why |
|---|---|
| SDR bloom labeled "HDR" | TrueHDR never fakes a tone curve from the outside; packs write real nits |
| Reshade / external post-processing | No injection, no overlay, no wrapper. Pure Fabric + native swapchain |
| Windows "Auto HDR" | Outputs genuine HDR10 with real ST.2086 / MaxCLL / MaxFALL mastering metadata |
| A 10-bit SDR format (`R10G10B10A2` in sRGB) | Negotiates **PQ + Rec.2020**, not 10-bit sRGB |

---

## Supported Versions & Requirements

| Component | Requirement |
|---|---|
| **Minecraft** | 26.3 (`~26.3`) |
| **Mod loader** | Fabric Loader **≥ 0.19.0** (built against 0.20.1) |
| **Java** | **25** or newer |
| **Dependency** | Fabric API (`0.167.0+26.3`) |
| **OS** | Windows 11 with HDR enabled for HDR10 output (color-managed SDR fallback works anywhere) |
| **GPU** | OpenGL→DXGI path requires `WGL_NV_DX_interop2` (NVIDIA); **Native Vulkan** path requires `VK_EXT_swapchain_colorspace` + `VK_EXT_hdr_metadata` |
| **Display** | Any HDR10 display — set `/hdr peak <nits>` to your panel's measured peak (default `1000`) |
| **Optional** | Sodium, Iris Shaders (1.11.x), and the bundled **SolsticeHDR1000** shaderpack |

---

## Rendering Architecture

### Path A — OpenGL + Iris Shaders (Zero-Copy DXGI Bridge)

```
Iris composite ──► MainTarget (GL_RGBA16F, linear Rec.2020)
                     │
                     ├─ 3D world captured before any GUI draw
                     └─ 2D HUD / menus → isolated RGBA8 TextureTarget
                                    │
                     TrueHDR composite shader
                     (PQ OETF + TPDF 10-bit dither + UI in nits)
                                    │
                     GL texture ── zero copy ──► D3D11 texture
                            (WGL_NV_DX_interop2)
                                    │
                     DirectComposition flip-model swapchain
                     R10G10B10A2_UNORM · DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020
                     DXGI_HDR_METADATA_HDR10: MaxCLL / MaxFALL / MaxMastering
                                    │
                                 Monitor
```

* `MainTarget` is transparently re-backed with `GL_RGBA16F` while preserving RenderPearl's frontend metadata so Sodium, Iris, and vanilla paths keep working.
* Bundled native bridge (`hdr_dxgi_bridge.dll`, built from [native/hdr_dxgi_bridge.cpp](native/hdr_dxgi_bridge.cpp)) shares the GL texture directly with D3D11 via `WGL_NV_DX_interop2` — zero CPU readback.
* HDR10 metadata tracks your config live: `MaxCLL = peakNits`, `MaxFALL = min(400, 0.4 × peakNits)`, `MaxMastering = peakNits`.
* Pressing **`F8`** (or running on an SDR display) switches to a **color-managed SDR Rec.709 fallback** (Rec.2020→709 conversion, smooth shoulder roll-off from `0.80 × paperWhite`, hue-preserving highlight desaturation, exact sRGB encode).

### Path B — Native Vulkan (Zero C++ DLL)

* Pure **Vulkan 1.2+** via RenderPearl's Vulkan backend — no OpenGL, no native DLL.
* Negotiates `VK_FORMAT_A2B10G10R10_UNORM_PACK32` + `VK_COLOR_SPACE_HDR10_ST2084_EXT` (`VK_EXT_swapchain_colorspace`) and publishes mastering metadata via `VK_EXT_hdr_metadata`.
* Runs a SPIR-V RenderPearl composite pipeline with 10-bit TPDF dithering and isolated HUD compositing.
* **Automatic Windows SDR white-level matching:** reads `DISPLAYCONFIG_SDR_WHITE_LEVEL` via Java 25 FFM (`user32.dll`) so Minecraft's reference white matches the Windows HDR desktop automatically (`/hdr matchwindows true|false`).

### Bundled Shaderpack — `SolsticeHDR1000`

Located in [shaderpack/SolsticeHDR1000/](shaderpack/SolsticeHDR1000/):
* Full linear **ITU-R BT.2020** `RGBA16F` pipeline anchored to `203-nit` paper white with natural specular/emissive headroom up to `1000 nits`.
* Physically-inspired Rayleigh + Mie sky, self-shadowed volumetric clouds, 12-tap Vogel-disk PCF colored shadows, SSAO, high-threshold optical lens bloom, and dedicated Nether & End atmospheres.
* **Volumetric godrays** (20-step 3D shadow-map raymarch + 22-step sun-corona crepuscular shafts, stained-glass colored beams, moonlight rays, and underwater shafts).
* **PBR metals, ores & glass:** energy-conserving metallic shading on iron/copper/gold/diamond/emerald/netherite blocks, per-pixel metallic ore veins in matte rock, and translucent refractive/SSR clear & stained glass.
* **Water & waterfalls:** Beer-Lambert Rec.2020 absorption, underwater caustics, SSR, GGX sun glints, vertical waterfall normals/streaks, and standing-water splash ripples + whitewater foam collars where waterfalls plunge into pools.
* **Handheld light & HDR fire:** glowing held emissive items with real-time dynamic cave lighting and HDR first-person on-fire flames.

---

## Performance

Measured with TrueHDR's built-in frame-time benchmark (`-Dtruehdr.perfBench=true`) at **2560 × 1440, RTX 4070**:

| Configuration | Avg FPS |
|---|---|
| Vanilla OpenGL, TrueHDR **off** (stock) | ~859 |
| Vanilla OpenGL **+ TrueHDR** | **~985** |
| **SolsticeHDR1000 + TrueHDR** (full shader stack incl. godrays) | **~226** |
| **Native Vulkan + TrueHDR** | **~919** |

---

## Controls, Commands & Config

### Keybinds (*Options → Controls → TrueHDR (Rec.2020)*)

| Key | Action |
|---|---|
| **`F8`** | Live A/B toggle between True HDR1000 (Rec.2020 PQ) and color-managed SDR Rec.709 |
| **`F9`** | Capture an HDR1000 diagnostic bundle (`hdr_captures/`: `_hdr10_pq16.png`, `_sdr_preview.png`, `_heatmap.png`, `_gamut.png`, `_stats.json`) |
| **`F10`** | Cycle live debug view: `OFF → HEATMAP → GAMUT → SPLIT → PATTERN` |

### Commands

| Command | Effect |
|---|---|
| `/hdr status` | Display bridge state, GPU/monitor capabilities, swapchain format, PQ/metadata state, active pack, and nit targets |
| `/hdr toggle` | Same as `F8` |
| `/hdr capture` | Same as `F9` |
| `/hdr peak <250–4000>` | Peak luminance in nits (default `1000`); rebroadcasts HDR10 metadata immediately |
| `/hdr paper <80–600>` | Scene paper white (BT.2408 diffuse reference, default `203`) |
| `/hdr ui <80–600>` | Isolated HUD/menu luminance (default `220`) |
| `/hdr matchwindows <true\|false>` | Vulkan: match Windows `DISPLAYCONFIG_SDR_WHITE_LEVEL` (default `true`) |
| `/hdr mode <auto\|hdr1000_native\|sdr_calibrated>` | Scene buffer interpretation (`AUTO` detects `shaders/hdr1000.properties`) |
| `/hdr debug <off\|heatmap\|gamut\|split\|pattern>` | Directly select a debug view |

### Configuration (`config/truehdr.json`)

Auto-created on first launch (automatically migrates legacy `truehdr1000.json`): `enabled`, `peakNits`, `paperWhiteNits`, `uiNits`, `matchWindowsSdrWhite`, `sdrHighlightExpansion`, `ditherStrength`, `mode`, `debugView`.

---

## Authoring Native HDR1000 Shaderpacks

Any Iris shaderpack can opt into TrueHDR's linear Rec.2020 pipeline in two steps:

1. **Declare the handshake** by adding `shaders/hdr1000.properties` to your shaderpack:
   ```properties
   hdr.format=LINEAR_REC2020_100NITS
   ```
2. **Output unclamped linear Rec.2020 in 100-nit units from `final.fsh`** into an `RGBA16F` color buffer (`1.0` = 100 nits, `2.03` = 203-nit BT.2408 paper white, `10.0` = 1000 nits). Do **not** apply sRGB gamma, PQ encoding, or `[0, 1]` clamping in `final.fsh` — TrueHDR handles PQ OETF encoding, 10-bit TPDF dithering, HUD isolation, and SDR fallback automatically.

For the full specification — exact sRGB↔Rec.2020 matrices, C¹ HDR1000 tone-mapping curve, `RGBA16F` buffer declarations, `DRAWBUFFERS:412` translucent water pattern, dimension folder rules (`world-1/`, `world1/`), and `F9`/`F10` verification workflows — see the complete **[Shaderpack Author's Guide](docs/SHADERPACK_GUIDE.md)**.

---

## Installation

1. Install **Fabric Loader 0.19.0+** for **Minecraft 26.3** on **Java 25+**.
2. Place **Fabric API** and `truehdr-1.0.0.jar` in `.minecraft/mods/`.
3. Enable **Windows 11 HDR** (*Settings → System → Display → Use HDR = On*).
4. *(Recommended)* Install **Sodium** + **Iris Shaders** and select **SolsticeHDR1000** in *Video Settings → Shader Packs*.
5. Verify with `/hdr status` (`PQ_Rec2020=ACTIVE | HDR10_Meta=SET`) and `F9` (`nanPixelCount: 0`).

---

## Building & Deploying from Source

```powershell
# 1. (Optional) Rebuild native Windows DXGI bridge DLL (requires MSVC Build Tools)
native\build.bat

# 2. Build Fabric mod jar & deploy mod + SolsticeHDR1000 shaderpack to PrismLauncher
powershell -ExecutionPolicy Bypass -File tools\deploy.ps1 -AlsoVulkan

# 3. Automated Day / Sunset / Night HDR10 render verification sweep
powershell -ExecutionPolicy Bypass -File tools\run_render_check.ps1 -ShowcaseSweep
```

---

## Documentation

* **[docs/SHADERPACK_GUIDE.md](docs/SHADERPACK_GUIDE.md)** — Complete guide to authoring native HDR1000 Iris shaderpacks for TrueHDR
