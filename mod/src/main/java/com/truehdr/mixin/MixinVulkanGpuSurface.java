package com.truehdr.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import com.truehdr.nativebridge.WindowsDisplayState;
import com.truehdr.render.HdrPipeline;
import com.truehdr.render.VulkanHdrPipeline;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.IntBuffer;

/**
 * Upgrades Minecraft 26.3's native Vulkan swapchain to true HDR10:
 *  - Selects VK_FORMAT_A2B10G10R10_UNORM_PACK32 + VK_COLOR_SPACE_HDR10_ST2084_EXT while Windows has
 *    the window's monitor in HDR mode, re-selecting on every configure (HDR toggle, monitor change)
 *  - Passes HDR10 colorSpace to vkCreateSwapchainKHR
 *  - Applies SMPTE ST.2086 + MaxCLL/MaxFALL HDR10 metadata via vkSetHdrMetadataEXT
 *  - Composites World + GUI into 10-bit PQ Rec.2020 right before VulkanGpuSurface blits to the swapchain!
 */
@Mixin(VulkanGpuSurface.class)
public abstract class MixinVulkanGpuSurface {
    @Shadow
    @Final
    private VulkanDevice device;

    @Shadow
    @Final
    private long surface;

    @Shadow
    @Final
    @Mutable
    private int swapchainImageFormat;

    @Shadow
    private long swapchain;

    @Shadow
    private int swapchainWidth;

    @Shadow
    private int swapchainHeight;

    @Unique
    private int truehdr$swapchainColorSpace = KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;

    @Unique
    private boolean truehdr$isHdr10Swapchain = false;

    /** Whether the current format was chosen with HDR10 allowed (Windows HDR on, or its state unknown). */
    @Unique
    private boolean truehdr$hdrAllowed = false;

    @Shadow
    public abstract VkSurfaceFormatKHR pickSwapchainSurfaceFormat(VkSurfaceFormatKHR.Buffer availableFormats);

    /** Runs before the constructor's first format pick, so that pick already knows the window's monitor. */
    @ModifyArg(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/sdl/SDLVulkan;SDL_Vulkan_CreateSurface(JLorg/lwjgl/vulkan/VkInstance;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)Z"
            ),
            index = 0
    )
    private long truehdr$trackWindow(long sdlWindow) {
        int props = SDLVideo.SDL_GetWindowProperties(sdlWindow);
        long hwnd = SDLProperties.SDL_GetPointerProperty(props, SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
        WindowsDisplayState.startPolling(hwnd);
        WindowsDisplayState.refresh();
        return sdlWindow;
    }

    @Unique
    private static boolean truehdr$windowsAllowsHdr() {
        WindowsDisplayState.Info info = WindowsDisplayState.latest();
        return info == null || info.hdrActive();
    }

    /** Re-picks the format for the monitor and Windows HDR state at the time of (re)configuration. */
    @Inject(method = "configure", at = @At("HEAD"))
    private void truehdr$reselectFormat(GpuSurface.Configuration config, CallbackInfo ci) {
        WindowsDisplayState.refresh();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDevice gpu = this.device.vkDevice().getPhysicalDevice();
            IntBuffer count = stack.callocInt(1);
            int rc = KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, this.surface, count, null);
            if (rc != VK10.VK_SUCCESS || count.get(0) <= 0) return; // Keep the current format
            try (VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(count.get(0))) {
                rc = KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, this.surface, count, formats);
                if (rc != VK10.VK_SUCCESS && rc != VK10.VK_INCOMPLETE) return;
                formats.limit(Math.min(formats.capacity(), count.get(0)));
                this.swapchainImageFormat = this.pickSwapchainSurfaceFormat(formats).format();
                VulkanHdrPipeline.get().onVulkanSurfaceCreated(this.device, this.truehdr$isHdr10Swapchain,
                        this.swapchainImageFormat, this.truehdr$swapchainColorSpace);
            }
        }
    }

    /** Minecraft reconfigures a suboptimal surface at the next frame boundary. */
    @Inject(method = "isSuboptimal", at = @At("HEAD"), cancellable = true)
    private void truehdr$reconfigureOnHdrToggle(CallbackInfoReturnable<Boolean> cir) {
        if (this.swapchain != 0L
                && VulkanHdrPipeline.swapchainColorspaceEnabled
                && this.truehdr$hdrAllowed != truehdr$windowsAllowsHdr()) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "pickSwapchainSurfaceFormat", at = @At("HEAD"), cancellable = true)
    private void truehdr$pickHdr10SurfaceFormat(
            VkSurfaceFormatKHR.Buffer availableFormats,
            CallbackInfoReturnable<VkSurfaceFormatKHR> cir
    ) {
        this.truehdr$hdrAllowed = truehdr$windowsAllowsHdr();
        if (VulkanHdrPipeline.swapchainColorspaceEnabled && this.truehdr$hdrAllowed) {
            for (int i = 0; i < availableFormats.remaining(); i++) {
                VkSurfaceFormatKHR fmt = availableFormats.get(i);
                if (fmt.format() == VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32
                        && fmt.colorSpace() == EXTSwapchainColorspace.VK_COLOR_SPACE_HDR10_ST2084_EXT) {
                    this.truehdr$swapchainColorSpace = EXTSwapchainColorspace.VK_COLOR_SPACE_HDR10_ST2084_EXT;
                    this.truehdr$isHdr10Swapchain = true;
                    VulkanHdrPipeline.get().onVulkanSurfaceCreated(this.device, true, fmt.format(), fmt.colorSpace());
                    cir.setReturnValue(fmt);
                    return;
                }
            }
        }
        this.truehdr$swapchainColorSpace = KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
        this.truehdr$isHdr10Swapchain = false;
        if (this.swapchainImageFormat == 0) { // Constructor pick; configure() reports the real SDR format
            VulkanHdrPipeline.get().onVulkanSurfaceCreated(this.device, false, 0, KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
        }
    }

    @Redirect(
            method = "configure",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;imageColorSpace(I)Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;"
            )
    )
    private VkSwapchainCreateInfoKHR truehdr$setSwapchainColorSpace(VkSwapchainCreateInfoKHR info, int ignoredDefault) {
        return info.imageColorSpace(this.truehdr$swapchainColorSpace);
    }

    @Inject(method = "configure", at = @At("TAIL"))
    private void truehdr$afterConfigure(GpuSurface.Configuration config, CallbackInfo ci) {
        if (this.swapchain != 0L) {
            VulkanHdrPipeline.get().onSwapchainConfigured(this.device, this.swapchain, this.swapchainWidth, this.swapchainHeight,
                    config.presentMode().name());
        }
    }

    @ModifyVariable(method = "blitFromTexture", at = @At("HEAD"), argsOnly = true)
    private GpuTextureView truehdr$compositeBeforeBlit(GpuTextureView textureView) {
        if (this.truehdr$isHdr10Swapchain) {
            return HdrPipeline.get().onVulkanSurfaceBlit(textureView, this.swapchainWidth, this.swapchainHeight);
        }
        return textureView;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void truehdr$onClose(CallbackInfo ci) {
        WindowsDisplayState.stopPolling();
        VulkanHdrPipeline.get().onSurfaceClose();
    }
}
