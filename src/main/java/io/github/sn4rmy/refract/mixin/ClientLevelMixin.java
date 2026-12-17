package io.github.sn4rmy.refract.mixin;

import io.github.sn4rmy.refract.RefractRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.CardinalLighting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Chunk meshes without the darker sides of blocks, for packs that light the faces themselves ({@code directional_shade}). */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	private static final CardinalLighting EVEN = new CardinalLighting(1.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F);

	@Inject(method = "cardinalLighting", at = @At("HEAD"), cancellable = true)
	private void refract$evenFaces(CallbackInfoReturnable<CardinalLighting> cir) {
		if (!RefractRenderer.shadesFacesByDirection()) {
			cir.setReturnValue(EVEN);
		}
	}
}
