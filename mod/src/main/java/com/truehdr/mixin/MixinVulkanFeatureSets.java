package com.truehdr.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.lwjgl.vulkan.EXTHdrMetadata;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Registers VK_EXT_hdr_metadata as an optional Vulkan device feature set so
 * Minecraft's VulkanBackend enables it automatically on HDR-capable GPUs.
 */
@Mixin(VulkanFeatureSets.class)
public abstract class MixinVulkanFeatureSets {
    private static final FeatureSet TRUEHDR_HDR_METADATA_FEATURESET = new FeatureSet(
            "truehdr_hdr_metadata",
            Set.of(EXTHdrMetadata.VK_EXT_HDR_METADATA_EXTENSION_NAME),
            Set.of()
    );

    @Inject(method = "optionalFeatureSets", at = @At("RETURN"), cancellable = true)
    private static void truehdr$addHdrMetadataFeatureSet(CallbackInfoReturnable<Set<FeatureSet>> cir) {
        Set<FeatureSet> updated = new ObjectOpenHashSet<>(cir.getReturnValue());
        updated.add(TRUEHDR_HDR_METADATA_FEATURESET);
        cir.setReturnValue(updated);
    }
}
