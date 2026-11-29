package com.truehdr.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.truehdr.render.HdrPipeline;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(GuiRenderer.class)
public abstract class MixinGuiRenderer {
    @Redirect(
            method = "draw()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;mainRenderTarget()Lcom/mojang/blaze3d/pipeline/RenderTarget;"
            )
    )
    private RenderTarget truehdr$redirectGuiTarget(GameRenderer gameRenderer) {
        return HdrPipeline.get().getGuiRenderTarget(gameRenderer.mainRenderTarget());
    }
}
