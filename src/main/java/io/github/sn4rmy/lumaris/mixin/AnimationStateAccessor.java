package io.github.sn4rmy.lumaris.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The step an animated texture is at, for its material maps (vk.MaterialMaps). */
@Mixin(SpriteContents.AnimationState.class)
public interface AnimationStateAccessor {
	@Accessor("frame")
	int lumaris$step();
}
