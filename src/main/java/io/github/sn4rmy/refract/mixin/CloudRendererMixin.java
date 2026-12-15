package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.game.GameCapture;
import io.github.sn4rmy.refract.pack.PackDefinition.GameCategory;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.CloudRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records the clouds for the pack's clouds program (docs/FORMAT.md §4.9). */
@Mixin(CloudRenderer.class)
abstract class CloudRendererMixin {
	@Inject(method = "render(Lnet/minecraft/client/CloudStatus;Lcom/mojang/renderpearl/api/commands/RenderPass;)V", at = @At("HEAD"), cancellable = true)
	private void refract$recordClouds(CloudStatus status, RenderPass renderPass, CallbackInfo ci) {
		if (!GameCapture.recording() && RefractRenderer.drawsGame(GameCategory.CLOUDS)) {
			GameCapture.record(GameCategory.CLOUDS, renderPass, false, pass -> ((CloudRenderer) (Object) this).render(status, pass));
			ci.cancel();
		}
	}
}
