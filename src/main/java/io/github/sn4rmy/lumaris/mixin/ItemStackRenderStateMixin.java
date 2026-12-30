package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.entity.EntityTags;
import io.github.sn4rmy.lumaris.entity.ItemOwned;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.Item;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The models of an item carry its number for packs that number items. */
@Mixin(ItemStackRenderState.class)
abstract class ItemStackRenderStateMixin implements ItemOwned {
	@Unique
	private @Nullable Item lumaris$item;

	@Override
	public void lumaris$item(@Nullable Item item) {
		this.lumaris$item = item;
	}

	@Inject(method = "submit", at = @At("HEAD"))
	private void lumaris$beginItem(CallbackInfo ci) {
		EntityTags.beginItem(this.lumaris$item);
	}

	@Inject(method = "submit", at = @At("RETURN"))
	private void lumaris$endItem(CallbackInfo ci) {
		EntityTags.endItem();
	}
}
