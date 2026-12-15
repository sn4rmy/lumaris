package io.github.sn4rmy.refract.mixin;

import io.github.sn4rmy.refract.entity.EntityPipelines.Takes;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.entity.EntityPipelines;
import io.github.sn4rmy.refract.entity.EntityTags;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.geometry.ItemQuads;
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
			&& EntityPipelines.taken(((RenderTypeAccessor) renderType).refract$nonOitPipeline(), EntityTags.takes())) {
			return EntityTags.encodeOverlay(overlayCoords);
		}
		return overlayCoords;
	}

	/**
	 * Item quads without glint use the item cutout (solid quads) or translucent pipeline; both parts share the overlay, so it carries the
	 * id only when the pack draws every part (the game's item shader reads the overlay texture at these coordinates).
	 */
	@ModifyVariable(method = "submitItem", at = @At("HEAD"), argsOnly = true, ordinal = 1)
	private int refract$tagItem(int overlayCoords, @Local(argsOnly = true) ItemStackRenderState.FoilType foilType,
		@Local(argsOnly = true) ItemQuads quads) {
		Takes takes = EntityTags.takes();
		if (EntityTags.active() && EntityTags.current() != 0 && foilType == ItemStackRenderState.FoilType.NONE
			&& (quads.solid().isEmpty() || takes.opaque()) && (quads.translucent().isEmpty() || takes.translucent())) {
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
