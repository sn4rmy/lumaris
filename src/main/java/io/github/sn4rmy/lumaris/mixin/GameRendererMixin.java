package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.RenderScale;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
import io.github.sn4rmy.lumaris.terrain.TerrainCapture;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.GameRenderer;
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

	/**
	 * With a hand program, first-person hands and held items carry the player's entity id (docs/FORMAT.md §4.5–4.7). With hand_light the
	 * blocks in them light them, also what the game draws, such as enchanted items.
	 */
	@WrapOperation(
		method = "renderItemInHand",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V")
	)
	private void lumaris$tagHand(FirstPersonHandsAndItemsRenderer renderer, float partialTicks, PoseStack poseStack, SubmitNodeCollector collector,
		PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state, Operation<Void> original) {
		AvatarRenderState avatar = playerState.avatarRenderState;
		if (avatar == null) {
			original.call(renderer, partialTicks, poseStack, collector, playerState, state);
			return;
		}
		int light = avatar.lightCoords;
		avatar.lightCoords = LumarisRenderer.handLight(light, state.mainHandItem, state.offHandItem);
		boolean tagged = EntityTags.active() && LumarisRenderer.drawsHand();
		if (tagged) {
			EntityTags.beginEntity(avatar.entityType, LumarisRenderer.handTakes());
		}
		try {
			original.call(renderer, partialTicks, poseStack, collector, playerState, state);
		} finally {
			avatar.lightCoords = light;
			if (tagged) {
				EntityTags.end();
			}
		}
	}

	@Inject(method = "render", at = @At("HEAD"))
	private void lumaris$frameStart(CallbackInfo ci) {
		GpuProfiler.beginFrame();
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void lumaris$frameEnd(CallbackInfo ci) {
		// normally already done right after the pack ran
		TerrainCapture.runDeferred();
		GpuProfiler.endFrame();
	}

	/** Only here, not in renderLevel itself: panorama screenshots call that on their own. */
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel()V"))
	private void lumaris$beforeLevel(CallbackInfo ci) {
		LumarisRenderer.beginFrame();
		RenderScale.begin((GameRenderer) (Object) this, LumarisRenderer.upscaling());
	}

	/** Before the world icon, the entity outlines and the post effects: they work on the finished image, which with a pack is the pack's. */
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;tryTakeScreenshotIfNeeded()V"))
	private void lumaris$runPack(CallbackInfo ci) {
		LumarisRenderer.renderFrame((GameRenderer) (Object) this);
	}
}
