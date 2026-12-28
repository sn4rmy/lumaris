package io.github.sn4rmy.lumaris.bench.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.vk.PackRuntime;
import net.minecraft.util.profiling.Profiler;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = PackRuntime.class, remap = false)
abstract class TraceRuntimeMixin {
	@WrapMethod(method = "beginFrame")
	private void lumaris$begin(VkCommandBuffer cmd, RenderTarget scene, RenderTarget hand, RenderTarget display, FrameData frame, Operation<Void> original) {
		try (var zone = Profiler.get().zone("begin")) {
			original.call(cmd, scene, hand, display, frame);
		}
	}

	@WrapMethod(method = "recordWorld")
	private void lumaris$world(VkCommandBuffer cmd, FrameData frame, Operation<Void> original) {
		try (var zone = Profiler.get().zone("record")) {
			original.call(cmd, frame);
		}
	}

	@WrapMethod(method = "recordPost")
	private void lumaris$post(VkCommandBuffer cmd, RenderTarget scene, RenderTarget display, FrameData frame, Operation<Void> original) {
		try (var zone = Profiler.get().zone("record")) {
			original.call(cmd, scene, display, frame);
		}
	}
}
