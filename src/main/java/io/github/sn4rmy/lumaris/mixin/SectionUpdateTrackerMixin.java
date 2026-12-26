package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.terrain.UnseenSections;
import net.minecraft.client.SectionUpdateTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionUpdateTracker.class)
abstract class SectionUpdateTrackerMixin {
	@Inject(method = "setDirty", at = @At("HEAD"))
	private void lumaris$changed(int sectionX, int sectionY, int sectionZ, boolean playerChanged, CallbackInfo ci) {
		UnseenSections.changed(sectionX, sectionZ);
	}
}
