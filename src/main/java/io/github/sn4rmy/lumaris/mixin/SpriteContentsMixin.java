package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.vk.MaterialMaps;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sprites remember their animation, which only the atlas knows otherwise. */
@Mixin(SpriteContents.class)
public class SpriteContentsMixin implements MaterialMaps.Animated {
	@Unique
	private SpriteContents.@Nullable AnimationState lumaris$animation;

	@Inject(method = "createAnimationState", at = @At("RETURN"))
	private void lumaris$remember(CallbackInfoReturnable<SpriteContents.AnimationState> info) {
		this.lumaris$animation = info.getReturnValue();
	}

	@Override
	public SpriteContents.@Nullable AnimationState lumaris$animation() {
		return this.lumaris$animation;
	}
}
