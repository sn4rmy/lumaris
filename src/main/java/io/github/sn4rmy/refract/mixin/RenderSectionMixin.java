package io.github.sn4rmy.refract.mixin;

import io.github.sn4rmy.refract.shadow.ShadowSections;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells {@link ShadowSections} which sections have something to draw. */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public class RenderSectionMixin {
	@Inject(method = "setSectionMesh", at = @At("RETURN"))
	private void refract$meshSet(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> cir) {
		ShadowSections.meshChanged((SectionRenderDispatcher.RenderSection) (Object) this);
	}

	@Inject(method = "reset", at = @At("RETURN"))
	private void refract$reset(CallbackInfo ci) {
		ShadowSections.meshChanged((SectionRenderDispatcher.RenderSection) (Object) this);
	}
}
