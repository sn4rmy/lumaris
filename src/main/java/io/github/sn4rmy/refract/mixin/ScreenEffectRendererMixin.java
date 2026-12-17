package io.github.sn4rmy.refract.mixin;

import io.github.sn4rmy.refract.RefractRenderer;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ScreenEffectRenderer.class)
abstract class ScreenEffectRendererMixin {
	@Inject(method = "submitWater", at = @At("HEAD"), cancellable = true)
	private static void refract$hideWater(CallbackInfo ci) {
		if (RefractRenderer.hides("water_overlay")) {
			ci.cancel();
		}
	}
}
