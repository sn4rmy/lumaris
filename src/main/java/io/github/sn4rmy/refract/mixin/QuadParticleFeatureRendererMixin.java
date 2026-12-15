package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.entity.EntityCapture;
import io.github.sn4rmy.refract.game.GameCapture;
import io.github.sn4rmy.refract.pack.PackDefinition.GameCategory;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Particles draw without PreparedRenderType: they are left out while Refract records models, and recorded for the pack's particles
 * program when it has one (docs/FORMAT.md §4.9).
 */
@Mixin(QuadParticleFeatureRenderer.class)
abstract class QuadParticleFeatureRendererMixin {
	@Inject(method = "executeGroup", at = @At("HEAD"), cancellable = true)
	private void refract$notWhileRecording(FeatureFrameContext context, OitStage stage, RenderPass renderPass, int groupIndex,
		List<QuadParticleFeatureRenderer.Submit> submits, boolean strictlyOrdered, CallbackInfo ci) {
		if (EntityCapture.recording()) {
			ci.cancel();
		} else if (!GameCapture.recording() && RefractRenderer.drawsGame(GameCategory.PARTICLES)) {
			GameCapture.record(GameCategory.PARTICLES, renderPass, false,
				pass -> ((QuadParticleFeatureRenderer) (Object) this).executeGroup(context, stage, pass, groupIndex, submits, strictlyOrdered));
			ci.cancel();
		}
	}
}
