package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.particle.ParticleKind;
import net.minecraft.core.particles.ParticleTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The trail a firework's spark leaves does not go through {@code createParticle}. */
@Mixin(targets = "net.minecraft.client.particle.FireworkParticles$SparkParticle")
abstract class SparkParticleMixin {
	@Inject(method = "<init>", at = @At("RETURN"))
	private void lumaris$spark(CallbackInfo ci) {
		((ParticleKind) this).lumaris$type(ParticleTypes.FIREWORK);
	}
}
