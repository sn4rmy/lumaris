package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.lumaris.entity.EntityMotion;
import io.github.sn4rmy.lumaris.shadow.ShadowEntities;
import io.github.sn4rmy.lumaris.terrain.UnseenSections;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Remembers which entities the game extracted for the camera: the shadow pass adds the others itself (ShadowEntities). The same for chunk
 * sections (UnseenSections).
 */
@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
	@Shadow
	@Final
	private LevelRenderer levelRenderer;
	@Shadow
	private @Nullable ClientLevel level;
	@Shadow
	private @Nullable SectionUpdateTracker sectionUpdateTracker;

	/** The game has just collected the sections it builds in this frame. */
	@Inject(method = "extractVisibleEntities", at = @At("HEAD"))
	private void lumaris$beginExtraction(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
		ShadowEntities.beginExtraction();
		if (this.level != null) {
			UnseenSections.schedule(this.level, this.sectionUpdateTracker, this.levelRenderer, SectionPos.of(camera.position()), output.sectionUpdateRenderStates);
		}
	}

	@WrapOperation(
		method = "extractVisibleEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;")
	)
	private EntityRenderState lumaris$markExtracted(LevelExtractor extractor, Entity entity, float partialTicks, Operation<EntityRenderState> original) {
		ShadowEntities.markExtracted(entity);
		EntityRenderState state = original.call(extractor, entity, partialTicks);
		EntityMotion.extracted(state, entity);
		return state;
	}
}
