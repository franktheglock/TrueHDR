package com.truehdrdemo.mixin;

import com.truehdrdemo.Director;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import net.minecraft.client.renderer.GameRenderer;

/** Same hook point as TrueHDR's scene copy, so this reads exactly what lands in sceneHdrTex. */
@Mixin(GameRenderer.class)
public abstract class MixinGameRenderer {
    @Shadow @Final private RenderTarget mainRenderTarget;

    @Inject(method = "render()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V", shift = At.Shift.AFTER))
    private void demo$grab(CallbackInfo ci) {
        if (mainRenderTarget.getColorTexture() instanceof GlTexture t) Director.onSceneReady(t.glId());
    }
}
