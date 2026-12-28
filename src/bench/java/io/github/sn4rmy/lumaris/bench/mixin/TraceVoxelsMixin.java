package io.github.sn4rmy.lumaris.bench.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.sn4rmy.lumaris.vk.FrameData;
import io.github.sn4rmy.lumaris.vk.WorldVoxels;
import net.minecraft.util.profiling.Profiler;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = WorldVoxels.class, remap = false)
abstract class TraceVoxelsMixin {
	@WrapMethod(method = "update")
	private void lumaris$voxels(VkCommandBuffer cmd, FrameData frame, Operation<Void> original) {
		try (var zone = Profiler.get().zone("voxels")) {
			original.call(cmd, frame);
		}
	}
}
