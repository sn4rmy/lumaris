package io.github.sn4rmy.refract.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import io.github.sn4rmy.refract.game.GameCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** While Refract records the game's draws, remembers which pipeline each compiled pipeline was made from (GameCapture). */
@Mixin(RenderSystem.class)
abstract class RenderSystemMixin {
	@Inject(method = "getCompiledPipelineNullable", at = @At("RETURN"))
	private static void refract$rememberSource(RenderPipeline pipeline, RenderPassLayout.Subpass subpass, CallbackInfoReturnable<CompiledRenderPipeline> cir) {
		CompiledRenderPipeline compiled = cir.getReturnValue();
		if (compiled != null && GameCapture.recording()) {
			GameCapture.compiled(pipeline, compiled);
		}
	}
}
