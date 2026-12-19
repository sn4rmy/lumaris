package io.github.sn4rmy.lumaris.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.game.GameCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Particles draw without PreparedRenderType: they are left out while Lumaris records models, and recorded for the pack's particles
 * program when it has one (docs/FORMAT.md §4.9).
 */
@Mixin(QuadParticleFeatureRenderer.class)
abstract class QuadParticleFeatureRendererMixin {
	@Inject(method = "executeGroup", at = @At("HEAD"), cancellable = true)
	private void lumaris$notWhileRecording(FeatureFrameContext context, OitStage stage, RenderPass renderPass, int groupIndex,
		List<QuadParticleFeatureRenderer.Submit> submits, boolean strictlyOrdered, CallbackInfo ci) {
		if (EntityCapture.recording()) {
			ci.cancel();
		} else if (!GameCapture.recording() && LumarisRenderer.drawsGame(GameCategory.PARTICLES)) {
			GameCapture.record(GameCategory.PARTICLES, renderPass, false,
				pass -> ((QuadParticleFeatureRenderer) (Object) this).executeGroup(context, stage, pass, groupIndex, submits, strictlyOrdered));
			ci.cancel();
		}
	}
}
