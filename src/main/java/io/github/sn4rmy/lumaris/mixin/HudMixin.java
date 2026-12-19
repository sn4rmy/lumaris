package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Leaves the dark corners in dark places to a pack that hides them. The red warning at the world border stays. */
@Mixin(Hud.class)
abstract class HudMixin {
	@ModifyExpressionValue(method = "extractVignette", at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/Hud;vignetteBrightness:F"))
	private float lumaris$hideVignette(float brightness) {
		return LumarisRenderer.hides("vignette") ? 0.0F : brightness;
	}
}
