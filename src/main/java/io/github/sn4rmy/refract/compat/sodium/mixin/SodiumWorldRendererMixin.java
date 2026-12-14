package io.github.sn4rmy.refract.compat.sodium.mixin;

import io.github.sn4rmy.refract.compat.sodium.SodiumTerrain;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sodium creates its chunk renderer, builder and buffers here; this is the only safe moment to switch the vertex format. */
@Mixin(SodiumWorldRenderer.class)
abstract class SodiumWorldRendererMixin {
	@Inject(method = "initRenderer", at = @At("HEAD"))
	private void refract$latchVertexFormat(CallbackInfo ci) {
		SodiumTerrain.onRendererInit();
	}
}
