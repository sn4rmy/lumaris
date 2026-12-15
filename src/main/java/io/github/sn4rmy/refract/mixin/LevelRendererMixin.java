package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.entity.EntityCapture;
import io.github.sn4rmy.refract.entity.EntityTags;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import io.github.sn4rmy.refract.terrain.TerrainCapture;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.renderer.LevelRenderer;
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

/** The world slot of a pack and the changes to the game's main pass in world mode (docs/FORMAT.md §4.5). */
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
	@Unique
	private static final Vector4fc TRANSPARENT = new Vector4f(0.0F);

	@Inject(method = "addMainPass", at = @At("HEAD"))
	private void refract$captureSections(FrameGraphBuilder frame, FeatureRenderDispatcher.PreparedFrame featureFrame, GpuBufferSlice fogBuffer,
		ChunkSectionsToRender sections, boolean consistentDepthRequired, CallbackInfo ci) {
		TerrainCapture.captureSections(sections);
		EntityCapture.captureFrame(featureFrame);
	}

	/** Before the game prepares the level's models: the shadow pass's own models need the same dispatcher, one frame at a time. */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;")
	)
	private FeatureRenderDispatcher.PreparedFrame refract$collectShadowEntities(FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage,
		Operation<FeatureRenderDispatcher.PreparedFrame> original) {
		RefractRenderer.beforeLevelFeatures((LevelRenderer) (Object) this, dispatcher);
		return original.call(dispatcher, storage);
	}

	/** The pack replays this frame's translucent terrain later in the frame: the game's chunk upload waits until then (see TerrainCapture). */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;uploadTerrainBuffersToGpu()V")
	)
	private void refract$deferTerrainUpload(SectionRenderDispatcher dispatcher, Operation<Void> original) {
		if (!RefractRenderer.packTakesTranslucentTerrain()) {
			original.call(dispatcher);
			return;
		}
		TerrainCapture.deferUpload(() -> {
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
	private void refract$tagEntity(EntityRenderDispatcher dispatcher, EntityRenderState state, CameraRenderState camera, double x, double y, double z,
		PoseStack poseStack, SubmitNodeCollector collector, Operation<Void> original) {
		if (!EntityTags.active()) {
			original.call(dispatcher, state, camera, x, y, z, poseStack, collector);
			return;
		}
		EntityTags.beginEntity(state.entityType);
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
	private void refract$tagBlockEntity(BlockEntityRenderDispatcher dispatcher, BlockEntityRenderState state, PoseStack poseStack,
		SubmitNodeCollector collector, CameraRenderState camera, Operation<Void> original) {
		if (!EntityTags.active()) {
			original.call(dispatcher, state, poseStack, collector, camera);
			return;
		}
		EntityTags.beginBlockEntity(state.blockEntityType);
		try {
			original.call(dispatcher, state, poseStack, collector, camera);
		} finally {
			EntityTags.end();
		}
	}

	@ModifyReturnValue(method = "shouldRenderClouds", at = @At("RETURN"))
	private boolean refract$hideClouds(boolean original) {
		return original && !RefractRenderer.hides("clouds");
	}

	/** Called inside the main pass, before its render pass is opened: everything the game prepared for the frame exists by now. */
	@Inject(method = "prepareTranslucents", at = @At("HEAD"))
	private void refract$worldSlot(CallbackInfo ci) {
		RefractRenderer.beforeMainPass((LevelRenderer) (Object) this);
	}

	/** World mode: keep the depth the pack's terrain wrote, and start colour from transparent so the game's image becomes an overlay. */
	@WrapOperation(
		method = "lambda$addMainPass$0",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;")
	)
	private RenderPass refract$overlayMainPass(CommandEncoder encoder, Supplier<String> label, RenderPassLayout layout, GpuTextureView color,
		Optional<Vector4fc> clearColor, GpuTextureView depth, OptionalDouble clearDepth, Operation<RenderPass> original) {
		if (RefractRenderer.overlayThisFrame()) {
			return original.call(encoder, label, layout, color, Optional.of(TRANSPARENT), depth, OptionalDouble.empty());
		}
		return original.call(encoder, label, layout, color, clearColor, depth, clearDepth);
	}

	/** World mode: the sky is not part of the overlay (it is drawn without a depth test and would cover the pack's terrain). */
	@ModifyReturnValue(method = "shouldRenderSky", at = @At("RETURN"))
	private boolean refract$noSkyInOverlay(boolean original) {
		return original && !RefractRenderer.hidesGameSky();
	}
}
