package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.github.sn4rmy.refract.RefractRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.refract.entity.EntityTags;
import io.github.sn4rmy.refract.perf.GpuProfiler;
import io.github.sn4rmy.refract.terrain.TerrainCapture;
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
	private void refract$beginLevel(CallbackInfo ci) {
		RefractRenderer.beginLevel();
	}

	/** Captures the level projection as actually used (with view bobbing and nausea applied) and applies the pack's jitter, if any. */
	@WrapOperation(
		method = "renderLevel",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;")
	)
	private GpuBufferSlice refract$captureProjection(ProjectionMatrixBuffer buffer, Matrix4f projection, Operation<GpuBufferSlice> original) {
		return original.call(buffer, RefractRenderer.captureProjection(projection));
	}

	/**
	 * With a pack active, behave as if a vanilla post effect were applied: the hand then gets its own depth buffer that is merged into
	 * the main one afterwards, instead of the main depth being cleared before the hand is drawn. Keeps scene_depth valid.
	 */
	@ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z"))
	private boolean refract$keepSceneDepth(boolean noPostEffects) {
		return noPostEffects && !RefractRenderer.isActive();
	}

	/** World mode: the game's order-independent transparency would composite onto the overlay in ways a pack cannot undo. */
	@ModifyReturnValue(method = "useImprovedTransparency", at = @At("RETURN"))
	private boolean refract$noOitInWorldMode(boolean original) {
		return original && !RefractRenderer.disablesImprovedTransparency();
	}

	/** The hand slot: the hand's models are prepared and the game is about to draw them. The pack draws the opaque ones first. */
	@WrapOperation(
		method = "renderItemInHand",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;")
	)
	private FeatureRenderDispatcher.PreparedFrame refract$handSlot(FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage,
		Operation<FeatureRenderDispatcher.PreparedFrame> original) {
		FeatureRenderDispatcher.PreparedFrame frame = original.call(dispatcher, storage);
		RefractRenderer.beforeHand(frame);
		return frame;
	}

	/** With a hand program, first-person hands and held items carry the player's entity id (docs/FORMAT.md §4.6–4.8). */
	@WrapOperation(
		method = "renderItemInHand",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V")
	)
	private void refract$tagHand(FirstPersonHandsAndItemsRenderer renderer, float partialTicks, PoseStack poseStack, SubmitNodeCollector collector,
		PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state, Operation<Void> original) {
		if (!EntityTags.active() || !RefractRenderer.drawsHand() || playerState.avatarRenderState == null) {
			original.call(renderer, partialTicks, poseStack, collector, playerState, state);
			return;
		}
		EntityTags.beginEntity(playerState.avatarRenderState.entityType, RefractRenderer.handTakes());
		try {
			original.call(renderer, partialTicks, poseStack, collector, playerState, state);
		} finally {
			EntityTags.end();
		}
	}

	@Inject(method = "render", at = @At("HEAD"))
	private void refract$frameStart(CallbackInfo ci) {
		GpuProfiler.beginFrame();
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void refract$frameEnd(CallbackInfo ci) {
		// normally already done right after the pack ran
		TerrainCapture.runDeferredUpload();
		GpuProfiler.endFrame();
	}

	/** Before the world icon, the entity outlines and the post effects: they work on the finished image, which with a pack is the pack's. */
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;tryTakeScreenshotIfNeeded()V"))
	private void refract$runPack(CallbackInfo ci) {
		RefractRenderer.renderFrame();
	}
}
