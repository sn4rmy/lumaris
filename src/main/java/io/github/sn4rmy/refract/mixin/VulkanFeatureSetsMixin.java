package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import io.github.sn4rmy.refract.vk.GpuFeatures;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Asks the game to enable the GPU features packs can use (docs/FORMAT.md §6.5), each only where the GPU has it. */
@Mixin(VulkanFeatureSets.class)
public class VulkanFeatureSetsMixin {
	@Inject(method = "optionalFeatureSets", at = @At("RETURN"))
	private static void refract$addPackFeatures(CallbackInfoReturnable<Set<FeatureSet>> cir) {
		cir.getReturnValue().addAll(GpuFeatures.featureSets());
	}
}
