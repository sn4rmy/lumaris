package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.sn4rmy.lumaris.entity.EntityTags;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Armour carries the number of its item, like {@link ItemStackRenderStateMixin}. */
@Mixin(EquipmentLayerRenderer.class)
abstract class EquipmentLayerRendererMixin {
	private static final String LAYERS = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;"
		+ "Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;"
		+ "Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I";

	@Inject(method = LAYERS, at = @At("HEAD"))
	private void lumaris$beginArmour(CallbackInfoReturnable<Integer> cir, @Local(argsOnly = true) ItemStack item) {
		EntityTags.beginItem(item.getItem());
	}

	@Inject(method = LAYERS, at = @At("RETURN"))
	private void lumaris$endArmour(CallbackInfoReturnable<Integer> cir) {
		EntityTags.endItem();
	}
}
