package com.truehdr.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.truehdr.render.HdrPipeline;
import com.truehdr.render.HdrScreenFire;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class MixinGameRenderer {
    @Shadow
    @Final
    private RenderTarget mainRenderTarget;

    @Inject(method = "render()V", at = @At("HEAD"))
    private void truehdr$onFrameBegin(CallbackInfo ci) {
        HdrPipeline.get().onFrameBegin();
    }

    @Inject(
            method = "render()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V",
                    shift = At.Shift.AFTER
            )
    )
    private void truehdr$onWorldRenderEnd(CallbackInfo ci) {
        HdrPipeline.get().onWorldRenderEnd(this.mainRenderTarget);
    }

    /** Runs after render3dHud's own screen-effect pass, while the HUD projection is still bound. */
    @Inject(
            method = "render3dHud",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/util/profiling/ProfilerFiller;pop()V")
    )
    private void truehdr$drawScreenFire(CallbackInfo ci) {
        HdrScreenFire.get().drawPending((GameRenderer) (Object) this);
    }

    @Inject(method = "processBlurEffect()V", at = @At("HEAD"), cancellable = true)
    private void truehdr$onProcessBlur(CallbackInfo ci) {
        if (HdrPipeline.get().onMenuBlurRequested()) {
            ci.cancel();
        }
    }
}
