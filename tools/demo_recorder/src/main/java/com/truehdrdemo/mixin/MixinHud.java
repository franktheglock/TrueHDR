package com.truehdrdemo.mixin;

import com.truehdrdemo.Director;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import net.minecraft.client.gui.Hud;

@Mixin(Hud.class)
public abstract class MixinHud {
    @Inject(method = "isHidden", at = @At("HEAD"), cancellable = true)
    private void demo$hide(CallbackInfoReturnable<Boolean> cir) { cir.setReturnValue(true); }
}
