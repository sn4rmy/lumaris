package io.github.sn4rmy.lumaris.bench.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanDebug;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.vk.PackRuntime;
import io.github.sn4rmy.lumaris.vk.VkBridge;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Names the passes of a pack for GPU debuggers; the game writes labels only with --renderDebugLabels. */
@Mixin(value = PackRuntime.class, remap = false)
abstract class LabelRuntimeMixin {
	@Inject(method = "runPass", at = @At("HEAD"))
	private void lumaris$beginLabel(VkCommandBuffer cmd, MemoryStack stack, @Coerce Object pass, FrameData frame, CallbackInfo ci) {
		String name = ((LabelPassMixin) pass).lumaris$def().name();
		lumaris$debug().beginDebugGroup(cmd, () -> name);
	}

	@Inject(method = "runPass", at = @At("RETURN"))
	private void lumaris$endLabel(VkCommandBuffer cmd, MemoryStack stack, @Coerce Object pass, FrameData frame, CallbackInfo ci) {
		lumaris$debug().endDebugGroup(cmd);
	}

	@Unique
	private static VulkanDebug lumaris$debug() {
		VulkanDevice device = VkBridge.device();
		return device.instance().debug();
	}
}
