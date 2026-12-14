package io.github.sn4rmy.refract.mixin;

import io.github.sn4rmy.refract.RefractRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WeatherEffectRenderer.class)
abstract class WeatherEffectRendererMixin {
	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void refract$hideWeather(CallbackInfo ci) {
		if (RefractRenderer.hides("weather")) {
			ci.cancel();
		}
	}
}
