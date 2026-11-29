package com.truehdrdemo.mixin;

import com.truehdrdemo.Director;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import net.minecraft.client.Camera;

@Mixin(Camera.class)
public abstract class MixinCamera {
    @Shadow protected abstract void setRotation(float yRot, float xRot);
    @Shadow protected abstract void setPosition(double x, double y, double z);

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void demo$align(float pt, CallbackInfo ci) {
        if (Director.camActive) {
            setRotation(Director.yaw, Director.pitch);
            setPosition(Director.cx, Director.cy, Director.cz);
        }
    }

    @Inject(method = "calculateFov", at = @At("HEAD"), cancellable = true)
    private void demo$fov(float pt, CallbackInfoReturnable<Float> cir) {
        if (Director.camActive) cir.setReturnValue(Director.fov);
    }
}
