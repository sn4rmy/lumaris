package io.github.sn4rmy.lumaris.bench.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.sn4rmy.lumaris.terrain.TerrainCapture;
import net.minecraft.util.profiling.Profiler;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = TerrainCapture.class, remap = false)
abstract class TraceDeferredMixin {
	@WrapMethod(method = "runDeferred")
	private static void lumaris$deferred(Operation<Void> original) {
		try (var zone = Profiler.get().zone("chunk work")) {
			original.call();
		}
	}
}
