package io.github.sn4rmy.lumaris.compat.sodium.mixin;

import io.github.sn4rmy.lumaris.compat.sodium.SodiumSectionMeshes;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells the ray tracing scene which sections have another mesh. */
@Mixin(value = RenderRegion.class, remap = false)
abstract class RenderRegionMixin {
	@Inject(method = {"setSectionRenderState", "clearSectionRenderState"}, at = @At("RETURN"))
	private void lumaris$sectionChanged(CallbackInfo ci, @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) int index) {
		SodiumSectionMeshes.changed((RenderRegion) (Object) this, index);
	}
}
