package io.github.sn4rmy.lumaris.bench.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.sn4rmy.lumaris.bench.FrameTrace;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GpuProfiler.class, remap = false)
abstract class TraceGpuMixin {
	@Inject(method = "add", at = @At("TAIL"))
	private static void lumaris$trace(Map<String, Long> at, String name, String from, String to, CallbackInfo ci, @Local double millis) {
		FrameTrace.INSTANCE.gpu(name, millis);
	}
}
