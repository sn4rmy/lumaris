package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.entity.EntityPipelines;
import io.github.sn4rmy.refract.entity.EntityTags;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Puts the entity id into the overlay coordinates of models the pack draws, and drops the round entity shadow when a pack hides it. */
@Mixin(SubmitNodeCollection.class)
abstract class SubmitNodeCollectionMixin {
	@ModifyVariable(method = "submitModel", at = @At("HEAD"), argsOnly = true, ordinal = 1)
	private int refract$tagModel(int overlayCoords, @Local(argsOnly = true) RenderType renderType) {
		if (EntityTags.active() && EntityTags.current() != 0
			&& EntityPipelines.kindOf(((RenderTypeAccessor) renderType).refract$nonOitPipeline(), EntityTags.skins()) != null) {
			return EntityTags.encodeOverlay(overlayCoords);
		}
		return overlayCoords;
	}

	/** Solid item quads without glint use the item cutout pipeline, which the pack draws. */
	@ModifyVariable(method = "submitItem", at = @At("HEAD"), argsOnly = true, ordinal = 1)
	private int refract$tagItem(int overlayCoords, @Local(argsOnly = true) ItemStackRenderState.FoilType foilType) {
		if (EntityTags.active() && EntityTags.current() != 0 && foilType == ItemStackRenderState.FoilType.NONE) {
			return EntityTags.encodeOverlay(overlayCoords);
		}
		return overlayCoords;
	}

	@Inject(method = "submitShadow", at = @At("HEAD"), cancellable = true)
	private void refract$hideShadow(CallbackInfo ci) {
		if (RefractRenderer.hides("entity_shadows")) {
			ci.cancel();
		}
	}
}
