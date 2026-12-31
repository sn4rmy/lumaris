package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import net.minecraft.client.renderer.entity.LightningBoltRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leaves out the game's lightning bolts when a pack hides them (docs/FORMAT.md, hide). The flash and the thunder are not drawn here and stay. */
@Mixin(LightningBoltRenderer.class)
abstract class LightningBoltRendererMixin {
	@Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/LightningBoltRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
		at = @At("HEAD"), cancellable = true)
	private void lumaris$hideBolt(CallbackInfo ci) {
		if (LumarisRenderer.hides("lightning")) {
			ci.cancel();
		}
	}
}
