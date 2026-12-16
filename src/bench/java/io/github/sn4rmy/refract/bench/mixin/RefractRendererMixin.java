package io.github.sn4rmy.refract.bench.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.bench.Still;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** The time the pack's shaders see stands still for a screenshot. */
@Mixin(value = RefractRenderer.class, remap = false)
public abstract class RefractRendererMixin {
	@Shadow
	private static long startNanos;
	@Shadow
	private static int frameIndex;

	@WrapOperation(method = "updateFrameData", at = @At(value = "INVOKE", target = "Ljava/lang/System;nanoTime()J"))
	private static long refract$stillTime(Operation<Long> original) {
		Still.frameIndex = frameIndex;
		return Still.active() ? startNanos + Still.PACK_NANOS : original.call();
	}
}
