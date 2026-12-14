package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(VulkanGpuSampler.class)
public interface VulkanGpuSamplerAccessor {
	@Accessor("vkSampler")
	long refract$vkSampler();
}
