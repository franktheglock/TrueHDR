package com.truehdr.mixin;

import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.truehdr.render.HdrPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.function.Supplier;

/**
 * Ensures MainTarget's color texture remains GL_RGBA16F across window resizes,
 * because GameRenderer.resize() calls RenderTarget.resize() -> RenderTarget.createBuffers()
 * rather than MainTarget.allocateColorAttachment().
 */
@Mixin(RenderTarget.class)
public abstract class MixinRenderTarget {
    @Redirect(
            method = "createBuffers(II)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;"
            )
    )
    private GpuTexture truehdr$createBuffersHdrMainColor(
            GpuDevice device,
            Supplier<String> labelSupplier,
            int usage,
            GpuFormat format,
            int width,
            int height,
            int depthOrLayers,
            int mipLevels
    ) {
        if (((Object) this) instanceof MainTarget && format == GpuFormat.RGBA8_UNORM) {
            HdrPipeline.allocatingMainColor = true;
            try {
                return device.createTexture(labelSupplier, usage, format, width, height, depthOrLayers, mipLevels);
            } finally {
                HdrPipeline.allocatingMainColor = false;
            }
        }
        return device.createTexture(labelSupplier, usage, format, width, height, depthOrLayers, mipLevels);
    }
}
