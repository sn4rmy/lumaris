package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanQueryPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(VulkanQueryPool.class)
public interface VulkanQueryPoolAccessor {
	@Invoker("vkQueryPool")
	long refract$vkQueryPool();
}
