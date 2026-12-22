package io.github.sn4rmy.lumaris.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The sprite's pixels, kept by the game while its atlas lives: the average colour and the shape of a block come from them (terrain.BlockColours, BlockShapes). */
@Mixin(SpriteContents.class)
public interface SpriteContentsAccessor {
	@Accessor("originalImage")
	NativeImage lumaris$originalImage();
}
