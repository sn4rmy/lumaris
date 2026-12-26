package io.github.sn4rmy.lumaris.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.quad.FullTQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium keeps the translucent faces of a section and cuts those that cross each other, for sorting. It writes the pieces after the last
 * block of the section, so each face remembers its block.
 */
@Mixin(FullTQuad.class)
abstract class FullTQuadMixin {
	@Unique
	private int lumaris$blockId;

	@Inject(method = "<init>", at = @At("RETURN"))
	private void lumaris$rememberBlock(CallbackInfo ci) {
		this.lumaris$blockId = BlockIds.current();
	}

	@ModifyReturnValue(method = "splittingCopy", at = @At("RETURN"))
	private static FullTQuad lumaris$sameBlock(FullTQuad piece, FullTQuad quad) {
		((FullTQuadMixin) (Object) piece).lumaris$blockId = ((FullTQuadMixin) (Object) quad).lumaris$blockId;
		return piece;
	}

	@Inject(method = "writeToBuffer", at = @At("HEAD"))
	private void lumaris$writeBlock(CallbackInfo ci) {
		BlockIds.resume(this.lumaris$blockId);
	}
}
