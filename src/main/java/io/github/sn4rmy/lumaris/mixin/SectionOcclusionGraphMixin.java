package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.terrain.DrawnSections;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells {@link DrawnSections} about sections that became empty or stopped being it: the game builds no mesh for them. */
@Mixin(SectionOcclusionGraph.class)
abstract class SectionOcclusionGraphMixin {
	@Inject(method = "updateEmptySections", at = @At("RETURN"))
	private void lumaris$emptyChanged(LongOpenHashSet added, LongOpenHashSet removed, CallbackInfo ci) {
		DrawnSections.changed(added);
		DrawnSections.changed(removed);
	}
}
