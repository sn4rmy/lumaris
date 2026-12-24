package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.lumaris.particle.ParticleIds;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Leaves out the particles the pack hides and gives the others' quads their ids. */
@Mixin(QuadParticleGroup.class)
abstract class QuadParticleGroupMixin {
	@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/particle/SingleQuadParticle;extract(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lnet/minecraft/client/Camera;F)V"))
	private void lumaris$extract(SingleQuadParticle particle, QuadParticleRenderState state, Camera camera, float partialTick, Operation<Void> original) {
		if (ParticleIds.begin(particle)) {
			try {
				original.call(particle, state, camera, partialTick);
			} finally {
				ParticleIds.end();
			}
		}
	}
}
