package com.truehdr.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.truehdr.config.HdrConfig;
import com.truehdr.nativebridge.HdrDxgiNative;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * Orchestrates the full TrueHDR pipeline:
 *  1. MainTarget runs in GL_RGBA16F (via MixinMainTarget + MixinRenderTarget + MixinGlDevice).
 *  2. Captures pure 3D world linear Rec.2020 HDR frame before GUI draws.
 *  3. Redirects 2D HUD / Menu GUI onto an isolated RGBA8 transparent target.
 *  4. Composites Scene HDR + linear-Rec.2020 UI + optional linear HDR pause blur:
 *     - When HDR10 bridge is active: encodes SMPTE ST.2084 PQ (Rec.2020) with per-channel
 *       TPDF 10-bit dithering and presents via native DXGI R10G10B10A2_UNORM HDR10 swapchain.
 *     - When HDR is toggled off (F8) or display is SDR while a native HDR1000 pack is active:
 *       renders a color-managed Rec.2020 -> Rec.709 filmic sRGB fallback directly into FBO 0.
 */
public final class HdrPipeline {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");
    private static final HdrPipeline INSTANCE = new HdrPipeline();
    public static volatile boolean allocatingMainColor = false;

    private static final Vector4f CLEAR_TRANSPARENT = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    private static final int REINIT_RETRY_INTERVAL_FRAMES = 120;
    private static final int DISPLAY_POLL_INTERVAL_FRAMES = 60;

    private long nativeCtx = 0L;
    private long currentWindowHandle = 0L;
    private long currentHwnd = 0L;
    private int swapWidth = 0;
    private int swapHeight = 0;
    private boolean vsyncEnabled = true;
    private boolean bridgeVisualVisible = false;
    private long nextInitAttemptFrame = 0L;
    private boolean loggedNonFloatMainTarget = false;

    // Isolated Scene HDR (RGBA16F) and GUI (RGBA8 + D32F) targets
    private int sceneHdrTex = 0;
    private int sceneWidth = 0;
    private int sceneHeight = 0;
    private RenderTarget guiTarget = null;

    // Composite shader + FBO + VAO
    private int compositeProgram = 0;
    private int compositeFbo = 0;
    private int emptyVao = 0;

    // Uniform locations
    private int uFlipYLoc = -1;
    private int uOutputSdrLoc = -1;
    private int uSceneTexLoc = -1;
    private int uGuiTexLoc = -1;
    private int uFireTexLoc = -1;
    private int uHasFireLoc = -1;
    private int uHasWorldSceneLoc = -1;
    private int uHasGuiLoc = -1;
    private int uSceneIsLinearRec2020Loc = -1;
    private int uMenuBlurredLoc = -1;
    private int uPeakNitsLoc = -1;
    private int uPaperWhiteNitsLoc = -1;
    private int uUiNitsLoc = -1;
    private int uSdrExpansionLoc = -1;
    private int uDitherStrengthLoc = -1;
    private int uDebugViewLoc = -1;
    private int uTexelSizeLoc = -1;
    private int uFrameIndexLoc = -1;

    // Per-frame flags
    private boolean hasWorldScene = false;
    private boolean guiDrawnThisFrame = false;
    private boolean menuBlurredThisFrame = false;
    private boolean presentedHdrThisFrame = false;
    private long frameIndex = 0;

    // On-demand HDR diagnostic capture
    private volatile boolean captureRequested = false;
    private volatile String captureTag = "";
    private volatile String lastCapturePath = null;

    // Optional frame-time benchmark accumulator (only active when -Dtruehdr.perfBench=true)
    private boolean benchRecording = false;
    private long benchLastNs = 0L;
    private final double[] benchSamplesMs = new double[4096];
    private int benchCount = 0;

    public void startBench() {
        benchCount = 0;
        benchLastNs = 0L;
        benchRecording = true;
    }

    public String stopBenchAndFormat(String label) {
        benchRecording = false;
        if (benchCount <= 0) return label + ": 0 frames";
        double[] copy = java.util.Arrays.copyOf(benchSamplesMs, benchCount);
        java.util.Arrays.sort(copy);
        double sum = 0.0;
        for (double v : copy) sum += v;
        double avgMs = sum / benchCount;
        double p50Ms = copy[benchCount / 2];
        double p99Ms = copy[Math.min(benchCount - 1, (int) (benchCount * 0.99))];
        double fps = 1000.0 / Math.max(avgMs, 0.001);
        double p1LowFps = 1000.0 / Math.max(p99Ms, 0.001);
        int bw = VulkanHdrPipeline.get().isVulkanActive() ? VulkanHdrPipeline.get().getSceneWidth() : sceneWidth;
        int bh = VulkanHdrPipeline.get().isVulkanActive() ? VulkanHdrPipeline.get().getSceneHeight() : sceneHeight;
        return String.format(java.util.Locale.US,
                "BENCH[%s] frames=%d avg=%.2fms (%.1f FPS) median=%.2fms 1%%low=%.2fms (%.1f FPS) res=%dx%d",
                label, benchCount, avgMs, fps, p50Ms, p99Ms, p1LowFps, bw, bh);
    }

    private HdrPipeline() {}

    public static HdrPipeline get() {
        return INSTANCE;
    }

    public boolean isBridgeReady() {
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            return VulkanHdrPipeline.get().isHdr10SwapchainActive();
        }
        return nativeCtx != 0L && HdrDxgiNative.nativeIsHdrActive(nativeCtx);
    }

    public void setLastCapturePath(String path) {
        this.lastCapturePath = path;
    }

    public boolean isHdrEffectivelyActive() {
        return HdrConfig.get().enabled && isBridgeReady();
    }

    private boolean isSdrManagedFallbackNeeded() {
        HdrConfig cfg = HdrConfig.get();
        return switch (cfg.mode) {
            case HDR1000_NATIVE -> true;
            case SDR_CALIBRATED -> false;
            case AUTO -> IrisCompat.isNativeHdr1000PackActive();
        };
    }

    private boolean shouldSeparateSceneAndGui() {
        return isHdrEffectivelyActive() || isSdrManagedFallbackNeeded();
    }

    public void requestCapture() {
        requestCapture("");
    }

    public void requestCapture(String tag) {
        this.captureTag = (tag != null) ? tag : "";
        this.captureRequested = true;
    }

    public String getLastCapturePath() {
        return lastCapturePath;
    }

    public String getStatusSummary() {
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            return VulkanHdrPipeline.get().getStatusSummary();
        }
        if (nativeCtx == 0L) {
            return "HDR Bridge: Inactive (SDR fallback)"
                    + " | NativeHDRPack=" + IrisCompat.isNativeHdr1000PackActive()
                    + " (" + IrisCompat.getCurrentPackName() + ")";
        }
        HdrConfig cfg = HdrConfig.get();
        return HdrDxgiNative.nativeGetStatus(nativeCtx)
                + " | Enabled=" + cfg.enabled
                + " | Mode=" + cfg.mode
                + " | NativeHDRPack=" + IrisCompat.isNativeHdr1000PackActive()
                + " (" + IrisCompat.getCurrentPackName() + ")"
                + " | Peak=" + cfg.peakNits + "nit PaperWhite=" + cfg.paperWhiteNits + "nit UI=" + cfg.uiNits + "nit";
    }

    public void syncMetadata() {
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            VulkanHdrPipeline.get().syncMetadata();
            return;
        }
        if (nativeCtx != 0L) {
            HdrConfig cfg = HdrConfig.get();
            HdrDxgiNative.nativeSetMetadata(nativeCtx, cfg.peakNits, Math.min(400.0f, cfg.peakNits * 0.4f), cfg.peakNits);
        }
    }

    public void setEnabled(boolean enabled) {
        HdrConfig cfg = HdrConfig.get();
        cfg.enabled = enabled;
        cfg.save();
        if (nativeCtx != 0L) {
            bridgeVisualVisible = enabled;
            HdrDxgiNative.nativeSetVisible(nativeCtx, enabled);
        }
        if (enabled && nativeCtx == 0L) {
            nextInitAttemptFrame = 0L;
        }
    }

    private void hideBridgeVisual() {
        if (nativeCtx != 0L && bridgeVisualVisible) {
            bridgeVisualVisible = false;
            HdrDxgiNative.nativeSetVisible(nativeCtx, false);
        }
    }

    private void teardownNativeBridge(boolean retrySoon) {
        if (nativeCtx != 0L) {
            HdrDxgiNative.nativeSetVisible(nativeCtx, false);
            HdrDxgiNative.nativeDestroy(nativeCtx);
            nativeCtx = 0L;
        }
        bridgeVisualVisible = false;
        presentedHdrThisFrame = false;
        nextInitAttemptFrame = retrySoon ? (frameIndex + 10L) : (frameIndex + REINIT_RETRY_INTERVAL_FRAMES);
    }

    private void tryInitNativeBridge(long hwnd, int width, int height) {
        if (hwnd == 0L || width <= 0 || height <= 0) return;
        if (frameIndex < nextInitAttemptFrame) return;
        if (!HdrDxgiNative.ensureLoaded()) {
            nextInitAttemptFrame = frameIndex + REINIT_RETRY_INTERVAL_FRAMES * 10L;
            return;
        }

        HdrConfig cfg = HdrConfig.get();
        nativeCtx = HdrDxgiNative.nativeInit(hwnd, width, height, cfg.peakNits);
        if (nativeCtx == 0L) {
            LOGGER.warn("[TrueHDR] Native HDR10 DXGI init unavailable (display may be SDR or transitioning); using color-managed SDR fallback.");
            nextInitAttemptFrame = frameIndex + REINIT_RETRY_INTERVAL_FRAMES;
            return;
        }

        currentHwnd = hwnd;
        swapWidth = width;
        swapHeight = height;
        bridgeVisualVisible = cfg.enabled;
        HdrDxgiNative.nativeSetVisible(nativeCtx, bridgeVisualVisible);
        ensureGlResources();
        LOGGER.info("[TrueHDR] Initialized! {}", HdrDxgiNative.nativeGetStatus(nativeCtx));
    }

    // ==================== LIFECYCLE / SURFACE HOOKS ====================

    public void onSurfaceConfigure(long sdlWindowHandle, int width, int height, boolean vsync) {
        this.vsyncEnabled = vsync;
        if (width <= 0 || height <= 0 || sdlWindowHandle == 0L) return;

        int props = SDLVideo.SDL_GetWindowProperties(sdlWindowHandle);
        long hwnd = SDLProperties.SDL_GetPointerProperty(props, SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
        if (hwnd == 0L) {
            LOGGER.warn("[TrueHDR] Could not query Win32 HWND from SDL3 window {}", sdlWindowHandle);
            return;
        }

        currentWindowHandle = sdlWindowHandle;

        if (nativeCtx != 0L && hwnd != currentHwnd) {
            teardownNativeBridge(true);
        }
        currentHwnd = hwnd;

        if (nativeCtx == 0L) {
            nextInitAttemptFrame = 0L;
            tryInitNativeBridge(hwnd, width, height);
        } else if (width != swapWidth || height != swapHeight) {
            if (HdrDxgiNative.nativeResize(nativeCtx, width, height)) {
                swapWidth = width;
                swapHeight = height;
                LOGGER.info("[TrueHDR] Resized HDR10 swapchain to {}x{}", width, height);
            } else {
                LOGGER.error("[TrueHDR] Resize to {}x{} failed; tearing down HDR bridge for reinit.", width, height);
                teardownNativeBridge(false);
            }
        }
    }

    public void onSurfaceClose() {
        if (nativeCtx != 0L) {
            HdrDxgiNative.nativeSetVisible(nativeCtx, false);
            HdrDxgiNative.nativeDestroy(nativeCtx);
            nativeCtx = 0L;
        }
        bridgeVisualVisible = false;
        destroyGlResources();
    }

    // ==================== PER-FRAME SCENE / GUI SEPARATION ====================

    public void onFrameBegin() {
        frameIndex++;
        if (benchRecording) {
            long now = System.nanoTime();
            if (benchLastNs != 0L && benchCount < benchSamplesMs.length) {
                benchSamplesMs[benchCount++] = (now - benchLastNs) / 1_000_000.0;
            }
            benchLastNs = now;
        }
        HdrScreenFire.get().onFrameBegin();
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            VulkanHdrPipeline.get().onFrameBegin();
            return;
        }
        hasWorldScene = false;
        guiDrawnThisFrame = false;
        menuBlurredThisFrame = false;
        presentedHdrThisFrame = false;
        IrisCompat.update(frameIndex);
    }

    public void onWorldRenderEnd(RenderTarget mainTarget) {
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            VulkanHdrPipeline.get().onWorldRenderEnd(mainTarget);
            return;
        }
        if (!shouldSeparateSceneAndGui() || mainTarget == null) return;
        GpuTexture colorTex = mainTarget.getColorTexture();
        if (!(colorTex instanceof GlTexture glTex)) return;

        int w = mainTarget.width;
        int h = mainTarget.height;
        if (w <= 0 || h <= 0) return;

        // Verify MainTarget's backing GL texture is truly GL_RGBA16F before glCopyImageSubData
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTex.glId());
        int internalFmt = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        int actualW = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int actualH = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GL13.glActiveTexture(prevActive);

        if (internalFmt != GL30.GL_RGBA16F) {
            if (!loggedNonFloatMainTarget) {
                loggedNonFloatMainTarget = true;
                LOGGER.error("[TrueHDR] MainTarget internal format is 0x{} (expected GL_RGBA16F 0x881A)! Skipping RGBA16F copy.",
                        Integer.toHexString(internalFmt));
            }
            return;
        }
        loggedNonFloatMainTarget = false;

        int copyW = Math.min(w, actualW);
        int copyH = Math.min(h, actualH);
        if (copyW <= 0 || copyH <= 0) return;

        ensureSceneAndGuiTargets(copyW, copyH);

        // GPU-side zero-shader copy of RGBA16F world scene into isolated sceneHdrTex
        GL43.glCopyImageSubData(
                glTex.glId(), GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                sceneHdrTex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                copyW, copyH, 1
        );

        // Clear isolated GUI target to transparent RGBA (0,0,0,0) + reversed-Z depth 0.0
        RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                guiTarget.getColorTexture(),
                CLEAR_TRANSPARENT,
                guiTarget.getDepthTexture(),
                0.0
        );

        hasWorldScene = true;
    }

    public RenderTarget getGuiRenderTarget(RenderTarget fallback) {
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            return VulkanHdrPipeline.get().getGuiRenderTarget(fallback);
        }
        if (shouldSeparateSceneAndGui() && hasWorldScene && guiTarget != null) {
            guiDrawnThisFrame = true;
            return guiTarget;
        }
        return fallback;
    }

    public boolean onMenuBlurRequested() {
        if (VulkanHdrPipeline.get().isVulkanActive()) {
            return VulkanHdrPipeline.get().onMenuBlurRequested();
        }
        if (shouldSeparateSceneAndGui() && hasWorldScene) {
            menuBlurredThisFrame = true;
            return true;
        }
        return false;
    }

    public GpuTextureView onVulkanSurfaceBlit(GpuTextureView presentedView, int targetW, int targetH) {
        boolean doCap = false;
        String tag = "";
        if (captureRequested) {
            captureRequested = false;
            doCap = true;
            tag = captureTag;
        }
        return VulkanHdrPipeline.get().compositeForVulkanBlit(presentedView, targetW, targetH, doCap, tag);
    }

    /** True when this frame's world lands in MainTarget as linear Rec.2020 (1.0 == 100 nits) instead of sRGB. */
    public boolean rendersLinearRec2020Scene() {
        return isSdrManagedFallbackNeeded();
    }

    private boolean isSceneLinearRec2020() {
        return hasWorldScene && rendersLinearRec2020Scene();
    }

    // ==================== HDR10 COMPOSITE & PRESENT ====================

    public boolean onSurfaceBlit(GpuTextureView presentedView, int targetW, int targetH) {
        HdrConfig cfg = HdrConfig.get();

        // Periodically check for monitor change, HDR toggle, or DXGI device loss
        if (nativeCtx != 0L && (frameIndex % DISPLAY_POLL_INTERVAL_FRAMES == 0L)) {
            if (HdrDxgiNative.nativeNeedsReinit(nativeCtx)) {
                LOGGER.info("[TrueHDR] Display/DXGI state changed; reinitializing HDR10 bridge.");
                teardownNativeBridge(true);
            }
        }

        // Attempt lazy/recovery re-init if HDR is enabled and bridge is currently down
        if (cfg.enabled && nativeCtx == 0L && currentHwnd != 0L && targetW > 0 && targetH > 0
                && frameIndex >= nextInitAttemptFrame) {
            tryInitNativeBridge(currentHwnd, targetW, targetH);
        }

        int presentedGlId = 0;
        if (presentedView != null && presentedView.texture() instanceof GlTexture gt) {
            presentedGlId = gt.glId();
        }
        int sceneTexId = (hasWorldScene && sceneHdrTex != 0) ? sceneHdrTex : presentedGlId;
        int guiTexId = 0;
        if (hasWorldScene && guiDrawnThisFrame && guiTarget != null && guiTarget.getColorTexture() instanceof GlTexture ggt) {
            guiTexId = ggt.glId();
        }
        boolean linearRec2020 = isSceneLinearRec2020();

        // Allow diagnostic captures even if HDR output is toggled off
        if (captureRequested && sceneTexId != 0) {
            captureRequested = false;
            int capW = hasWorldScene ? sceneWidth : Math.max(1, targetW);
            int capH = hasWorldScene ? sceneHeight : Math.max(1, targetH);
            String status = (nativeCtx != 0L) ? HdrDxgiNative.nativeGetStatus(nativeCtx) : "SDR_FALLBACK";
            var saved = HdrCapture.captureLinearHdrTexture(
                    sceneTexId, capW, capH, linearRec2020,
                    cfg.paperWhiteNits, cfg.peakNits,
                    status,
                    IrisCompat.getCurrentPackName(),
                    captureTag
            );
            lastCapturePath = (saved != null) ? saved.toAbsolutePath().toString() : null;
        }

        // If HDR is disabled (F8) or display is SDR:
        // - If a native linear Rec.2020 HDR1000 pack is active, render a color-managed SDR Rec.709
        //   tone-mapped fallback + GUI directly into FBO 0 so F8 comparison and SDR monitors look great!
        // - Otherwise let vanilla OpenGL blit/present normally.
        if (!cfg.enabled || !isBridgeReady()) {
            hideBridgeVisual();
            presentedHdrThisFrame = false;

            if (hasWorldScene && linearRec2020 && sceneTexId != 0 && targetW > 0 && targetH > 0) {
                ensureGlResources();
                if (compositeProgram != 0 && emptyVao != 0) {
                    renderCompositePass(0, targetW, targetH, sceneTexId, guiTexId, true, true);
                    return true; // Skip GlSurface's raw blit; GlSurface.present() will swap the GL window!
                }
            }
            return false;
        }

        if (targetW > 0 && targetH > 0 && (targetW != swapWidth || targetH != swapHeight)) {
            if (HdrDxgiNative.nativeResize(nativeCtx, targetW, targetH)) {
                swapWidth = targetW;
                swapHeight = targetH;
            } else {
                LOGGER.error("[TrueHDR] Resize to {}x{} failed during blit; falling back.", targetW, targetH);
                teardownNativeBridge(false);
                return false;
            }
        }

        ensureGlResources();
        if (compositeProgram == 0 || compositeFbo == 0 || sceneTexId == 0) {
            hideBridgeVisual();
            presentedHdrThisFrame = false;
            return false;
        }

        int interopGlTex = HdrDxgiNative.nativeBeginFrame(nativeCtx);
        if (interopGlTex == 0) {
            LOGGER.warn("[TrueHDR] nativeBeginFrame returned 0; falling back and scheduling reinit.");
            teardownNativeBridge(false);
            return false;
        }

        if (!bridgeVisualVisible) {
            bridgeVisualVisible = true;
            HdrDxgiNative.nativeSetVisible(nativeCtx, true);
        }

        renderCompositePass(interopGlTex, swapWidth, swapHeight, sceneTexId, guiTexId, linearRec2020, false);
        GL11.glFlush();
        presentedHdrThisFrame = true;
        return true;
    }

    public boolean onSurfacePresent() {
        if (!presentedHdrThisFrame || nativeCtx == 0L) {
            return false;
        }
        presentedHdrThisFrame = false;
        boolean ok = HdrDxgiNative.nativePresent(nativeCtx, vsyncEnabled ? 1 : 0);
        if (!ok) {
            LOGGER.warn("[TrueHDR] nativePresent failed; tearing down HDR bridge for recovery.");
            teardownNativeBridge(false);
            return false;
        }
        return true;
    }

    // ==================== GL RESOURCES & COMPOSITE SHADER ====================

    private void ensureSceneAndGuiTargets(int w, int h) {
        if (sceneHdrTex == 0 || sceneWidth != w || sceneHeight != h) {
            if (sceneHdrTex != 0) {
                GL11.glDeleteTextures(sceneHdrTex);
            }
            int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

            sceneHdrTex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, sceneHdrTex);
            GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, 1, GL30.GL_RGBA16F, w, h);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
            GL13.glActiveTexture(prevActive);

            sceneWidth = w;
            sceneHeight = h;
        }

        if (guiTarget == null) {
            guiTarget = new TextureTarget("TrueHDR_GUI", w, h, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        } else if (guiTarget.width != w || guiTarget.height != h) {
            guiTarget.resize(w, h);
        }
    }

    private void ensureGlResources() {
        if (compositeProgram != 0) return;

        int vs = compileShader(GL20.GL_VERTEX_SHADER, COMPOSITE_VERT);
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, COMPOSITE_FRAG);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GL20.glDeleteShader(vs);
            if (fs != 0) GL20.glDeleteShader(fs);
            return;
        }

        compositeProgram = GL20.glCreateProgram();
        GL20.glAttachShader(compositeProgram, vs);
        GL20.glAttachShader(compositeProgram, fs);
        GL20.glLinkProgram(compositeProgram);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);

        if (GL20.glGetProgrami(compositeProgram, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[TrueHDR] Composite shader link error:\n{}", GL20.glGetProgramInfoLog(compositeProgram));
            GL20.glDeleteProgram(compositeProgram);
            compositeProgram = 0;
            return;
        }

        uFlipYLoc               = GL20.glGetUniformLocation(compositeProgram, "uFlipY");
        uOutputSdrLoc           = GL20.glGetUniformLocation(compositeProgram, "uOutputSdr");
        uSceneTexLoc            = GL20.glGetUniformLocation(compositeProgram, "uSceneTex");
        uGuiTexLoc              = GL20.glGetUniformLocation(compositeProgram, "uGuiTex");
        uFireTexLoc             = GL20.glGetUniformLocation(compositeProgram, "uFireTex");
        uHasFireLoc             = GL20.glGetUniformLocation(compositeProgram, "uHasFire");
        uHasWorldSceneLoc       = GL20.glGetUniformLocation(compositeProgram, "uHasWorldScene");
        uHasGuiLoc              = GL20.glGetUniformLocation(compositeProgram, "uHasGui");
        uSceneIsLinearRec2020Loc = GL20.glGetUniformLocation(compositeProgram, "uSceneIsLinearRec2020");
        uMenuBlurredLoc         = GL20.glGetUniformLocation(compositeProgram, "uMenuBlurred");
        uPeakNitsLoc            = GL20.glGetUniformLocation(compositeProgram, "uPeakNits");
        uPaperWhiteNitsLoc      = GL20.glGetUniformLocation(compositeProgram, "uPaperWhiteNits");
        uUiNitsLoc              = GL20.glGetUniformLocation(compositeProgram, "uUiNits");
        uSdrExpansionLoc        = GL20.glGetUniformLocation(compositeProgram, "uSdrExpansion");
        uDitherStrengthLoc      = GL20.glGetUniformLocation(compositeProgram, "uDitherStrength");
        uDebugViewLoc           = GL20.glGetUniformLocation(compositeProgram, "uDebugView");
        uTexelSizeLoc           = GL20.glGetUniformLocation(compositeProgram, "uTexelSize");
        uFrameIndexLoc          = GL20.glGetUniformLocation(compositeProgram, "uFrameIndex");

        compositeFbo = GL30.glGenFramebuffers();
        emptyVao = GL30.glGenVertexArrays();
    }

    private void destroyGlResources() {
        HdrScreenFire.get().close();
        if (sceneHdrTex != 0) {
            GL11.glDeleteTextures(sceneHdrTex);
            sceneHdrTex = 0;
        }
        if (guiTarget != null) {
            guiTarget.destroyBuffers();
            guiTarget = null;
        }
        if (compositeFbo != 0) {
            GL30.glDeleteFramebuffers(compositeFbo);
            compositeFbo = 0;
        }
        if (emptyVao != 0) {
            GL30.glDeleteVertexArrays(emptyVao);
            emptyVao = 0;
        }
        if (compositeProgram != 0) {
            GL20.glDeleteProgram(compositeProgram);
            compositeProgram = 0;
        }
    }

    private int compileShader(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[TrueHDR] Shader compile error:\n{}", GL20.glGetShaderInfoLog(id));
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    /**
     * Renders the composite shader.
     * - When targetGlTex != 0: draws into compositeFbo with targetGlTex attached (D3D11 interop HDR10 PQ, Y-flipped).
     * - When targetGlTex == 0: draws directly into default FBO 0 (color-managed SDR Rec.709 fallback, non-flipped).
     */
    private void renderCompositePass(
            int targetGlTex,
            int vpW,
            int vpH,
            int sceneTexId,
            int guiTexId,
            boolean linearRec2020,
            boolean outputSdr
    ) {
        // Save full GL state including per-draw-buffer blend and color masks (0..7)
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        IntBuffer prevViewport = BufferUtils.createIntBuffer(4);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, prevViewport);

        int numBufs = Math.min(8, Math.max(1, GL11.glGetInteger(GL20.GL_MAX_DRAW_BUFFERS)));
        boolean[] prevBlendI = new boolean[numBufs];
        boolean[][] prevColorMaskI = new boolean[numBufs][4];
        ByteBuffer tmpMask = BufferUtils.createByteBuffer(4);
        for (int i = 0; i < numBufs; i++) {
            prevBlendI[i] = GL30.glIsEnabledi(GL11.GL_BLEND, i);
            tmpMask.clear();
            GL30.glGetBooleani_v(GL11.GL_COLOR_WRITEMASK, i, tmpMask);
            prevColorMaskI[i][0] = tmpMask.get(0) != 0;
            prevColorMaskI[i][1] = tmpMask.get(1) != 0;
            prevColorMaskI[i][2] = tmpMask.get(2) != 0;
            prevColorMaskI[i][3] = tmpMask.get(3) != 0;
        }

        boolean prevScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean prevDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean prevCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int prevTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevSampler0 = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        int prevTex1 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevSampler1 = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        int prevTex2 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevSampler2 = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);

        if (targetGlTex != 0) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, compositeFbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, targetGlTex, 0);
            GL20.glDrawBuffers(GL30.GL_COLOR_ATTACHMENT0);
        } else {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        }

        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL30.glDisablei(GL11.GL_BLEND, 0);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL30.glColorMaski(0, true, true, true, true);
        GL11.glViewport(0, 0, vpW, vpH);

        GL20.glUseProgram(compositeProgram);

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL33.glBindSampler(0, 0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, sceneTexId);
        GL20.glUniform1i(uSceneTexLoc, 0);

        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL33.glBindSampler(1, 0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, guiTexId != 0 ? guiTexId : sceneTexId);
        GL20.glUniform1i(uGuiTexLoc, 1);

        GpuTextureView fireView = hasWorldScene ? HdrScreenFire.get().layerForComposite() : null;
        int fireTexId = (fireView != null && fireView.texture() instanceof GlTexture fgt) ? fgt.glId() : 0;
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL33.glBindSampler(2, 0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, fireTexId != 0 ? fireTexId : sceneTexId);
        GL20.glUniform1i(uFireTexLoc, 2);
        GL20.glUniform1i(uHasFireLoc, (fireTexId != 0) ? 1 : 0);

        HdrConfig cfg = HdrConfig.get();
        GL20.glUniform1i(uFlipYLoc, (targetGlTex != 0) ? 1 : 0);
        GL20.glUniform1i(uOutputSdrLoc, outputSdr ? 1 : 0);
        GL20.glUniform1i(uHasWorldSceneLoc, hasWorldScene ? 1 : 0);
        GL20.glUniform1i(uHasGuiLoc, (guiTexId != 0) ? 1 : 0);
        GL20.glUniform1i(uSceneIsLinearRec2020Loc, linearRec2020 ? 1 : 0);
        GL20.glUniform1i(uMenuBlurredLoc, menuBlurredThisFrame ? 1 : 0);
        GL20.glUniform1f(uPeakNitsLoc, cfg.peakNits);
        GL20.glUniform1f(uPaperWhiteNitsLoc, cfg.paperWhiteNits);
        GL20.glUniform1f(uUiNitsLoc, cfg.uiNits);
        GL20.glUniform1f(uSdrExpansionLoc, cfg.sdrHighlightExpansion);
        GL20.glUniform1f(uDitherStrengthLoc, cfg.ditherStrength);
        GL20.glUniform1i(uDebugViewLoc, cfg.debugView.ordinal());
        GL20.glUniform2f(uTexelSizeLoc, 1.0f / Math.max(1, vpW), 1.0f / Math.max(1, vpH));
        GL20.glUniform1f(uFrameIndexLoc, (float) (frameIndex & 1023L));

        GL30.glBindVertexArray(emptyVao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        if (targetGlTex != 0) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
        }

        // Restore full GL state cleanly
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex2);
        GL33.glBindSampler(2, prevSampler2);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex1);
        GL33.glBindSampler(1, prevSampler1);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex0);
        GL33.glBindSampler(0, prevSampler0);
        GL13.glActiveTexture(prevActiveTex);

        GL30.glBindVertexArray(prevVao);
        GL20.glUseProgram(prevProg);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
        GL11.glViewport(prevViewport.get(0), prevViewport.get(1), prevViewport.get(2), prevViewport.get(3));

        for (int i = 0; i < numBufs; i++) {
            GL30.glColorMaski(i, prevColorMaskI[i][0], prevColorMaskI[i][1], prevColorMaskI[i][2], prevColorMaskI[i][3]);
            if (prevBlendI[i]) GL30.glEnablei(GL11.GL_BLEND, i); else GL30.glDisablei(GL11.GL_BLEND, i);
        }
        if (prevScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST); else GL11.glDisable(GL11.GL_SCISSOR_TEST);
        if (prevDepth) GL11.glEnable(GL11.GL_DEPTH_TEST); else GL11.glDisable(GL11.GL_DEPTH_TEST);
        if (prevCull) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
    }

    private static final String COMPOSITE_VERT = """
            #version 330 core
            uniform int uFlipY;
            out vec2 vUv;
            void main() {
                vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0,
                                (gl_VertexID == 2) ? 3.0 : -1.0);
                vec2 uv = pos * 0.5 + 0.5;
                vUv = (uFlipY == 1) ? vec2(uv.x, 1.0 - uv.y) : uv;
                gl_Position = vec4(pos, 0.0, 1.0);
            }
            """;

    private static final String COMPOSITE_FRAG = """
            #version 330 core
            in vec2 vUv;
            out vec4 fragColor;

            uniform sampler2D uSceneTex;
            uniform sampler2D uGuiTex;
            uniform sampler2D uFireTex;
            uniform int uHasFire;
            uniform int uOutputSdr;
            uniform int uHasWorldScene;
            uniform int uHasGui;
            uniform int uSceneIsLinearRec2020;
            uniform int uMenuBlurred;
            uniform float uPeakNits;
            uniform float uPaperWhiteNits;
            uniform float uUiNits;
            uniform float uSdrExpansion;
            uniform float uDitherStrength;
            uniform int uDebugView;
            uniform vec2 uTexelSize;
            uniform float uFrameIndex;

            // Exact ITU-R BT.709 (sRGB) -> ITU-R BT.2020 linear matrix (column-major)
            const mat3 REC709_TO_REC2020 = mat3(
                0.6274039, 0.0690973, 0.0163914,
                0.3292830, 0.9195404, 0.0880133,
                0.0433131, 0.0113623, 0.8955953
            );

            // Exact ITU-R BT.2020 -> ITU-R BT.709 linear matrix (column-major)
            const mat3 REC2020_TO_REC709 = mat3(
                 1.6604910, -0.1245505, -0.0181508,
                -0.5876411,  1.1328999, -0.1005789,
                -0.0728499, -0.0083494,  1.1187297
            );

            const vec3 LUMA_2020 = vec3(0.2627, 0.6780, 0.0593);
            const vec3 LUMA_709  = vec3(0.2126, 0.7152, 0.0722);

            vec3 srgbToLinear(vec3 c) {
                c = clamp(c, vec3(0.0), vec3(1.0));
                vec3 lo = c / 12.92;
                vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
                return mix(lo, hi, step(vec3(0.04045), c));
            }

            vec3 linearToSrgb(vec3 c) {
                c = clamp(c, vec3(0.0), vec3(1.0));
                vec3 lo = c * 12.92;
                vec3 hi = 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055;
                return mix(lo, hi, step(vec3(0.0031308), c));
            }

            // Exact SMPTE ST.2084 PQ OETF (linear nits -> PQ [0..1])
            vec3 linearNitsToPQ(vec3 nits) {
                const float m1 = 0.1593017578125;
                const float m2 = 78.84375;
                const float c1 = 0.8359375;
                const float c2 = 18.8515625;
                const float c3 = 18.6875;
                vec3 L = clamp(nits / 10000.0, vec3(0.0), vec3(1.0));
                vec3 Lm1 = pow(L, vec3(m1));
                return pow((c1 + c2 * Lm1) / (1.0 + c3 * Lm1), vec3(m2));
            }

            // Independent per-channel PCG-style hash for true triangular-PDF (TPDF) 10-bit dithering
            vec3 hash33(vec3 p3) {
                p3 = fract(p3 * vec3(0.1031, 0.1030, 0.0973));
                p3 += dot(p3, p3.yxz + 33.33);
                return fract((p3.xxy + p3.yxx) * p3.zyx);
            }

            vec3 sampleSceneBlurred(vec2 uv) {
                vec3 sum = texture(uSceneTex, uv).rgb * 0.18;
                float r1 = 3.5;
                float r2 = 7.5;
                const vec2 dirs[6] = vec2[6](
                    vec2( 1.0,  0.0),
                    vec2( 0.5,  0.8660254),
                    vec2(-0.5,  0.8660254),
                    vec2(-1.0,  0.0),
                    vec2(-0.5, -0.8660254),
                    vec2( 0.5, -0.8660254)
                );
                for (int i = 0; i < 6; i++) {
                    sum += texture(uSceneTex, uv + dirs[i] * uTexelSize * r1).rgb * 0.085;
                    sum += texture(uSceneTex, uv + vec2(-dirs[i].y, dirs[i].x) * uTexelSize * r2).rgb * 0.0516667;
                }
                return sum;
            }

            vec3 heatmapColor(float nits) {
                if (nits < 5.0)    return mix(vec3(0.01, 0.01, 0.05), vec3(0.04, 0.07, 0.35), nits / 5.0);
                if (nits < 50.0)   return mix(vec3(0.04, 0.07, 0.35), vec3(0.00, 0.35, 0.75), (nits - 5.0) / 45.0);
                if (nits < 150.0)  return mix(vec3(0.00, 0.35, 0.75), vec3(0.00, 0.65, 0.40), (nits - 50.0) / 100.0);
                if (nits < 203.0)  return mix(vec3(0.00, 0.65, 0.40), vec3(0.25, 0.80, 0.15), (nits - 150.0) / 53.0);
                if (nits < 350.0)  return mix(vec3(0.25, 0.80, 0.15), vec3(0.95, 0.85, 0.05), (nits - 203.0) / 147.0);
                if (nits < 600.0)  return mix(vec3(0.95, 0.85, 0.05), vec3(1.00, 0.42, 0.02), (nits - 350.0) / 250.0);
                if (nits < 850.0)  return mix(vec3(1.00, 0.42, 0.02), vec3(0.95, 0.05, 0.10), (nits - 600.0) / 250.0);
                return mix(vec3(0.95, 0.05, 0.10), vec3(1.00, 0.75, 1.00), clamp((nits - 850.0) / 150.0, 0.0, 1.0));
            }

            // Smooth shoulder-only SDR roll-off preserving diffuse midtones 1:1 up to 0.80 of paper white
            vec3 toneMapRec2020NitsToSdrLinear709(vec3 nits2020, float paperWhite) {
                vec3 r709 = max(REC2020_TO_REC709 * (nits2020 / max(paperWhite, 100.0)), vec3(0.0));
                float Y = dot(r709, LUMA_709);
                const float knee = 0.80;
                if (Y > knee) {
                    float excess = Y - knee;
                    float mappedY = knee + (1.0 - knee) * (excess / (excess + (1.0 - knee)));
                    r709 *= (mappedY / Y);
                    float desat = smoothstep(1.2, 4.5, Y) * 0.45;
                    r709 = mix(r709, vec3(mappedY), desat);
                }
                return clamp(r709, vec3(0.0), vec3(1.0));
            }

            """ + HdrPatternGlsl.FUNCTIONS + """
            void main() {
                vec3 rawScene = (uMenuBlurred == 1)
                    ? sampleSceneBlurred(vUv)
                    : texture(uSceneTex, vUv).rgb;

                // Legal GLSL guard against upstream NaN/Inf
                if (any(isnan(rawScene)) || any(isinf(rawScene))) {
                    rawScene = vec3(0.0);
                }

                vec3 sceneNits;
                if (uHasWorldScene == 1 && uSceneIsLinearRec2020 == 1) {
                    // Native linear Rec.2020 HDR1000 shaderpack output (1.0 == 100 nits)
                    sceneNits = max(rawScene, vec3(0.0)) * 100.0;
                } else {
                    // SDR vanilla / Title screen / SDR shaderpack -> exact linear Rec.2020
                    vec3 lin709 = srgbToLinear(rawScene);
                    vec3 lin2020 = max(REC709_TO_REC2020 * lin709, vec3(0.0));
                    float baseNits = (uHasWorldScene == 1) ? uPaperWhiteNits : uUiNits;
                    sceneNits = lin2020 * baseNits;

                    if (uHasWorldScene == 1 && uSdrExpansion > 1.001) {
                        float Y = dot(lin2020, LUMA_2020);
                        float knee = smoothstep(0.75, 1.0, Y);
                        float boost = mix(1.0, uSdrExpansion * 1.65, knee * knee);
                        sceneNits *= boost;
                    }
                }

                // First-person fire overlay: premultiplied linear Rec.2020, 1.0 == 100 nits
                if (uHasFire == 1) {
                    vec4 fire = texture(uFireTex, vUv);
                    sceneNits = sceneNits * (1.0 - fire.a) + fire.rgb * 100.0;
                }

                // Soft hue-preserving peak ceiling at uPeakNits (1000 nits)
                float maxC = max(sceneNits.r, max(sceneNits.g, sceneNits.b));
                if (maxC > uPeakNits) {
                    sceneNits *= (uPeakNits / maxC);
                }

                // Color-managed SDR fallback path (F8 toggle or SDR display with SolsticeHDR1000)
                if (uOutputSdr == 1) {
                    vec3 sdrLin = toneMapRec2020NitsToSdrLinear709(sceneNits, uPaperWhiteNits);
                    if (uHasGui == 1) {
                        vec4 gui = texture(uGuiTex, vUv);
                        float a = clamp(gui.a, 0.0, 1.0);
                        float maxGui = max(gui.r, max(gui.g, gui.b));
                        if (a > 0.0005) {
                            vec3 guiSrgb = clamp(gui.rgb / a, vec3(0.0), vec3(1.0));
                            sdrLin = sdrLin * (1.0 - a) + srgbToLinear(guiSrgb) * a;
                        } else if (maxGui > 0.0005) {
                            sdrLin = clamp(sdrLin + srgbToLinear(gui.rgb), vec3(0.0), vec3(1.0));
                        }
                    }
                    vec3 srgbOut = linearToSrgb(sdrLin);
                    fragColor = vec4(srgbOut, 1.0);
                    return;
                }

                // Optional debug visualizations (applied to world scene before UI so HUD remains legible)
                if (uHasWorldScene == 1 && uDebugView == 1) {
                    float Y = dot(sceneNits, LUMA_2020);
                    sceneNits = (REC709_TO_REC2020 * srgbToLinear(heatmapColor(Y))) * max(uUiNits, 220.0);
                } else if (uHasWorldScene == 1 && uDebugView == 2) {
                    float Y = dot(sceneNits, LUMA_2020);
                    vec3 r709 = REC2020_TO_REC709 * sceneNits;
                    float min709 = min(r709.r, min(r709.g, r709.b));
                    float grey = clamp(Y / (uPaperWhiteNits * 1.4), 0.0, 1.0) * 120.0;
                    if (Y > 1.0 && min709 < -0.008 * Y) {
                        float exc = clamp((-min709 / Y) * 5.0, 0.0, 1.0);
                        sceneNits = mix(vec3(grey), vec3(420.0, 60.0, 360.0), exc);
                    } else {
                        sceneNits = vec3(grey);
                    }
                } else if (uHasWorldScene == 1 && uDebugView == 3) {
                    if (abs(vUv.x - 0.5) < uTexelSize.x * 1.5) {
                        sceneNits = vec3(max(uPaperWhiteNits * 1.4, 320.0));
                    } else if (vUv.x < 0.5) {
                        vec3 r709 = clamp(REC2020_TO_REC709 * (sceneNits / uPaperWhiteNits), vec3(0.0), vec3(1.0));
                        sceneNits = (REC709_TO_REC2020 * r709) * uPaperWhiteNits;
                    }
                } else if (uHasWorldScene == 1 && uDebugView == 4) {
                    sceneNits = calibrationPattern(vUv, 1.0 / uTexelSize, uPaperWhiteNits, uPeakNits);
                }

                // Composite isolated 2D GUI/HUD in linear Rec.2020 light space
                vec3 outNits = sceneNits;
                if (uHasGui == 1) {
                    vec4 gui = texture(uGuiTex, vUv);
                    float a = clamp(gui.a, 0.0, 1.0);
                    float maxGui = max(gui.r, max(gui.g, gui.b));
                    if (a > 0.0005) {
                        vec3 guiSrgb = clamp(gui.rgb / a, vec3(0.0), vec3(1.0));
                        vec3 guiLin2020 = max(REC709_TO_REC2020 * srgbToLinear(guiSrgb), vec3(0.0));
                        vec3 guiNits = guiLin2020 * uUiNits;
                        outNits = sceneNits * (1.0 - a) + guiNits * a;
                    } else if (maxGui > 0.0005) {
                        vec3 guiLin2020 = max(REC709_TO_REC2020 * srgbToLinear(gui.rgb), vec3(0.0));
                        outNits = sceneNits + guiLin2020 * uUiNits;
                    }
                }

                // Final safety clamp & SMPTE ST.2084 PQ encoding
                // PATTERN bars are absolute levels, so they ignore a peak configured below 1000
                float ceilNits = (uHasWorldScene == 1 && uDebugView == 4) ? max(uPeakNits, 1000.0) : uPeakNits;
                outNits = clamp(outNits, vec3(0.0), vec3(ceilNits));
                vec3 pq = linearNitsToPQ(outNits);

                // Per-channel independent triangular-PDF (TPDF) 10-bit dithering
                if (uDitherStrength > 0.001) {
                    vec3 seed1 = vec3(gl_FragCoord.xy, uFrameIndex);
                    vec3 seed2 = vec3(gl_FragCoord.xy + vec2(37.0, 91.0), uFrameIndex + 19.0);
                    vec3 tri = (hash33(seed1) - hash33(seed2)) * (1.0 / 1023.0) * uDitherStrength;
                    pq = clamp(pq + tri, vec3(0.0), vec3(1.0));
                }

                fragColor = vec4(pq, 1.0);
            }
            """;
}
