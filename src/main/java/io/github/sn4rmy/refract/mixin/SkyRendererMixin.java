package io.github.sn4rmy.refract.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.refract.RefractRenderer;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.world.level.MoonPhase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tilts the path of the sun, the moon and the stars for packs with {@code sun_tilt} (docs/FORMAT.md §2). */
@Mixin(SkyRenderer.class)
abstract class SkyRendererMixin {
	@Inject(method = "renderSunMoonAndStars", at = @At(value = "INVOKE",
		target = "Lcom/mojang/blaze3d/vertex/PoseStack;rotateDegrees(Lcom/mojang/math/Axis;F)V", ordinal = 0, shift = At.Shift.AFTER))
	private void refract$tiltSun(RenderPass renderPass, PoseStack poseStack, float sunAngle, float moonAngle, float starAngle, MoonPhase moonPhase,
		float rainBrightness, float starBrightness, CallbackInfo ci) {
		float tilt = RefractRenderer.sunTilt();
		if (tilt != 0.0F) {
			poseStack.rotate(Axis.ZP, tilt);
		}
	}
}
