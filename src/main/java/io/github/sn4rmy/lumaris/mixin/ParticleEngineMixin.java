package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.sn4rmy.lumaris.particle.NewParticles;
import io.github.sn4rmy.lumaris.particle.ParticleKind;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers what kind each particle is and which ones are new (docs/FORMAT.md, particle_groups and world_particles). */
@Mixin(ParticleEngine.class)
abstract class ParticleEngineMixin {
	@ModifyExpressionValue(method = "createParticle", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/particle/ParticleEngine;makeParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;"))
	private @Nullable Particle lumaris$kind(@Nullable Particle particle, @Local(argsOnly = true) ParticleOptions options) {
		if (particle != null) {
			ParticleKind kind = (ParticleKind) particle;
			kind.lumaris$type(options.getType());
			if (options instanceof BlockParticleOption block) {
				kind.lumaris$block(block.getState());
			}
		}
		return particle;
	}

	/** Both places where {@code add} queues it: with a limit on its kind and without. */
	@Inject(method = "add", at = @At(value = "INVOKE", target = "Ljava/util/Queue;add(Ljava/lang/Object;)Z"), require = 2)
	private void lumaris$born(Particle particle, CallbackInfo ci) {
		NewParticles.born(particle);
	}

	@Inject(method = "clearParticles", at = @At("HEAD"))
	private void lumaris$clear(CallbackInfo ci) {
		NewParticles.clear();
	}
}
