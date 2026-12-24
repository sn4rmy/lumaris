package io.github.sn4rmy.lumaris.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Place, speed and light of a particle, for the list of new ones. */
@Mixin(Particle.class)
public interface ParticleAccessor {
	@Accessor("x")
	double lumaris$x();

	@Accessor("y")
	double lumaris$y();

	@Accessor("z")
	double lumaris$z();

	@Accessor("xd")
	double lumaris$xd();

	@Accessor("yd")
	double lumaris$yd();

	@Accessor("zd")
	double lumaris$zd();

	@Invoker("getLightCoords")
	int lumaris$light(float partialTick);
}
