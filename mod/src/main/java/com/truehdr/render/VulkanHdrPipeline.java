package com.truehdr.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.truehdr.config.HdrConfig;
import com.truehdr.nativebridge.WindowsDisplayState;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTHdrMetadata;
import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkHdrMetadataEXT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Native Vulkan HDR10 pipeline for Minecraft 26.3+ (RenderPearl Vulkan backend).
 * Uses zero C++ DLLs and zero OpenGL:
 *  - Negotiates VK_FORMAT_A2B10G10R10_UNORM_PACK32 + VK_COLOR_SPACE_HDR10_ST2084_EXT directly on VkSwapchainKHR
 *  - Sets SMPTE ST.2086 + MaxCLL/MaxFALL metadata via VK_EXT_hdr_metadata (vkSetHdrMetadataEXT)
 *  - Separates 3D world scene from 2D GUI/HUD via RenderPearl CommandEncoder
 *  - Runs a native SPIR-V RenderPipeline encoding calibrated Rec.2020 SMPTE ST.2084 PQ (10-bit TPDF dithered)
 *    into an RGB10A2_UNORM target that VulkanGpuSurface blits 1:1 into the HDR10 swapchain!
 */
public final class VulkanHdrPipeline {
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");
    private static final VulkanHdrPipeline INSTANCE = new VulkanHdrPipeline();
    private static final Vector4f CLEAR_TRANSPARENT = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);

    private static final int PARAMS_UBO_BYTES = 80; // std140: 5 x vec4

    public static volatile boolean swapchainColorspaceEnabled = false;

    private boolean vulkanBackendDetected = false;
    private boolean hdr10SwapchainActive = false;
    private boolean hdrMetadataSet = false;
    private VulkanDevice vulkanDevice = null;
    private long currentSwapchain = 0L;
    private int swapWidth = 0;
    private int swapHeight = 0;
    private int swapVkFormat = 0;
    private int swapVkColorSpace = 0;
    private String gpuName = "Vulkan GPU";
    private String presentMode = "?";

    // RenderPearl resources (100% backend-agnostic Vulkan-native objects)
    private CompiledRenderPipeline compositePipeline = null;
    private boolean pipelineCompileFailed = false;
    private GpuSampler linearSampler = null;
    private GpuBuffer paramsUbo = null;
    private final ByteBuffer paramsStaging = ByteBuffer.allocateDirect(PARAMS_UBO_BYTES).order(ByteOrder.nativeOrder());

    private GpuTexture sceneCopyTex = null;
    private GpuTextureView sceneCopyView = null;
    private GpuFormat sceneCopyFormat = null;
    private int sceneWidth = 0;
    private int sceneHeight = 0;

    private RenderTarget guiTarget = null;

    private GpuTexture hdr10OutTex = null;
    private GpuTextureView hdr10OutView = null;
    private int outWidth = 0;
    private int outHeight = 0;

    // Per-frame flags
    private boolean hasWorldScene = false;
    private boolean guiDrawnThisFrame = false;
    private boolean menuBlurredThisFrame = false;
    private long frameIndex = 0;

    private VulkanHdrPipeline() {}

    public static VulkanHdrPipeline get() {
        return INSTANCE;
    }

    public boolean isVulkanActive() {
        return vulkanBackendDetected;
    }

    public boolean isHdr10SwapchainActive() {
        return vulkanBackendDetected && hdr10SwapchainActive;
    }

    public int getSceneWidth() {
        return sceneWidth > 0 ? sceneWidth : swapWidth;
    }

    public int getSceneHeight() {
        return sceneHeight > 0 ? sceneHeight : swapHeight;
    }

    public void onVulkanSurfaceCreated(VulkanDevice device, boolean hdr10Active, int vkFormat, int vkColorSpace) {
        boolean changed = !this.vulkanBackendDetected
                || this.hdr10SwapchainActive != hdr10Active
                || this.swapVkFormat != vkFormat
                || this.swapVkColorSpace != vkColorSpace;
        this.vulkanBackendDetected = true;
        this.vulkanDevice = device;
        this.hdr10SwapchainActive = hdr10Active;
        if (!hdr10Active) {
            this.hdrMetadataSet = false;
        }
        this.swapVkFormat = vkFormat;
        this.swapVkColorSpace = vkColorSpace;
        try {
            this.gpuName = device.getDeviceInfo().name();
        } catch (Throwable ignored) {
            this.gpuName = "Vulkan GPU";
        }
        if (changed) {
            LOGGER.info("[TrueHDR/Vulkan] Surface format selected on '{}' | HDR10={} (vkFormat={}, vkColorSpace={}) | {}",
                    this.gpuName, hdr10Active, vkFormat, colorSpaceName(vkColorSpace), describeWindowsState());
        }
    }

    public void onSwapchainConfigured(VulkanDevice device, long swapchain, int width, int height, String presentMode) {
        this.vulkanDevice = device;
        this.currentSwapchain = swapchain;
        this.swapWidth = width;
        this.swapHeight = height;
        this.presentMode = presentMode;
        if (hdr10SwapchainActive && swapchain != 0L) {
            syncMetadata();
            LOGGER.info("[TrueHDR/Vulkan] Configured HDR10 swapchain {}x{} | Format=A2B10G10R10_UNORM | RequestedColorSpace={} | PresentMode={} | Metadata={} | {} | PaperWhite={}nit UI={}nit",
                    width, height, colorSpaceName(swapVkColorSpace), presentMode, hdrMetadataSet ? "SET" : "UNAVAILABLE",
                    describeWindowsState(), effectivePaperWhiteNits(), effectiveUiNits());
        } else {
            LOGGER.info("[TrueHDR/Vulkan] Configured SDR swapchain {}x{} | vkFormat={} | RequestedColorSpace={} | PresentMode={} | {}",
                    width, height, swapVkFormat, colorSpaceName(swapVkColorSpace), presentMode, describeWindowsState());
        }
    }

    // ==================== WINDOWS SDR WHITE ANCHOR ====================

    /** Windows SDR white of the window's HDR monitor, or 0 when unknown (or that monitor is SDR). */
    private static float windowsSdrWhiteNits() {
        WindowsDisplayState.Info info = WindowsDisplayState.latest();
        return (info != null && info.hdrActive() && info.sdrWhiteNits() >= 80.0f) ? info.sdrWhiteNits() : 0.0f;
    }

    private static float anchored(float configuredNits) {
        HdrConfig cfg = HdrConfig.get();
        float white = windowsSdrWhiteNits();
        // With HDR off (F8) the output is the desktop-matching SDR reference, whatever the config says.
        boolean useWindows = white > 0.0f && (cfg.matchWindowsSdrWhite || !cfg.enabled);
        return Math.min(useWindows ? white : configuredNits, cfg.peakNits);
    }

    public float effectivePaperWhiteNits() {
        return anchored(HdrConfig.get().paperWhiteNits);
    }

    public float effectiveUiNits() {
        return anchored(HdrConfig.get().uiNits);
    }

    /**
     * Called before the user sets paper white or UI brightness by hand: freezes the current
     * effective values into the config so only the value being changed actually moves.
     */
    public void beginManualWhiteOverride() {
        HdrConfig cfg = HdrConfig.get();
        if (!vulkanBackendDetected || !cfg.matchWindowsSdrWhite) return;
        float paper = effectivePaperWhiteNits();
        float ui = effectiveUiNits();
        cfg.paperWhiteNits = paper;
        cfg.uiNits = ui;
        cfg.matchWindowsSdrWhite = false;
    }

    private static String describeWindowsState() {
        WindowsDisplayState.Info info = WindowsDisplayState.latest();
        return (info != null) ? info.toString() : ("WinHDR=unknown WinSDRWhite=unknown (" + WindowsDisplayState.lastError() + ")");
    }

    private static String colorSpaceName(int vkColorSpace) {
        return switch (vkColorSpace) {
            case EXTSwapchainColorspace.VK_COLOR_SPACE_HDR10_ST2084_EXT -> "HDR10_ST2084_EXT";
            case KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR -> "SRGB_NONLINEAR_KHR";
            default -> Integer.toString(vkColorSpace);
        };
    }

    public void syncMetadata() {
        if (!hdr10SwapchainActive || vulkanDevice == null || currentSwapchain == 0L) return;
        var vkDev = vulkanDevice.vkDevice();
        if (vkDev == null || !vkDev.getCapabilities().VK_EXT_hdr_metadata) {
            hdrMetadataSet = false;
            return;
        }
        HdrConfig cfg = HdrConfig.get();
        float peak = Math.max(200.0f, Math.min(10000.0f, cfg.peakNits));
        // A full-screen SDR-white frame averages paper white, so MaxFALL must not claim less than that
        float maxFall = Math.min(peak, Math.max(Math.min(400.0f, peak * 0.4f), effectivePaperWhiteNits()));

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkHdrMetadataEXT.Buffer meta = VkHdrMetadataEXT.calloc(1, stack);
            meta.get(0)
                    .sType$Default()
                    .displayPrimaryRed(p -> p.set(0.708f, 0.292f))
                    .displayPrimaryGreen(p -> p.set(0.170f, 0.797f))
                    .displayPrimaryBlue(p -> p.set(0.131f, 0.046f))
                    .whitePoint(p -> p.set(0.3127f, 0.3290f))
                    .maxLuminance(peak)
                    .minLuminance(0.05f)
                    .maxContentLightLevel(peak)
                    .maxFrameAverageLightLevel(maxFall);
            LongBuffer swapchains = stack.longs(currentSwapchain);
            EXTHdrMetadata.vkSetHdrMetadataEXT(vkDev, swapchains, meta);
            hdrMetadataSet = true;
        } catch (Throwable t) {
            hdrMetadataSet = false;
            LOGGER.warn("[TrueHDR/Vulkan] vkSetHdrMetadataEXT failed: {}", t.toString());
        }
    }

    public String getStatusSummary() {
        HdrConfig cfg = HdrConfig.get();
        return "Backend=VULKAN | GPU=" + gpuName
                + " | SwapChain=" + swapWidth + "x" + swapHeight
                + (hdr10SwapchainActive ? " A2B10G10R10_UNORM | PQ_Rec2020=REQUESTED" : " SDR_FALLBACK")
                + " | ColorSpace=" + colorSpaceName(swapVkColorSpace)
                + " | Present=" + presentMode
                + " | HDR10_Meta=" + (hdrMetadataSet ? "SET" : "N/A")
                + " | " + windowsStatus()
                + " | Enabled=" + cfg.enabled
                + " | Peak=" + cfg.peakNits + "nit PaperWhite=" + effectivePaperWhiteNits() + "nit UI=" + effectiveUiNits() + "nit"
                + (cfg.matchWindowsSdrWhite ? " (matching Windows)" : "");
    }

    private static String windowsStatus() {
        WindowsDisplayState.Info info = WindowsDisplayState.latest();
        if (info == null) return "WinHDR=unknown | WinSDRWhite=unknown";
        return "WinHDR=" + info.hdrActive() + " | WinSDRWhite=" + String.format(Locale.US, "%.1fnit", info.sdrWhiteNits());
    }

    // ==================== PER-FRAME SCENE / GUI SEPARATION ====================

    public void onFrameBegin() {
        frameIndex++;
        hasWorldScene = false;
        guiDrawnThisFrame = false;
        menuBlurredThisFrame = false;
    }

    public void onWorldRenderEnd(RenderTarget mainTarget) {
        if (!hdr10SwapchainActive || mainTarget == null) return;
        GpuTexture colorTex = mainTarget.getColorTexture();
        if (colorTex == null) return;

        int w = colorTex.getWidth(0);
        int h = colorTex.getHeight(0);
        if (w <= 0 || h <= 0) return;

        ensureSceneAndGuiTargets(w, h, colorTex.getFormat());

        CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
        enc.copyTextureToTexture(colorTex, sceneCopyTex, 0, 0, 0, 0, 0, w, h);
        enc.clearColorAndDepthTextures(
                guiTarget.getColorTexture(),
                CLEAR_TRANSPARENT,
                guiTarget.getDepthTexture(),
                0.0
        );
        hasWorldScene = true;
    }

    public RenderTarget getGuiRenderTarget(RenderTarget fallback) {
        if (hdr10SwapchainActive && hasWorldScene && guiTarget != null) {
            guiDrawnThisFrame = true;
            return guiTarget;
        }
        return fallback;
    }

    public boolean onMenuBlurRequested() {
        if (hdr10SwapchainActive && hasWorldScene) {
            menuBlurredThisFrame = true;
            return true;
        }
        return false;
    }

    // ==================== VULKAN SPIR-V COMPOSITE PASS ====================

    public GpuTextureView compositeForVulkanBlit(
            GpuTextureView presentedView,
            int targetW,
            int targetH,
            boolean captureNow,
            String captureTag
    ) {
        if (!hdr10SwapchainActive || presentedView == null) {
            return presentedView;
        }

        int w = (targetW > 0) ? targetW : presentedView.getWidth(0);
        int h = (targetH > 0) ? targetH : presentedView.getHeight(0);
        if (w <= 0 || h <= 0) return presentedView;

        ensureCompositeResources(w, h);
        if (compositePipeline == null || hdr10OutView == null) {
            return presentedView;
        }

        GpuTextureView sceneView = (hasWorldScene && sceneCopyView != null) ? sceneCopyView : presentedView;
        GpuTextureView guiView = (hasWorldScene && guiDrawnThisFrame && guiTarget != null)
                ? guiTarget.getColorTextureView()
                : sceneView;
        boolean hasGui = (hasWorldScene && guiDrawnThisFrame && guiTarget != null);
        GpuTextureView fireView = hasWorldScene ? HdrScreenFire.get().layerForComposite() : null;
        boolean sceneIsLinearRec2020 = hasWorldScene
                && sceneCopyFormat == GpuFormat.RGBA16_FLOAT
                && HdrConfig.get().mode != HdrConfig.Mode.SDR_CALIBRATED;

        HdrConfig cfg = HdrConfig.get();

        // Fill std140 UBO (5 x vec4)
        paramsStaging.clear();
        // vec4 Flags: hasWorldScene, hasGui, sceneIsLinearRec2020, menuBlurred
        paramsStaging.putFloat(hasWorldScene ? 1.0f : 0.0f);
        paramsStaging.putFloat(hasGui ? 1.0f : 0.0f);
        paramsStaging.putFloat(sceneIsLinearRec2020 ? 1.0f : 0.0f);
        paramsStaging.putFloat(menuBlurredThisFrame ? 1.0f : 0.0f);
        // vec4 Luminance: peakNits, paperWhiteNits, uiNits, sdrExpansion
        paramsStaging.putFloat(cfg.peakNits);
        paramsStaging.putFloat(effectivePaperWhiteNits());
        paramsStaging.putFloat(effectiveUiNits());
        paramsStaging.putFloat(cfg.sdrHighlightExpansion);
        // vec4 DitherDebug: ditherStrength, debugView, hdrEnabled, frameIndex
        paramsStaging.putFloat(cfg.ditherStrength);
        paramsStaging.putFloat((float) cfg.debugView.ordinal());
        paramsStaging.putFloat(cfg.enabled ? 1.0f : 0.0f);
        paramsStaging.putFloat((float) (frameIndex & 1023L));
        // vec4 TexelSize: 1/w, 1/h, w, h
        paramsStaging.putFloat(1.0f / Math.max(1, w));
        paramsStaging.putFloat(1.0f / Math.max(1, h));
        paramsStaging.putFloat((float) w);
        paramsStaging.putFloat((float) h);
        // vec4 Overlay: hasFire, unused x3
        paramsStaging.putFloat(fireView != null ? 1.0f : 0.0f);
        paramsStaging.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
        paramsStaging.flip();

        CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
        enc.writeToBuffer(paramsUbo.slice(), paramsStaging);

        RenderPassDescriptor desc = RenderPassDescriptor.builder(() -> "TrueHDR_VulkanComposite")
                .withColorAttachment(hdr10OutView, Optional.empty())
                .build();

        try (RenderPass pass = enc.createRenderPass(desc)) {
            pass.setPipeline(compositePipeline);
            pass.setUniform("SceneSampler", sceneView, linearSampler);
            pass.setUniform("GuiSampler", guiView, linearSampler);
            pass.setUniform("FireSampler", fireView != null ? fireView : sceneView, linearSampler);
            pass.setUniform("HdrParams", paramsUbo);
            pass.draw(3, 1, 0, 0);
        }

        // Optional F9 / automated HDR diagnostic capture directly from the 10-bit PQ Vulkan output!
        if (captureNow) {
            captureVulkanPq10Output(enc, w, h, cfg, captureTag);
        }

        return hdr10OutView;
    }

    private void captureVulkanPq10Output(CommandEncoder enc, int w, int h, HdrConfig cfg, String tag) {
        long byteSize = (long) w * h * 4L; // RGB10A2_UNORM = 4 bytes per pixel
        GpuDevice device = RenderSystem.getDevice();
        try (GpuBuffer staging = device.createBuffer(
                () -> "TrueHDR_VkCaptureStaging",
                GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ,
                byteSize
        )) {
            enc.copyTextureToBuffer(hdr10OutTex, staging, 0L, () -> {}, 0);
            try (GpuFence fence = enc.createFence()) {
                enc.submit();
                fence.awaitCompletion(GpuFence.NO_TIMEOUT);
            }
            try (GpuBufferSlice.MappedView mapped = staging.slice().map(true, false)) {
                ByteBuffer data = mapped.data();
                int[] packed = new int[w * h];
                data.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(packed);
                var saved = HdrCapture.captureVulkanPq10Buffer(
                        packed, w, h,
                        effectivePaperWhiteNits(), cfg.peakNits,
                        getStatusSummary(),
                        "(Vulkan Native)",
                        tag
                );
                if (saved != null) {
                    HdrPipeline.get().setLastCapturePath(saved.toAbsolutePath().toString());
                }
            }
        } catch (Throwable t) {
            LOGGER.error("[TrueHDR/Vulkan] Failed to capture Vulkan HDR10 buffer", t);
        }
    }

    // ==================== RESOURCE LIFECYCLE ====================

    private void ensureSceneAndGuiTargets(int w, int h, GpuFormat fmt) {
        GpuDevice device = RenderSystem.getDevice();
        if (sceneCopyTex == null || sceneWidth != w || sceneHeight != h || sceneCopyFormat != fmt) {
            closeSceneCopy();
            int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING;
            sceneCopyTex = device.createTexture("TrueHDR_VkSceneCopy", usage, fmt, w, h, 1, 1);
            sceneCopyView = device.createTextureView(sceneCopyTex);
            sceneCopyFormat = fmt;
            sceneWidth = w;
            sceneHeight = h;
        }
        if (guiTarget == null) {
            guiTarget = new TextureTarget("TrueHDR_VkGUI", w, h, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        } else if (guiTarget.width != w || guiTarget.height != h) {
            guiTarget.resize(w, h);
        }
    }

    private void ensureCompositeResources(int w, int h) {
        GpuDevice device = RenderSystem.getDevice();
        if (hdr10OutTex == null || outWidth != w || outHeight != h) {
            closeHdr10Out();
            int usage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING;
            hdr10OutTex = device.createTexture("TrueHDR_VkPQ10", usage, GpuFormat.RGB10A2_UNORM, w, h, 1, 1);
            hdr10OutView = device.createTextureView(hdr10OutTex);
            outWidth = w;
            outHeight = h;
        }
        if (linearSampler == null) {
            linearSampler = device.createSampler(
                    AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR,
                    1, OptionalDouble.empty()
            );
        }
        if (paramsUbo == null) {
            paramsUbo = device.createBuffer(
                    () -> "TrueHDR_VkParamsUBO",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                    PARAMS_UBO_BYTES
            );
        }
        if (compositePipeline == null && !pipelineCompileFailed) {
            compileCompositePipeline(device);
        }
    }

    private void compileCompositePipeline(GpuDevice device) {
        try {
            Identifier vertId = Identifier.fromNamespaceAndPath("truehdr", "core/vk_hdr_composite");
            Identifier fragId = Identifier.fromNamespaceAndPath("truehdr", "core/vk_hdr_composite");

            BindGroupLayout layout = BindGroupLayout.builder()
                    .withUniform("SceneSampler", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("GuiSampler", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("FireSampler", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("HdrParams", UniformType.UNIFORM_BUFFER)
                    .build();

            RenderPipeline pipeline = RenderPipeline.builder()
                    .withLocation(Identifier.fromNamespaceAndPath("truehdr", "pipeline/vk_hdr_composite"))
                    .withVertexShader(vertId)
                    .withFragmentShader(fragId)
                    .withBindGroupLayout(layout)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withCull(false)
                    .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGB10A2_UNORM, ColorTargetState.WRITE_ALL))
                    .build();

            ShaderSource source = new ShaderSource() {
                @Override
                public String getShader(Identifier id, ShaderType type) {
                    return (type == ShaderType.VERTEX) ? VK_COMPOSITE_VERT : VK_COMPOSITE_FRAG;
                }

                @Override
                public CachedIncludeSource getInclude(Identifier id) {
                    return null;
                }

                @Override
                public void close() {}
            };

            CompiledRenderPipeline.Pending pending = device.compilePipeline(pipeline, source, Runnable::run).join();
            compositePipeline = pending.finishCompile();
            LOGGER.info("[TrueHDR/Vulkan] Compiled native SPIR-V HDR10 PQ composite RenderPipeline!");
        } catch (Throwable t) {
            pipelineCompileFailed = true;
            LOGGER.error("[TrueHDR/Vulkan] Failed to compile SPIR-V HDR10 composite pipeline!", t);
        }
    }

    private void closeSceneCopy() {
        if (sceneCopyView != null) { sceneCopyView.close(); sceneCopyView = null; }
        if (sceneCopyTex != null) { sceneCopyTex.close(); sceneCopyTex = null; }
    }

    private void closeHdr10Out() {
        if (hdr10OutView != null) { hdr10OutView.close(); hdr10OutView = null; }
        if (hdr10OutTex != null) { hdr10OutTex.close(); hdr10OutTex = null; }
    }

    public void onSurfaceClose() {
        HdrScreenFire.get().close();
        closeSceneCopy();
        closeHdr10Out();
        if (guiTarget != null) { guiTarget.destroyBuffers(); guiTarget = null; }
        if (paramsUbo != null) { paramsUbo.close(); paramsUbo = null; }
        if (linearSampler != null) { linearSampler.close(); linearSampler = null; }
        if (compositePipeline != null) { compositePipeline.close(); compositePipeline = null; }
        currentSwapchain = 0L;
        hdr10SwapchainActive = false;
    }

    // ==================== NATIVE SPIR-V COMPATIBLE SHADERS ====================

    private static final String VK_COMPOSITE_VERT = """
            #version 330
            #extension GL_ARB_separate_shader_objects : require

            layout(location = 0) out vec2 texCoord;

            void main() {
                vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
                vec4 pos = vec4(uv * vec2(2.0, 2.0) + vec2(-1.0, -1.0), 0.0, 1.0);
                gl_Position = pos;
                texCoord = uv;
            }
            """;

    private static final String VK_COMPOSITE_FRAG = """
            #version 330
            #extension GL_ARB_separate_shader_objects : require

            layout(std140) uniform HdrParams {
                vec4 Flags;       // x=hasWorldScene, y=hasGui, z=sceneIsLinearRec2020, w=menuBlurred
                vec4 Luminance;   // x=peakNits, y=paperWhiteNits, z=uiNits, w=sdrExpansion
                vec4 DitherDebug; // x=ditherStrength, y=debugView, z=hdrEnabled, w=frameIndex
                vec4 TexelSize;   // x=1/w, y=1/h, z=w, w=h
                vec4 Overlay;     // x=hasFire
            } hdrParams;

            uniform sampler2D SceneSampler;
            uniform sampler2D GuiSampler;
            uniform sampler2D FireSampler;

            layout(location = 0) in vec2 texCoord;
            layout(location = 0) out vec4 fragColor;

            const mat3 REC709_TO_REC2020 = mat3(
                0.6274039, 0.0690973, 0.0163914,
                0.3292830, 0.9195404, 0.0880133,
                0.0433131, 0.0113623, 0.8955953
            );

            const mat3 REC2020_TO_REC709 = mat3(
                 1.6604910, -0.1245505, -0.0181508,
                -0.5876411,  1.1328999, -0.1005789,
                -0.0728499, -0.0083494,  1.1187297
            );

            const vec3 LUMA_2020 = vec3(0.2627, 0.6780, 0.0593);

            vec3 srgbToLinear(vec3 c) {
                c = clamp(c, vec3(0.0), vec3(1.0));
                vec3 lo = c / 12.92;
                vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
                return mix(lo, hi, step(vec3(0.04045), c));
            }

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

            vec3 hash33(vec3 p3) {
                p3 = fract(p3 * vec3(0.1031, 0.1030, 0.0973));
                p3 += dot(p3, p3.yxz + 33.33);
                return fract((p3.xxy + p3.yxx) * p3.zyx);
            }

            vec3 sampleSceneBlurred(vec2 uv, vec2 ts) {
                vec3 sum = texture(SceneSampler, uv).rgb * 0.18;
                const vec2 dirs[6] = vec2[6](
                    vec2( 1.0,  0.0),
                    vec2( 0.5,  0.8660254),
                    vec2(-0.5,  0.8660254),
                    vec2(-1.0,  0.0),
                    vec2(-0.5, -0.8660254),
                    vec2( 0.5, -0.8660254)
                );
                for (int i = 0; i < 6; i++) {
                    sum += texture(SceneSampler, uv + dirs[i] * ts * 3.5).rgb * 0.085;
                    sum += texture(SceneSampler, uv + vec2(-dirs[i].y, dirs[i].x) * ts * 7.5).rgb * 0.0516667;
                }
                return sum;
            }

            // Subtle optical highlight halo ONLY for genuine bright emissives / sun (> 0.72 linear)
            vec3 sampleHighThresholdGlow(vec2 uv, vec2 ts) {
                vec3 glow = vec3(0.0);
                const vec2 offs[8] = vec2[8](
                    vec2( 1.0,  0.0), vec2(-1.0,  0.0), vec2( 0.0,  1.0), vec2( 0.0, -1.0),
                    vec2( 0.707,  0.707), vec2(-0.707,  0.707), vec2( 0.707, -0.707), vec2(-0.707, -0.707)
                );
                for (int i = 0; i < 8; i++) {
                    vec3 s1 = srgbToLinear(texture(SceneSampler, clamp(uv + offs[i] * ts * 4.5, vec2(0.001), vec2(0.999))).rgb);
                    vec3 s2 = srgbToLinear(texture(SceneSampler, clamp(uv + offs[i] * ts * 10.5, vec2(0.001), vec2(0.999))).rgb);
                    vec3 c1 = max(REC709_TO_REC2020 * s1, vec3(0.0));
                    vec3 c2 = max(REC709_TO_REC2020 * s2, vec3(0.0));
                    float y1 = dot(c1, LUMA_2020);
                    float y2 = dot(c2, LUMA_2020);
                    glow += c1 * smoothstep(0.72, 0.99, y1) * 0.075;
                    glow += c2 * smoothstep(0.78, 0.99, y2) * 0.045;
                }
                return glow;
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

            """ + HdrPatternGlsl.FUNCTIONS + """
            void main() {
                bool hasWorld   = hdrParams.Flags.x > 0.5;
                bool hasGui     = hdrParams.Flags.y > 0.5;
                bool isLin2020  = hdrParams.Flags.z > 0.5;
                bool menuBlur   = hdrParams.Flags.w > 0.5;

                float peakNits       = hdrParams.Luminance.x;
                float paperWhiteNits = hdrParams.Luminance.y;
                float uiNits         = hdrParams.Luminance.z;
                float sdrExpansion   = hdrParams.Luminance.w;

                float ditherStr  = hdrParams.DitherDebug.x;
                int debugView    = int(hdrParams.DitherDebug.y + 0.5);
                bool hdrEnabled  = hdrParams.DitherDebug.z > 0.5;
                float frameIdx   = hdrParams.DitherDebug.w;
                vec2 ts          = hdrParams.TexelSize.xy;

                vec3 rawScene = menuBlur
                    ? sampleSceneBlurred(texCoord, ts)
                    : texture(SceneSampler, texCoord).rgb;

                if (any(isnan(rawScene)) || any(isinf(rawScene))) {
                    rawScene = vec3(0.0);
                }

                vec3 sceneNits;
                vec3 sdrRefNits; // What plain SDR would show here; never above SDR white
                if (hasWorld && isLin2020) {
                    sceneNits = max(rawScene, vec3(0.0)) * 100.0;
                    vec3 r709 = clamp(REC2020_TO_REC709 * (sceneNits / max(paperWhiteNits, 80.0)), vec3(0.0), vec3(1.0));
                    sdrRefNits = max(REC709_TO_REC2020 * r709, vec3(0.0)) * paperWhiteNits;
                    if (!hdrEnabled) sceneNits = sdrRefNits;
                } else {
                    vec3 lin709 = srgbToLinear(rawScene);
                    vec3 lin2020 = max(REC709_TO_REC2020 * lin709, vec3(0.0));
                    float baseNits = hasWorld ? paperWhiteNits : uiNits;
                    sdrRefNits = lin2020 * baseNits;

                    if (hasWorld && hdrEnabled) {
                        float Y = dot(lin2020, LUMA_2020);
                        // 1. Cinema OLED/Mini-LED dark-room shadow toe (deep rich shadows, never lifted grey)
                        float toe = (Y * Y) / (Y + 0.012);
                        float Ytoe = mix(toe, Y, smoothstep(0.0, 0.14, Y));
                        vec3 graded = (Y > 1e-5) ? (lin2020 * (Ytoe / Y)) : vec3(0.0);

                        // 2. Inverse-tonemap highlight expansion: shadows and midtones stay at the SDR white
                        //    anchor, then brightness rises smoothly from mid-luma up to peakNits, plus a
                        //    boost for incandescent emissives (lava, fire, sunset: high R over B).
                        float peakRatio = max(peakNits / max(paperWhiteNits, 80.0), 1.0);
                        float h = smoothstep(0.35, 1.0, Ytoe);
                        float fireHi = smoothstep(0.55, 0.92, graded.r) * smoothstep(0.25, 0.70, graded.r - graded.b * 1.4);
                        float hiMask = max(h * h, fireHi * 0.85);
                        float expStrength = clamp(sdrExpansion * 0.85, 0.0, 1.0);
                        float expBoost = mix(1.0, mix(1.0, peakRatio, expStrength), hiMask);

                        // Gentle wide-gamut Rec.2020 spectral purity on genuine incandescent warm fire/lava highlights
                        float warmth = clamp((graded.r - graded.b) * 1.6, 0.0, 1.0) * smoothstep(0.45, 0.95, graded.r);
                        graded = mix(graded, max(graded + vec3(0.18, -0.02, -0.05) * max(Ytoe, graded.r * 0.4), vec3(0.0)), warmth * 0.65);

                        sceneNits = graded * baseNits * expBoost;

                        // 3. Whisper-soft high-threshold optical HDR glow on blazing light sources
                        if (!menuBlur) {
                            // Scaled by remaining headroom so it blends into the peak instead of clipping it flat
                            float headroom = clamp(1.0 - max(sceneNits.r, max(sceneNits.g, sceneNits.b)) / peakNits, 0.0, 1.0);
                            sceneNits += sampleHighThresholdGlow(texCoord, ts) * paperWhiteNits * 0.45 * headroom;
                        }
                    } else {
                        // Clean 1:1 SDR-in-PQ reference (Title screen or F8 SDR toggle)
                        sceneNits = sdrRefNits;
                    }
                }

                // First-person fire overlay: premultiplied linear Rec.2020, 1.0 == 100 nits
                if (hdrParams.Overlay.x > 0.5) {
                    vec4 fire = texture(FireSampler, texCoord);
                    sceneNits = sceneNits * (1.0 - fire.a) + fire.rgb * 100.0;
                    vec3 fire709 = clamp(REC2020_TO_REC709 * (fire.rgb * 100.0 / paperWhiteNits), vec3(0.0), vec3(1.0));
                    sdrRefNits = sdrRefNits * (1.0 - fire.a) + max(REC709_TO_REC2020 * fire709, vec3(0.0)) * paperWhiteNits;
                }

                // Hue-preserving ceiling at peakNits
                float maxC = max(sceneNits.r, max(sceneNits.g, sceneNits.b));
                if (maxC > peakNits) {
                    sceneNits *= (peakNits / maxC);
                }

                // Debug views (F10)
                if (hasWorld && debugView == 1) {
                    float Y = dot(sceneNits, LUMA_2020);
                    sceneNits = max(REC709_TO_REC2020 * srgbToLinear(heatmapColor(Y)), vec3(0.0)) * max(uiNits, 220.0);
                } else if (hasWorld && debugView == 2) {
                    float Y = dot(sceneNits, LUMA_2020);
                    vec3 r709 = REC2020_TO_REC709 * sceneNits;
                    float min709 = min(r709.r, min(r709.g, r709.b));
                    float grey = clamp(Y / (paperWhiteNits * 1.4), 0.0, 1.0) * 120.0;
                    if (Y > 1.0 && min709 < -0.008 * Y) {
                        float exc = clamp((-min709 / Y) * 5.0, 0.0, 1.0);
                        sceneNits = mix(vec3(grey), vec3(420.0, 60.0, 360.0), exc);
                    } else {
                        sceneNits = vec3(grey);
                    }
                } else if (hasWorld && debugView == 3) {
                    if (abs(texCoord.x - 0.5) < ts.x * 1.5) {
                        sceneNits = vec3(max(paperWhiteNits * 1.4, 320.0));
                    } else if (texCoord.x < 0.5) {
                        sceneNits = min(sdrRefNits, vec3(paperWhiteNits));
                    }
                } else if (hasWorld && debugView == 4) {
                    sceneNits = calibrationPattern(texCoord, hdrParams.TexelSize.zw, paperWhiteNits, peakNits);
                    if (!hdrEnabled) {
                        // F8: show what SDR can reach - every bar above SDR white collapses into it
                        vec3 r709 = clamp(REC2020_TO_REC709 * (sceneNits / paperWhiteNits), vec3(0.0), vec3(1.0));
                        sceneNits = max(REC709_TO_REC2020 * r709, vec3(0.0)) * paperWhiteNits;
                    }
                }

                // Composite isolated 2D GUI/HUD in linear Rec.2020 at comfortable uiNits
                vec3 outNits = sceneNits;
                if (hasGui) {
                    vec4 gui = texture(GuiSampler, texCoord);
                    float a = clamp(gui.a, 0.0, 1.0);
                    float maxGui = max(gui.r, max(gui.g, gui.b));
                    if (!hdrEnabled && !isLin2020 && debugView == 0) {
                        // F8 reference: blend the premultiplied HUD in sRGB space exactly like vanilla does
                        vec3 srgb = rawScene * (1.0 - a) + gui.rgb;
                        outNits = max(REC709_TO_REC2020 * srgbToLinear(srgb), vec3(0.0)) * paperWhiteNits;
                    } else if (a > 0.0005) {
                        vec3 guiSrgb = clamp(gui.rgb / a, vec3(0.0), vec3(1.0));
                        vec3 guiLin2020 = max(REC709_TO_REC2020 * srgbToLinear(guiSrgb), vec3(0.0));
                        outNits = sceneNits * (1.0 - a) + (guiLin2020 * uiNits) * a;
                    } else if (maxGui > 0.0005) {
                        vec3 guiLin2020 = max(REC709_TO_REC2020 * srgbToLinear(gui.rgb), vec3(0.0));
                        outNits = sceneNits + guiLin2020 * uiNits;
                    }
                }

                // PATTERN bars are absolute levels, so they ignore a peak configured below 1000
                float ceilNits = (hasWorld && debugView == 4) ? max(peakNits, 1000.0) : peakNits;
                outNits = clamp(outNits, vec3(0.0), vec3(ceilNits));
                vec3 pq = linearNitsToPQ(outNits);

                // Independent per-channel TPDF 10-bit dithering
                if (ditherStr > 0.001) {
                    vec3 seed1 = vec3(gl_FragCoord.xy, frameIdx);
                    vec3 seed2 = vec3(gl_FragCoord.xy + vec2(37.0, 91.0), frameIdx + 19.0);
                    vec3 tri = (hash33(seed1) - hash33(seed2)) * (1.0 / 1023.0) * ditherStr;
                    pq = clamp(pq + tri, vec3(0.0), vec3(1.0));
                }

                fragColor = vec4(pq, 1.0);
            }
            """;
}
