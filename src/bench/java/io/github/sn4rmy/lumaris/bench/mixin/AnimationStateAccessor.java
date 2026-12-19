package io.github.sn4rmy.lumaris.bench.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SpriteContents.AnimationState.class)
public interface AnimationStateAccessor {
	@Accessor("frame")
	void lumaris$setFrame(int frame);

	@Accessor("subFrame")
	void lumaris$setSubFrame(int subFrame);

	@Accessor("isDirty")
	void lumaris$setDirty(boolean dirty);
}
