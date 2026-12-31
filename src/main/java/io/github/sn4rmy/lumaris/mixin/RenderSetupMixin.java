package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.lumaris.vk.MaterialMaps;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The names of the textures that models are drawn with, to find their material maps. */
@Mixin(RenderSetup.class)
public class RenderSetupMixin {
	@WrapOperation(method = "prepareTextures", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/texture/TextureManager;getTexture(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/TextureHandle;"))
	private TextureHandle lumaris$name(TextureManager textures, Identifier name, Operation<TextureHandle> original) {
		TextureHandle texture = original.call(textures, name);
		MaterialMaps.name(texture.textureView(), name);
		return texture;
	}
}
