package io.github.sn4rmy.lumaris.bench.mixin;

import io.github.sn4rmy.lumaris.bench.Still;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The sun moves on during a series of still pictures, to look at its shadows alone. */
@Mixin(SkyRenderer.class)
abstract class SkyRendererMixin {
	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void lumaris$moveSun(CallbackInfo info, @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) SkyRenderState state) {
		state.sunAngle += Still.sunMoved();
		state.moonAngle += Still.sunMoved();
	}
}
