package com.truehdr.mixin;

import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.truehdr.render.HdrPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.function.Supplier;

/**
 * Flags MainTarget color attachment allocation so MixinGlDevice backs it with a
 * true GL_RGBA16F 16-bit floating-point GPU texture while keeping RenderPearl's
 * frontend metadata compatible with all vanilla and mod RenderPipelines.
 */
@Mixin(MainTarget.class)
public abstract class MixinMainTarget {
    @Redirect(
            method = "allocateColorAttachment",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;"
            )
    )
    private GpuTexture truehdr$allocateHdrMainColor(
            GpuDevice device,
            Supplier<String> labelSupplier,
            int usage,
            GpuFormat format,
            int width,
            int height,
            int depthOrLayers,
            int mipLevels
    ) {
        if (format == GpuFormat.RGBA8_UNORM) {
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
