package io.github.sn4rmy.lumaris.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The models the pack drew from a feature frame (the level's in the world slot, the hand's in the hand slot) are skipped here. */
@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
abstract class PreparedFrameMixin {
	@Inject(method = "executeSolid", at = @At("HEAD"))
	private void lumaris$beginSolid(RenderPass renderPass, CallbackInfo ci) {
		EntityCapture.beginSolid((FeatureRenderDispatcher.PreparedFrame) (Object) this);
	}

	@Inject(method = "executeSolid", at = @At("RETURN"))
	private void lumaris$endSolid(RenderPass renderPass, CallbackInfo ci) {
		EntityCapture.endPhase();
	}

	@Inject(method = "executeTranslucent", at = @At("HEAD"))
	private void lumaris$beginTranslucent(RenderPass renderPass, CallbackInfo ci) {
		EntityCapture.beginTranslucent((FeatureRenderDispatcher.PreparedFrame) (Object) this);
	}

	@Inject(method = "executeTranslucent", at = @At("RETURN"))
	private void lumaris$endTranslucent(RenderPass renderPass, CallbackInfo ci) {
		EntityCapture.endPhase();
	}

	/** With the game's improved transparency all translucent phases of a collection are the same one: it is recorded only once. */
	@Inject(
		method = "executePhase(Lnet/minecraft/client/renderer/feature/phase/FeatureRenderPhase;Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Lcom/mojang/renderpearl/api/commands/RenderPass;)V",
		at = @At("HEAD"),
		cancellable = true
	)
	private void lumaris$recordOnce(FeatureRenderPhase<?> phase, FeatureFrameContext context, RenderPass renderPass, CallbackInfo ci) {
		if (EntityCapture.recorded(phase)) {
			ci.cancel();
		}
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void lumaris$close(CallbackInfo ci) {
		EntityCapture.closeFrame((FeatureRenderDispatcher.PreparedFrame) (Object) this);
	}
}
