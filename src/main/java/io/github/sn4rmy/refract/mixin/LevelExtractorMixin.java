package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.refract.entity.EntityMotion;
import io.github.sn4rmy.refract.shadow.ShadowEntities;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers which entities the game extracted for the camera: the shadow pass adds the others itself (ShadowEntities). */
@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
	@Inject(method = "extractVisibleEntities", at = @At("HEAD"))
	private void refract$beginExtraction(CallbackInfo ci) {
		ShadowEntities.beginExtraction();
	}

	@WrapOperation(
		method = "extractVisibleEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;")
	)
	private EntityRenderState refract$markExtracted(LevelExtractor extractor, Entity entity, float partialTicks, Operation<EntityRenderState> original) {
		ShadowEntities.markExtracted(entity);
		EntityRenderState state = original.call(extractor, entity, partialTicks);
		EntityMotion.extracted(state, entity);
		return state;
	}
}
