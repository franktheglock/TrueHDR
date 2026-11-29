package com.truehdrdemo.mixin;

import com.truehdrdemo.Director;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import com.mojang.blaze3d.platform.Window;

/** Renders the world at a fixed supersampled size no matter how small the window is. */
@Mixin(Window.class)
public abstract class MixinWindow {
    @Inject(method = "getWidth", at = @At("HEAD"), cancellable = true)
    private void demo$w(CallbackInfoReturnable<Integer> cir) { cir.setReturnValue(Director.RENDER_W); }

    @Inject(method = "getHeight", at = @At("HEAD"), cancellable = true)
    private void demo$h(CallbackInfoReturnable<Integer> cir) { cir.setReturnValue(Director.RENDER_H); }
}
