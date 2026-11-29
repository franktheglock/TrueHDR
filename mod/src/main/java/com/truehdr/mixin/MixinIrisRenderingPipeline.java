package com.truehdr.mixin;

import com.truehdr.render.HdrPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents Iris's 8-bit SDR ColorSpaceConverter from clamping/converting our RGBA16F
 * MainTarget when TrueHDR is handling full Rec.2020 HDR10 presentation.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
public abstract class MixinIrisRenderingPipeline {
    @Inject(method = "finalizeGameRendering()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void truehdr$skipIrisSdrColorSpace(CallbackInfo ci) {
        if (HdrPipeline.get().isHdrEffectivelyActive()) {
            ci.cancel();
        }
    }
}
