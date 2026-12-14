package io.github.sn4rmy.refract.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
	/** Depth target the hand is drawn into when the game keeps the world depth ("consistent depth"). */
	@Accessor("hud3DTarget")
	RenderTarget refract$hud3DTarget();
}
