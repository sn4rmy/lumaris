package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import io.github.sn4rmy.lumaris.terrain.TerrainCapture;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void lumaris$beginLevel(CallbackInfo ci) {
		LumarisRenderer.beginLevel();
	}

	/** Captures the level projection as actually used (with view bobbing and nausea applied) and applies the pack's jitter, if any. */
	@WrapOperation(
		method = "renderLevel",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;")
	)
	private GpuBufferSlice lumaris$captureProjection(ProjectionMatrixBuffer buffer, Matrix4f projection, Operation<GpuBufferSlice> original) {
		return original.call(buffer, LumarisRenderer.captureProjection(projection));
	}

	/**
	 * With a pack active, behave as if a vanilla post effect were applied: the hand then gets its own depth buffer that is merged into
	 * the main one afterwards, instead of the main depth being cleared before the hand is drawn. Keeps scene_depth valid.
	 */
	@ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z"))
	private boolean lumaris$keepSceneDepth(boolean noPostEffects) {
		return noPostEffects && !LumarisRenderer.isActive();
	}

	/** World mode: the game's order-independent transparency would composite onto the overlay in ways a pack cannot undo. */
	@ModifyReturnValue(method = "useImprovedTransparency", at = @At("RETURN"))
	private boolean lumaris$noOitInWorldMode(boolean original) {
		return original && !LumarisRenderer.disablesImprovedTransparency();
	}

	/** The hand slot: the hand's models are prepared and the game is about to draw them. The pack draws the opaque ones first. */
	@WrapOperation(
		method = "renderItemInHand",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;")
	)
	private FeatureRenderDispatcher.PreparedFrame lumaris$handSlot(FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage,
		Operation<FeatureRenderDispatcher.PreparedFrame> original) {
		FeatureRenderDispatcher.PreparedFrame frame = original.call(dispatcher, storage);
		LumarisRenderer.beforeHand(frame);
		return frame;
	}

	/** With a hand program, first-person hands and held items carry the player's entity id (docs/FORMAT.md §4.6–4.8). */
	@WrapOperation(
		method = "renderItemInHand",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V")
	)
	private void lumaris$tagHand(FirstPersonHandsAndItemsRenderer renderer, float partialTicks, PoseStack poseStack, SubmitNodeCollector collector,
		PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state, Operation<Void> original) {
		if (!EntityTags.active() || !LumarisRenderer.drawsHand() || playerState.avatarRenderState == null) {
			original.call(renderer, partialTicks, poseStack, collector, playerState, state);
			return;
		}
		EntityTags.beginEntity(playerState.avatarRenderState.entityType, LumarisRenderer.handTakes());
		try {
			original.call(renderer, partialTicks, poseStack, collector, playerState, state);
		} finally {
			EntityTags.end();
		}
	}

	@Inject(method = "render", at = @At("HEAD"))
	private void lumaris$frameStart(CallbackInfo ci) {
		GpuProfiler.beginFrame();
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void lumaris$frameEnd(CallbackInfo ci) {
		// normally already done right after the pack ran
		TerrainCapture.runDeferredUpload();
		GpuProfiler.endFrame();
	}

	/** Before the world icon, the entity outlines and the post effects: they work on the finished image, which with a pack is the pack's. */
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;tryTakeScreenshotIfNeeded()V"))
	private void lumaris$runPack(CallbackInfo ci) {
		LumarisRenderer.renderFrame();
	}
}
