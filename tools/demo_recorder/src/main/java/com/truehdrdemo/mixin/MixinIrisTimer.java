package com.truehdrdemo.mixin;

import com.truehdrdemo.Director;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(targets = "net.irisshaders.iris.uniforms.SystemTimeUniforms$Timer", remap = false)
public abstract class MixinIrisTimer {
    @Shadow private float frameTimeCounter;
    @Shadow private float lastFrameTime;

    @Inject(method = "beginFrame", at = @At("HEAD"), cancellable = true)
    private void demo$time(long ns, CallbackInfo ci) {
        frameTimeCounter = (float) Director.shaderTime;
        lastFrameTime = (float) Director.lastDt;
        ci.cancel();
    }
}
