package com.truehdr.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanDebug;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import com.truehdr.render.VulkanHdrPipeline;
import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Set;

/**
 * Enables VK_EXT_swapchain_colorspace on Minecraft's VulkanInstance when supported,
 * unlocking native VK_COLOR_SPACE_HDR10_ST2084_EXT swapchains without any native DLL!
 */
@Mixin(VulkanInstance.class)
public abstract class MixinVulkanInstance {
    private static final Logger TRUEHDR_LOGGER = LoggerFactory.getLogger("TrueHDR");

    @Redirect(
            method = "<init>(IZZ)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanDebug;create(IZLjava/util/Set;Ljava/util/Set;)Lcom/mojang/renderpearl/backend/vulkan/VulkanDebug;"
            )
    )
    private VulkanDebug truehdr$enableSwapchainColorspaceExt(
            int debugVerbosity,
            boolean enableDebug,
            Set<String> supportedExtensions,
            Set<String> enabledExtensions
    ) {
        if (supportedExtensions.contains(EXTSwapchainColorspace.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME)) {
            enabledExtensions.add(EXTSwapchainColorspace.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME);
            VulkanHdrPipeline.swapchainColorspaceEnabled = true;
            TRUEHDR_LOGGER.info("[TrueHDR/Vulkan] Enabled instance extension {}",
                    EXTSwapchainColorspace.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME);
        } else {
            VulkanHdrPipeline.swapchainColorspaceEnabled = false;
            TRUEHDR_LOGGER.warn("[TrueHDR/Vulkan] Instance does not support VK_EXT_swapchain_colorspace.");
        }
        return VulkanDebug.create(debugVerbosity, enableDebug, supportedExtensions, enabledExtensions);
    }
}
