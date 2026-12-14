package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.refract.entity.EntityCapture;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Particles draw without PreparedRenderType; they stay with the game, so they are left out while Refract records. */
@Mixin(QuadParticleFeatureRenderer.class)
abstract class QuadParticleFeatureRendererMixin {
	@Inject(method = "executeGroup", at = @At("HEAD"), cancellable = true)
	private void refract$notWhileRecording(FeatureFrameContext context, OitStage stage, RenderPass renderPass, int groupIndex,
		List<QuadParticleFeatureRenderer.Submit> submits, boolean strictlyOrdered, CallbackInfo ci) {
		if (EntityCapture.recording()) {
			ci.cancel();
		}
	}
}
