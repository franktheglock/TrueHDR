# TrueHDR

> **True 10-bit HDR10 output for Minecraft 26.3** — real `Rec.2020 + SMPTE ST.2084 PQ` at 1000 nits through a zero-copy DXGI swapchain (OpenGL/Iris) or native Vulkan. No fake bloom, no Reshade, no post-process "HDR filter".

---

## Short summary (≤ 200 characters)

```
True 10-bit HDR10 (Rec.2020 + ST.2084 PQ, 1000 nits) for Minecraft 26.3 — zero-copy DXGI swapchain, native Vulkan, isolated razor-sharp HUD. Not fake SDR bloom.
```

**Category:** Optimization / Visuals · **Environment:** Client only · **Loaders:** Fabric · **License:** MIT

**Tags:** `hdr` · `hdr10` · `rec2020` · `pq` · `colors` · `graphics` · `shaders` · `lighting` · `iris` · `sodium` · `visual` · `client`

---

## Supported versions

| Component | Requirement |
|---|---|
| **Minecraft** | 26.3 (`~26.3`) |
| **Mod loader** | Fabric Loader **≥ 0.19.0** (built against 0.20.1) |
| **Java** | **25** or newer |
| **Dependency** | Fabric API (`0.167.0+26.3` in the build) |
| **OS** | Windows 11 (10-bit / HDR10 desktop enabled) for HDR output — SDR fallback works anywhere |
| **GPU** | Any GPU with an HDR10-capable driver. OpenGL→DXGI path needs `WGL_NV_DX_interop2` (NVIDIA); the **native Vulkan** backend needs `VK_EXT_swapchain_colorspace` + `VK_EXT_hdr_metadata` |
| **Display** | Any HDR10 display. Set `/hdr peak <nits>` to your panel's measured peak — the default 1000 nits is a mastering target, not a hardware demand |
| **Optional** | Sodium, Iris Shaders (1.11.x), and the bundled **SolsticeHDR1000** reference pack |

**File:** `truehdr-1.0.0.jar` · **Config:** `config/truehdr.json` · **Diagnostics:** `hdr_captures/`

---

## What TrueHDR actually does

Minecraft renders in 8-bit SDR and clamps every pixel at `1.0`. Windows then squeezes that into an HDR desktop with a fake SDR-to-HDR mapping, and the result is everything people hate about "HDR gaming": milky blacks, flat whites, clipped highlights, and a desktop that gets brighter whenever the sun comes out.

TrueHDR replaces the *presentation path*, not the pixels. It:

1. Upgrades the world render target to **16-bit half-float (`GL_RGBA16F`)** so highlights are never clamped.
2. Keeps the scene in **linear ITU-R BT.2020**, where `1.0` means 100 nits and `10.0` means 1000 nits.
3. Encodes the final image with the exact **SMPTE ST.2084 (PQ) OETF** and presents it through a real **`R10G10B10A2_UNORM` HDR10 swapchain** tagged `DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020`, with **SMPTE ST.2086 + MaxCLL/MaxFALL** metadata.
4. Composites the 2D HUD in **isolated linear Rec.2020 light** at a comfortable, configurable nit level — menus stay crisp and readable instead of blowing out to white.

Everything is measured in **nits**, not vibes: a diffuse grass block sits near BT.2408's 203-nit reference white, a torch core climbs past 600 nits, and the sun disc is the only thing that reaches 1000.

### Not this

| ❌ What TrueHDR is **not** | Why |
|---|---|
| SDR bloom labeled "HDR" | TrueHDR never touches your tone curve from the outside; packs write real nits |
| Reshade / external post-processing | No injection, no overlay, no d3d9 wrapper. Pure Fabric + native swapchain |
| Windows "Auto HDR" | That's a per-game SDR remaster by the OS. TrueHDR outputs genuine HDR10 with real mastering metadata |
| A resource pack with a `gamma` tweak | The swapchain bit depth and color space physically change |
| A 10-bit SDR format (`R10G10B10A2` in sRGB) | TrueHDR negotiates **PQ + Rec.2020**, not 10-bit sRGB |

---

## Path A — OpenGL + Iris Shaders (default, ships today)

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
                     DXGI_HDR_METADATA_HDR10: MaxCLL / MaxFALL / MaxMastering 1000 nits
                                    │
                                 Your monitor
```

* `MainTarget` is transparently re-backed with `GL_RGBA16F` — RenderPearl's frontend metadata stays intact, so Sodium/Iris and vanilla code paths keep working.
* The bundled native bridge (`hdr_dxgi_bridge.dll`, extracted to a temp dir at runtime) creates a D3D11 device on the GPU driving your window's monitor. No driver install, no bundling of D3D redistributables.
* **Zero-copy**: the GL texture is shared as a D3D11 texture via `WGL_NV_DX_interop2`. The frame never round-trips through system memory.
* HDR10 metadata follows your config live: **MaxCLL = `peakNits`**, **MaxFALL = min(400, 0.4 × peakNits)**, **MaxMastering = `peakNits`** (rebroadcast whenever you run `/hdr peak`).
* Pairs natively with **SolsticeHDR1000** — a purpose-built linear Rec.2020 HDR1000 pack — and with any pack that declares native support (see the [Shaderpack Author's Guide](SHADERPACK_GUIDE.md)).

### Automatic color-managed SDR fallback

Press **`F8`**, or run on an SDR monitor, and TrueHDR does not simply "turn off". It switches to a color-managed presentation path:

* Scene nits → **Rec.2020 → Rec.709** primaries conversion,
* smooth shoulder roll-off from 0.80 of paper white (diffuse midtones stay 1:1),
* hue-preserving desaturation only in the surviving highlight excess,
* exact sRGB encode into FBO 0,
* HUD composited in sRGB at full sharpness.

Vanilla and SDR shaderpacks (no `hdr1000.properties`) are handled the other direction: sRGB → linear Rec.709 → linear Rec.2020, anchored at paper white, with an optional gentle highlight expansion (`sdrHighlightExpansion`, default `1.15`) so the image doesn't look dim next to a native HDR pack.

---

## Path B — Native Vulkan (future-proof for MC 26.3+)

The same pipeline, reimplemented with **no OpenGL and no C++ DLL at all**:

* Pure **Vulkan 1.2+** via the RenderPearl Vulkan backend.
* Negotiates `VK_FORMAT_A2B10G10R10_UNORM_PACK32` with **`VK_COLOR_SPACE_HDR10_ST2084_EXT`** through `VK_EXT_swapchain_colorspace`.
* Publishes **SMPTE ST.2086 + MaxCLL/MaxFALL** with `VK_EXT_hdr_metadata` (`vkSetHdrMetadataEXT`).
* Runs a **SPIR-V RenderPearl composite pipeline** that encodes calibrated Rec.2020 PQ with 10-bit TPDF dithering into an `RGB10A2_UNORM` image, blitted 1:1 into the HDR10 swapchain.
* Separates the 3D scene from the 2D HUD with the RenderPearl `CommandEncoder` — same isolated-UI behavior as the OpenGL path.
* **Automatic Windows SDR white-level matching:** reads `DISPLAYCONFIG_SDR_WHITE_LEVEL` (plus advanced color info) through **Java FFM into `user32.dll`** — `QueryDisplayConfig` / `DisplayConfigGetDeviceInfo`, polled once per second on a low-priority thread. Toggle with `/hdr matchwindows true|false`; controlled by `matchWindowsSdrWhite` in the config (default `true`). This keeps Minecraft's "white" identical to the Windows desktop's white instead of double-brightening your UI.
* If the monitor reports no usable SDR white level (< 80 nits) it falls back to `paperWhiteNits`.

---

## Isolated 2D UI / HUD rendering

This is the part people notice first.

While the world renders at full 1000-nit HDR1000, the HUD, chat, hotbar, inventory and menus are drawn to a **separate transparent target**, then composited in **linear Rec.2020** at `uiNits` (default **220 nits**):

* No blown-out white menus, no clipped chat text, no hotbar glow bleeding into the scene.
* HUD stays **razor sharp** — alpha is preserved and un-premultiplied per pixel, so text edges never smear.
* Pause menus get a **linear-light HDR background blur** (18% center tap + 12 hexagonal taps) instead of a flat grey dim.
* `/hdr ui <80–600>` tunes it to your room; UI brightness is independent from scene paper white.

---

## Performance

Measured in-house with TrueHDR's built-in frame-time bench (`-Dtruehdr.perfBench=true`), **2560 × 1440, RTX 4070, same demo scene**:

| Configuration | Avg FPS |
|---|---|
| Vanilla OpenGL, TrueHDR **off** (stock) | ~859 |
| Vanilla OpenGL **+ TrueHDR** | **~985** |
| **SolsticeHDR1000 + TrueHDR** (full effect stack) | **~249** |
| **Native Vulkan + TrueHDR** | **~919** |

The point of rows 2 and 4 is the *delta*: the HDR presentation path costs effectively nothing on top of stock rendering. Every millisecond in row 3 belongs to the shaderpack's shadow map, volumetrics and SSR — not to TrueHDR.

---

## Controls & commands

### Keybinds (rebindable: *Options → Controls → TrueHDR (Rec.2020)*)

| Key | Action |
|---|---|
| **`F8`** | Toggle HDR1000 output on/off. Saves `enabled` to `config/truehdr.json`. Off = color-managed SDR Rec.709 reference (a true A/B, not "disable the mod") |
| **`F9`** | Capture a full **HDR1000 diagnostic bundle** to `hdr_captures/` (PQ16 PNG + SDR preview + heatmap + gamut map + JSON stats) |
| **`F10`** | Cycle the live debug view: `OFF → HEATMAP → GAMUT → SPLIT → PATTERN` |

### Commands

| Command | Effect |
|---|---|
| `/hdr status` | Full status line: bridge state, GPU/display, bit depth, DXGI color space, min/max nits, swapchain format, PQ + metadata state, active pack, and live peak/paper-white/UI values |
| `/hdr toggle` | Same as `F8` |
| `/hdr capture` | Same as `F9` |
| `/hdr peak <nits>` | Peak luminance, **range 250–4000** (default `1000`). Re-broadcasts MaxCLL/MaxFALL/mastering metadata immediately |
| `/hdr paper <nits>` | Scene paper white (BT.2408 diffuse reference), **range 80–600** (default `203`). Vulkan only: also cancels Windows SDR-white matching |
| `/hdr ui <nits>` | Isolated HUD/menu brightness, **range 80–600** (default `220`). Vulkan only: also cancels Windows SDR-white matching |
| `/hdr matchwindows <true\|false>` | Vulkan: anchor scene + UI white to the Windows SDR white level instead of `paperWhiteNits`/`uiNits` (default `true`) |
| `/hdr mode <auto\|hdr1000_native\|sdr_calibrated>` | `AUTO` = detect native HDR packs via `shaders/hdr1000.properties` (default). `HDR1000_NATIVE` = always treat the scene as linear Rec.2020 (for packs that omit the properties file). `SDR_CALIBRATED` = always treat the scene as sRGB SDR |
| `/hdr debug <off\|heatmap\|gamut\|split\|pattern>` | Same cycle as `F10`, directly addressable |

### Debug views

| View | What you see |
|---|---|
| `HEATMAP` | False-color luminance map: black → navy → blue → teal → green at 203 nits → amber → red → white at 1000+ nits |
| `GAMUT` | Grey = inside Rec.709. Magenta = pixels that are genuinely **outside Rec.709** in the wide Rec.2020 gamut. The honest test for "is this real wide-gamut HDR?" |
| `SPLIT` | Left half: SDR-managed Rec.709 at paper white. Right half: HDR1000 Rec.2020. A fixed bright divider marks the seam |
| `PATTERN` | Scene-independent calibration chart in **absolute nits**: Rec.709 vs Rec.2020 primary/secondary strips, a live SDR-white strip at your `paperWhiteNits`, and labelled bars at **0 / 80 / 203 / 480 / 600 / 800 / 1000 nits** (absolute, so it still reads correctly if you configure a lower peak) |

Captured bundles land in the game directory under `hdr_captures/` as `hdr_<yyyyMMdd_HHmmss>_*` (OpenGL) or `hdr_vk_<yyyyMMdd_HHmmss>_*` (Vulkan), containing `_sdr_preview.png`, `_heatmap.png`, `_gamut.png`, `_hdr10_pq16.png` and `_stats.json`.

---

## Configuration (`config/truehdr.json`)

Created on first launch. All fields are validated/clamped on load and on save. If you're upgrading from the pre-rename build, `truehdr1000.json` is migrated to `truehdr.json` automatically.

| Field | Default | Range | Meaning |
|---|---|---|---|
| `enabled` | `true` | — | HDR1000 output on/off (`F8`) |
| `peakNits` | `1000.0` | 250–4000 | Mastered peak. Also published as MaxCLL / MaxMastering |
| `paperWhiteNits` | `203.0` | 80–600 | BT.2408 diffuse reference white — the anchor for a "correct" exposure |
| `uiNits` | `220.0` | 80–600 | Isolated HUD/menu luminance |
| `matchWindowsSdrWhite` | `true` | — | Vulkan: follow the Windows `DISPLAYCONFIG_SDR_WHITE_LEVEL` instead of the two values above |
| `sdrHighlightExpansion` | `1.15` | 1.0–2.0 | Gentle highlight headroom applied **only** to vanilla / SDR packs |
| `ditherStrength` | `1.0` | 0.0–2.0 | Per-channel TPDF 10-bit dither strength (0 disables) |
| `mode` | `AUTO` | `AUTO` / `HDR1000_NATIVE` / `SDR_CALIBRATED` | How the scene buffer is interpreted |
| `debugView` | `OFF` | `OFF` / `HEATMAP` / `GAMUT` / `SPLIT` / `PATTERN` | Persisted debug view (`F10`) |

---

## Installation

1. **Install Fabric** for Minecraft **26.3** — Fabric Loader **0.19.0+** and **Java 25**.
2. Drop **Fabric API** and **`truehdr-1.0.0.jar`** into `.minecraft/mods`.
3. **Turn on HDR in Windows:** *Settings → System → Display → Use HDR = On*, and enable **HDR10 / 10-bit** for your monitor.
4. Launch the game. `F8` toggles output; `/hdr status` should show `PQ_Rec2020=ACTIVE | HDR10_Meta=SET`.
5. **Recommended:** add **Sodium** + **Iris Shaders**, then install the bundled **SolsticeHDR1000** pack (or any native HDR1000 pack) and select it in *Video Settings → Shader Packs*.
6. **Tune to your panel:** `/hdr peak 1000` (or your monitor's real peak), then `/hdr paper 203` and `/hdr ui 220` to taste. On Vulkan, leave `matchWindowsSdrWhite` on unless you want manual control.
7. **Verify:** press `F9`, then open `hdr_captures/*_stats.json` — a healthy frame has `nanPixelCount: 0`, a `p50` in the ~60–120 nit range for daylight scenes, and `max` approaching your configured peak.

> **Non-NVIDIA GPU on the OpenGL backend?** The GL→D3D11 interop needs `WGL_NV_DX_interop2`. If your driver doesn't expose it, TrueHDR falls back to the color-managed SDR path — use the native Vulkan backend for real HDR10 output instead.

---

## Demo video & gallery

**▶ Demo video (4K HDR10):** `[TODO: demo-video-url]`

> Replace the placeholders below with the final asset links before publishing.

| Shot | Preview | HDR10 master |
|---|---|---|
| Sunset pavilion (bloom + wide-gamut sky) | `[TODO: gallery/sunset_sdr.png]` | `[TODO: hdr_captures/hdr_sunset_*_hdr10_pq16.png]` |
| Daytime terrace (SSR + colored shadows) | `[TODO: gallery/day_sdr.png]` | `[TODO: hdr_captures/hdr_day_*_hdr10_pq16.png]` |
| Night (moonlight toe, lantern cores) | `[TODO: gallery/night_sdr.png]` | `[TODO: hdr_captures/hdr_night_*_hdr10_pq16.png]` |
| Cave, single torch (deep-shadow contrast) | `[TODO: gallery/cave_torch_sdr.png]` | `[TODO: hdr_captures/hdr_cave_torch_*_hdr10_pq16.png]` |
| Cave, redstone only (wide-gamut emissive) | `[TODO: gallery/cave_redstone_sdr.png]` | `[TODO: hdr_captures/hdr_cave_redstone_*_hdr10_pq16.png]` |
| Nether lava sea (1000-nit core) | `[TODO: gallery/nether_sdr.png]` | `[TODO: hdr_captures/hdr_nether_*_hdr10_pq16.png]` |
| The End (end rods, eclipse, purple void) | `[TODO: gallery/the_end_sdr.png]` | `[TODO: hdr_captures/hdr_the_end_*_hdr10_pq16.png]` |

> The `_hdr10_pq16.png` files are genuine **16-bit PNGs with a `cICP` chunk of `[9, 16, 0, 1]`** (BT.2020 primaries, ST.2084 transfer, RGB, full range). They look almost black in a non-HDR viewer — that is correct. Open them in Windows Photos / an HDR-aware browser on an HDR display, or use `_sdr_preview.png` for SDR contexts.

---

## FAQ & troubleshooting

**Do I need an HDR monitor?**
For HDR output, yes (Windows HDR switched on). Without it, TrueHDR still runs and gives you a properly color-managed SDR presentation — you just don't get the 1000-nit headroom.

**Is this a shaderpack?**
No. TrueHDR is the *display and color pipeline* — 16-bit targets, PQ encoding, HDR10 swapchain, isolated HUD. Shaderpacks decide what nits go into it. Vanilla + TrueHDR already works; a native pack like SolsticeHDR1000 is what makes it look authored instead of converted.

**Why does everything look dim / washed out?**
Check three things: (1) Windows HDR is actually on for *that* monitor, (2) `/hdr status` shows `PQ_Rec2020=ACTIVE`, (3) `paperWhiteNits` matches your room (~203 in a bright room, lower in a dark one). If you're on the SDR fallback, press `F8`.

**My HUD is too bright / too dim.**
`/hdr ui 180` (or anywhere in 80–600). The HUD is intentionally independent from scene paper white.

**Highlights look clipped at 400 nits on my 400-nit laptop panel.**
Set the truth: `/hdr peak 400`. Metadata and the pack shoulder then target your real hardware instead of pretending.

**The HDR capture PNG looks black in my image viewer.**
It's PQ-encoded, 16-bit, Rec.2020. Use `_sdr_preview.png` for SDR viewing, or open the PQ file on an HDR display. `_stats.json` is the machine-readable truth either way.

**GAMUT view is almost all grey.**
Expected in most scenes. Magenta only appears on genuinely out-of-Rec.709 pixels — deep lava cores, redstone, soul fire, saturated sky gradients. If it's *never* magenta, your pack is still working in Rec.709.

**Performance dropped when I enabled TrueHDR.**
Vanilla + TrueHDR should be at parity with stock. If you see a large regression, check that you're not running both backends' leftovers (old `truehdr1000-1.0.0.jar` next to `truehdr-1.0.0.jar` — remove the old one), and confirm the bridge initialized (`/hdr status`), because a failing init retries every 120 frames.

**Nothing happens when I plug in / enable HDR at runtime.**
The bridge detects it and retries automatically; give it a couple of seconds (or toggle `F8` twice). Moving the window to a different monitor also retargets the swapchain.

**Linux / macOS / Steam Deck?**
The OpenGL→DXGI bridge is Windows-only by construction (DXGI + DirectComposition). The Vulkan path uses `VK_EXT_swapchain_colorspace` HDR10 color spaces, which is where non-Windows support would land. Everywhere else you get the SDR fallback.

**Does it work in multiplayer / is it bannable?**
It is client-only and sends nothing: no packets, no gameplay changes, no world modification. It only changes how frames are presented.

**Does it conflict with Sodium / Iris / other visual mods?**
Sodium and Iris are explicitly supported (Iris is detected live every frame so pack switches and toggles take effect immediately). Mods that replace the swapchain or force a display mode may conflict; if you see a black screen, disable those first.

**Where are my settings and captures?**
`config/truehdr.json` and `hdr_captures/` inside your instance's `.minecraft` directory. Set `-Dtruehdr.captureDir=<path>` to redirect captures.

---

## Technical notes

* **Dithering:** per-channel triangular-PDF (TPDF) dither of `1/1023` with independent PCG-style hashes, applied in PQ space right before present. This is what kills 10-bit banding in dark caves and smooth sky gradients.
* **PQ:** exact SMPTE ST.2084 OETF constants (`m1=0.1593017578125`, `m2=78.84375`, `c1=0.8359375`, `c2=18.8515625`, `c3=18.6875`), evaluated on nits/10000.
* **Safety:** NaN/Inf guards before every encode; hue-preserving peak ceiling; bridge teardown/retry is fully state-restoring so a failed init can never leave the GL state dirty.
* **Native DLL:** `natives/windows/x64/hdr_dxgi_bridge.dll` is bundled and extracted to a temp folder at runtime (`System.load`). Nothing is written to system directories. The Vulkan backend needs **no DLL at all**.
* **Client-only**, no mixins into server or networking code, MIT licensed.

---

## Credits

Pipeline, native bridge, Vulkan backend and the SolsticeHDR1000 reference pack by the TrueHDR project. Built on Fabric, Sodium and Iris Shaders. Color science follows ITU-R BT.2100 / BT.2020 / BT.2408 and SMPTE ST.2084 / ST.2086.

**Changelog — 1.0.0**
Initial release: OpenGL + Iris HDR10 path, native Vulkan path, isolated HUD compositing, TPDF 10-bit dithering, PQ16 + heatmap + gamut + stats diagnostics, Windows SDR white-level matching, color-managed SDR fallback, SolsticeHDR1000 reference pack.
