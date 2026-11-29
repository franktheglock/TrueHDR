package com.truehdr.mixin;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.opengl.GlConst;
import com.truehdr.render.HdrPipeline;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Allocates MainTarget's OpenGL backing texture as GL_RGBA16F (16-bit half-float)
 * so Iris final.fsh and world rendering store full unclamped linear Rec.2020 HDR1000
 * values without triggering RenderPearl's frontend format validation on vanilla pipelines.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice")
public abstract class MixinGlDevice {
    @Redirect(
            method = "createTexture(Ljava/lang/String;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/opengl/GlConst;toGlInternalId(Lcom/mojang/renderpearl/api/GpuFormat;)I")
    )
    private int truehdr$internalFormat(GpuFormat format) {
        if (HdrPipeline.allocatingMainColor && format == GpuFormat.RGBA8_UNORM) {
            return GL30.GL_RGBA16F;
        }
        return GlConst.toGlInternalId(format);
    }

    @Redirect(
            method = "createTexture(Ljava/lang/String;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/opengl/GlConst;toGlExternalId(Lcom/mojang/renderpearl/api/GpuFormat;)I")
    )
    private int truehdr$externalFormat(GpuFormat format) {
        if (HdrPipeline.allocatingMainColor && format == GpuFormat.RGBA8_UNORM) {
            return GL11.GL_RGBA;
        }
        return GlConst.toGlExternalId(format);
    }

    @Redirect(
            method = "createTexture(Ljava/lang/String;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/opengl/GlConst;toGlType(Lcom/mojang/renderpearl/api/GpuFormat;)I")
    )
    private int truehdr$glType(GpuFormat format) {
        if (HdrPipeline.allocatingMainColor && format == GpuFormat.RGBA8_UNORM) {
            return GL30.GL_HALF_FLOAT;
        }
        return GlConst.toGlType(format);
    }
}
