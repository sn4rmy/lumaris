package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.perf.GpuProfiler;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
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
		return original && !RefractRenderer.worldMode();
	}

	@Inject(method = "render", at = @At("HEAD"))
	private void refract$frameStart(CallbackInfo ci) {
		GpuProfiler.beginFrame();
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void refract$frameEnd(CallbackInfo ci) {
		GpuProfiler.endFrame();
	}

	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V", shift = At.Shift.AFTER))
	private void refract$runPack(CallbackInfo ci) {
		RefractRenderer.renderFrame();
	}
}
