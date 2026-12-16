package io.github.sn4rmy.refract.bench.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SpriteContents.AnimationState.class)
public interface AnimationStateAccessor {
	@Accessor("frame")
	void refract$setFrame(int frame);

	@Accessor("subFrame")
	void refract$setSubFrame(int subFrame);

	@Accessor("isDirty")
	void refract$setDirty(boolean dirty);
}
