package io.github.sn4rmy.lumaris.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.game.GameCapture;
import io.github.sn4rmy.lumaris.pack.PackDefinition.GameCategory;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hides rain and snow ({@code hide}), or records them for the pack's weather program (docs/FORMAT.md §4.9). */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherEffectRendererMixin {
	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void lumaris$hideWeather(WeatherRenderState state, RenderPass renderPass, @Nullable OitStage stage, CallbackInfo ci) {
		if (LumarisRenderer.hides("weather")) {
			ci.cancel();
		} else if (!GameCapture.recording() && LumarisRenderer.drawsGame(GameCategory.WEATHER)) {
			GameCapture.record(GameCategory.WEATHER, renderPass, false, pass -> ((WeatherEffectRenderer) (Object) this).render(state, pass, stage));
			ci.cancel();
		}
	}
}
