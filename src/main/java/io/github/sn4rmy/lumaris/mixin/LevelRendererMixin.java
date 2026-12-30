package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.RenderScale;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import io.github.sn4rmy.lumaris.entity.EntityCapture;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.game.BlockOutlines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.BlockBreakingRenderState;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import io.github.sn4rmy.lumaris.terrain.TerrainCapture;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The world slot of a pack and the changes to the game's main pass in world mode (docs/FORMAT.md §4.3). */
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
	@Unique
	private static final Vector4fc TRANSPARENT = new Vector4f(0.0F);

	@Inject(method = "addMainPass", at = @At("HEAD"))
	private void lumaris$captureSections(FrameGraphBuilder frame, FeatureRenderDispatcher.PreparedFrame featureFrame, GpuBufferSlice fogBuffer,
		ChunkSectionsToRender sections, boolean consistentDepthRequired, CallbackInfo ci) {
		TerrainCapture.captureSections(sections);
		EntityCapture.captureFrame(featureFrame);
	}

	/** Before the game prepares the level's models: the shadow pass's own models need the same dispatcher, one frame at a time. */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;")
	)
	private FeatureRenderDispatcher.PreparedFrame lumaris$collectShadowEntities(FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage,
		Operation<FeatureRenderDispatcher.PreparedFrame> original) {
		LumarisRenderer.beforeLevelFeatures((LevelRenderer) (Object) this, dispatcher);
		return original.call(dispatcher, storage);
	}

	/** Outlines go on top of the finished picture, so they keep the window's size when the world is drawn smaller. */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/PostChain;addToFrame(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;IILnet/minecraft/client/renderer/PostChain$TargetBundle;)V")
	)
	private void lumaris$outlineSize(PostChain chain, FrameGraphBuilder frame, int width, int height, PostChain.TargetBundle targets, Operation<Void> original) {
		RenderTarget display = RenderScale.display(Minecraft.getInstance().gameRenderer);
		original.call(chain, frame, display.width, display.height, targets);
	}

	/** The pack replays this frame's translucent terrain later in the frame: the game's work on chunks waits until then (see TerrainCapture). */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;compileSections(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V")
	)
	private void lumaris$deferSectionCompile(LevelRenderer renderer, CameraRenderState camera, Operation<Void> original) {
		if (LumarisRenderer.defersChunkWork()) {
			TerrainCapture.defer(() -> original.call(renderer, camera));
		} else {
			original.call(renderer, camera);
		}
	}

	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;uploadTerrainBuffersToGpu()V")
	)
	private void lumaris$deferTerrainUpload(SectionRenderDispatcher dispatcher, Operation<Void> original) {
		if (!LumarisRenderer.defersChunkWork()) {
			original.call(dispatcher);
			return;
		}
		TerrainCapture.defer(() -> {
			dispatcher.lock();
			try {
				original.call(dispatcher);
			} finally {
				dispatcher.unlock();
			}
		});
	}

	@WrapOperation(
		method = "submitEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V")
	)
	private void lumaris$tagEntity(EntityRenderDispatcher dispatcher, EntityRenderState state, CameraRenderState camera, double x, double y, double z,
		PoseStack poseStack, SubmitNodeCollector collector, Operation<Void> original) {
		if (!EntityTags.active()) {
			original.call(dispatcher, state, camera, x, y, z, poseStack, collector);
			return;
		}
		EntityTags.beginEntity(state);
		try {
			original.call(dispatcher, state, camera, x, y, z, poseStack, collector);
		} finally {
			EntityTags.end();
		}
	}

	@WrapOperation(
		method = "submitBlockEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V")
	)
	private void lumaris$tagBlockEntity(BlockEntityRenderDispatcher dispatcher, BlockEntityRenderState state, PoseStack poseStack,
		SubmitNodeCollector collector, CameraRenderState camera, Operation<Void> original) {
		if (!EntityTags.active()) {
			original.call(dispatcher, state, poseStack, collector, camera);
			return;
		}
		EntityTags.beginBlockEntity(state);
		try {
			original.call(dispatcher, state, poseStack, collector, camera);
		} finally {
			EntityTags.end();
		}
	}

	/** Around the cracks of each block, for a pack that draws them itself: their vertices get to know the block. */
	@Inject(method = "submitBlockDestroyAnimation", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V"))
	private void lumaris$beginCracks(PoseStack poseStack, SubmitNodeCollector collector, LevelRenderState state, CallbackInfo ci,
		@Local BlockBreakingRenderState block) {
		BlockMark.begin(block.blockState(), block.blockPos());
	}

	@Inject(method = "submitBlockDestroyAnimation", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;popPose()V"))
	private void lumaris$endCracks(CallbackInfo ci) {
		BlockMark.end();
	}

	/** The pack draws the outline itself. */
	@Inject(method = "submitHitOutline", at = @At("HEAD"), cancellable = true)
	private void lumaris$takeOutline(PoseStack poseStack, SubmitNodeCollector collector, RenderType renderType, BlockOutlineRenderState state, int color,
		float width, boolean afterTerrain, CallbackInfo ci) {
		if (LumarisRenderer.takesOutline()) {
			BlockOutlines.take(poseStack, state, color, width, afterTerrain);
			ci.cancel();
		}
	}

	@ModifyReturnValue(method = "shouldRenderClouds", at = @At("RETURN"))
	private boolean lumaris$hideClouds(boolean original) {
		return original && !LumarisRenderer.hides("clouds");
	}

	/** Called inside the main pass, before its render pass is opened: everything the game prepared for the frame exists by now. */
	@Inject(method = "prepareTranslucents", at = @At("HEAD"))
	private void lumaris$worldSlot(CallbackInfo ci) {
		LumarisRenderer.beforeMainPass((LevelRenderer) (Object) this);
	}

	/** World mode: keep the depth the pack's terrain wrote, and start colour from transparent so the game's image becomes an overlay. */
	@WrapOperation(
		method = "lambda$addMainPass$0",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;")
	)
	private RenderPass lumaris$overlayMainPass(CommandEncoder encoder, Supplier<String> label, RenderPassLayout layout, GpuTextureView color,
		Optional<Vector4fc> clearColor, GpuTextureView depth, OptionalDouble clearDepth, Operation<RenderPass> original) {
		if (LumarisRenderer.overlayThisFrame()) {
			return original.call(encoder, label, layout, color, Optional.of(TRANSPARENT), depth, OptionalDouble.empty());
		}
		return original.call(encoder, label, layout, color, clearColor, depth, clearDepth);
	}

	/** World mode: the sky is not part of the overlay (it is drawn without a depth test and would cover the pack's terrain). */
	@ModifyReturnValue(method = "shouldRenderSky", at = @At("RETURN"))
	private boolean lumaris$noSkyInOverlay(boolean original) {
		return original && !LumarisRenderer.hidesGameSky();
	}
}
