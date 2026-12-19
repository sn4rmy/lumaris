package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.shadow.ShadowEntities;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** As LevelExtractorMixin, for block entities: both the game's and Sodium's extraction end up here. */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherMixin {
	@Inject(method = "tryExtractRenderState", at = @At("RETURN"))
	private void lumaris$markExtracted(BlockEntity blockEntity, float partialTicks, ModelFeatureRenderer.CrumblingOverlay breakProgress,
		boolean isGloballyRendered, CallbackInfoReturnable<BlockEntityRenderState> cir) {
		if (cir.getReturnValue() != null) {
			ShadowEntities.markExtracted(blockEntity);
		}
	}
}
