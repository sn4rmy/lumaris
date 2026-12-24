package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.particle.ParticleIds;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(QuadParticleRenderState.class)
abstract class QuadParticleRenderStateMixin {
	/** The second int is the light, after the colour. */
	@ModifyVariable(method = "add", at = @At("HEAD"), argsOnly = true, ordinal = 1)
	private int lumaris$ids(int light) {
		return ParticleIds.encode(light);
	}
}
