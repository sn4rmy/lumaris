package io.github.sn4rmy.refract.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.sn4rmy.refract.RefractRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Sodium leaves out sections behind the game's fog. A pack that draws the terrain has its own fog, usually a thinner one, and would show
 * holes there, so the setting does not count then unless the pack asks for it ({@code fog_culling}, docs/FORMAT.md §6.2).
 */
@Mixin(value = RenderSectionManager.class, remap = false)
abstract class RenderSectionManagerMixin {
	@ModifyExpressionValue(method = "getSearchDistance", at = @At(value = "FIELD",
		target = "Lnet/caffeinemc/mods/sodium/client/gui/SodiumOptions$PerformanceSettings;useFogOcclusion:Z"))
	private boolean refract$fogOcclusion(boolean enabled) {
		return enabled && RefractRenderer.fogHidesTerrain();
	}
}
