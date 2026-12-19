package io.github.sn4rmy.lumaris.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every feature draw except particles ends here: records the pack's draws in the world slot and skips them later (EntityCapture). */
@Mixin(PreparedRenderType.class)
abstract class PreparedRenderTypeMixin {
	@Inject(method = "draw", at = @At("HEAD"), cancellable = true)
	private void lumaris$capture(StagedVertexBuffer.ExecuteInfo info, RenderPass renderPass, RenderPipeline pipeline, CallbackInfo ci) {
		if (EntityCapture.intercept((PreparedRenderType) (Object) this, info, pipeline)) {
			ci.cancel();
		}
	}
}
