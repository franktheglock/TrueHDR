package com.truehdr.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.opengl.GlSurface;
import com.truehdr.render.HdrPipeline;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GlSurface.class)
public abstract class MixinGlSurface {
    @Shadow
    @Final
    private long windowHandle;

    @Shadow
    private int swapchainWidth;

    @Shadow
    private int swapchainHeight;

    @Inject(method = "configure", at = @At("TAIL"))
    private void truehdr$onConfigure(GpuSurface.Configuration config, CallbackInfo ci) {
        boolean vsync = config.presentMode() == GpuSurface.PresentMode.FIFO;
        HdrPipeline.get().onSurfaceConfigure(this.windowHandle, config.width(), config.height(), vsync);
    }

    @Inject(method = "blitFromTexture", at = @At("HEAD"), cancellable = true)
    private void truehdr$onBlit(CommandEncoderBackend encoder, GpuTextureView textureView, CallbackInfo ci) {
        if (HdrPipeline.get().onSurfaceBlit(textureView, this.swapchainWidth, this.swapchainHeight)) {
            ci.cancel();
        }
    }

    @Inject(method = "present", at = @At("HEAD"), cancellable = true)
    private void truehdr$onPresent(CallbackInfo ci) {
        if (HdrPipeline.get().onSurfacePresent()) {
            ci.cancel();
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void truehdr$onClose(CallbackInfo ci) {
        HdrPipeline.get().onSurfaceClose();
    }
}
