package com.truehdrdemo.mixin;

import com.truehdrdemo.Director;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import net.minecraft.client.Minecraft;

@Mixin(Minecraft.class)
public abstract class MixinMinecraft {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void demo$frame(boolean advance, CallbackInfo ci) { Director.onFrameStart(); }

    @ModifyArg(method = "runTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/DeltaTracker$Timer;advanceGameTime(J)I"))
    private long demo$clock(long real) { return Director.clockMs(real); }
}
