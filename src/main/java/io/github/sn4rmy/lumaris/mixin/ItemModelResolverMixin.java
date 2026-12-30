package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.sn4rmy.lumaris.entity.ItemOwned;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells the render state of an item which one it is. */
@Mixin(ItemModelResolver.class)
abstract class ItemModelResolverMixin {
	@Inject(method = "updateForTopItem", at = @At("HEAD"))
	private void lumaris$rememberItem(CallbackInfo ci, @Local(argsOnly = true) ItemStackRenderState output, @Local(argsOnly = true) ItemStack item) {
		((ItemOwned) output).lumaris$item(item.isEmpty() ? null : item.getItem());
	}
}
