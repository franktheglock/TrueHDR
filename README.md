# TrueHDR & SolsticeHDR1000 for Minecraft 26.3

True native **HDR10 (ITU-R BT.2020 + SMPTE ST.2084 PQ, 1000 nits)** rendering pipeline and bespoke cinema-grade HDR shaderpack for **Minecraft 26.3 (Fabric + Sodium + Iris)**.

## Architecture

1. **Native Windows HDR10 DXGI Bridge ([native/hdr_dxgi_bridge.cpp](file:///C:/Users/claym/.t3/projects/hdr-minecraft/native/hdr_dxgi_bridge.cpp))**
   - Creates a D3D11 device on the GPU driving the window's monitor + a DirectComposition flip-model `DXGI_FORMAT_R10G10B10A2_UNORM` swapchain (`DXGI_SWAP_EFFECT_FLIP_DISCARD`).
   - Configures `DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020` and `DXGI_HDR_METADATA_HDR10` (BT.2020 primaries, D65 white point, 0.005–1000 nits mastering metadata).
   - Zero-copy GPU texture sharing from OpenGL to D3D11 via `WGL_NV_DX_interop2`.

2. **TrueHDR Fabric Mod ([mod/](file:///C:/Users/claym/.t3/projects/hdr-minecraft/mod))**
   - Upgrades Minecraft 26.3's `MainTarget` GPU backing texture to `GL_RGBA16F` (16-bit half-float) while preserving RenderPearl frontend metadata compatibility.
   - Isolates the 3D linear Rec.2020 HDR scene from 2D HUD/Menu rendering (`TextureTarget("TrueHDR_GUI")`), compositing UI cleanly in linear Rec.2020 light at a comfortable configurable nit level (default `220 nits`) with linear-light HDR menu background blur.
   - Encodes linear Rec.2020 nits directly via the exact SMPTE ST.2084 PQ OETF with triangular-PDF Interleaved Gradient Noise 10-bit dithering.
   - Auto-detects HDR1000-native Iris shaderpacks (`shaders/hdr1000.properties`) and cleanly color-manages vanilla / SDR shaderpacks from sRGB into Rec.2020.

3. **SolsticeHDR1000 Shaderpack ([shaderpack/SolsticeHDR1000/](file:///C:/Users/claym/.t3/projects/hdr-minecraft/shaderpack/SolsticeHDR1000))**
   - Native linear **ITU-R BT.2020** working space across all `RGBA16F` buffers (`colortex0..5`).
   - Cinema-grade C¹ continuous HDR1000 filmic tone mapper anchored to ITU-R BT.2408 (`203 nits` diffuse reference white) with deep dark-room shadows and natural specular/emissive headroom up to `1000 nits` — avoiding "phone photo HDR" shadow lifting, local haloing, or garish global oversaturation.
   - Physically-inspired Rayleigh + Mie sky in Rec.2020, self-shadowed volumetric clouds, animated multi-octave water with Beer-Lambert Rec.2020 absorption, underwater caustics, Screen-Space Reflections, GGX sun glints, 12-tap Vogel-disk PCF colored shadows, SSAO, volumetric sunbeams, high-threshold optical lens bloom, and dedicated Nether & End atmospheres.

## In-Game Controls & Commands

- **`F8`** — Live A/B toggle between True HDR1000 (Rec.2020 PQ) and standard SDR OpenGL output
- **`F9`** — Capture an HDR1000 Diagnostic Bundle (`*_hdr10_pq16.png` 16-bit BT.2020 PQ PNG with `cICP` metadata, `*_sdr_preview.png`, `*_heatmap.png`, `*_gamut.png`, `*_stats.json`)
- **`F10`** — Cycle live HDR debug view (`OFF` → `HEATMAP` → `GAMUT` [highlights true Rec.2020 pixels outside Rec.709] → `SPLIT` [left SDR 203-nit Rec.709 vs right HDR1000 Rec.2020])
- **`/hdr status | toggle | capture | peak <nits> | paper <nits> | ui <nits> | mode <auto|hdr1000_native|sdr_calibrated> | debug <off|heatmap|gamut|split>`**

## Building & Deploying

- Native DLL: `native\build.bat`
- Fabric Mod & Shaderpack deploy: `powershell -ExecutionPolicy Bypass -File tools\deploy.ps1`
- Automated Day/Sunset/Night PrismLauncher verification sweep: `powershell -ExecutionPolicy Bypass -File tools\run_render_check.ps1 -ShowcaseSweep`
