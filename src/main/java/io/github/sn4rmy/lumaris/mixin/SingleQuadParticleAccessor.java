package io.github.sn4rmy.lumaris.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Colour and picture of a particle, for the list of new ones. */
@Mixin(SingleQuadParticle.class)
public interface SingleQuadParticleAccessor {
	@Accessor("quadSize")
	float lumaris$size();

	@Accessor("rCol")
	float lumaris$red();

	@Accessor("gCol")
	float lumaris$green();

	@Accessor("bCol")
	float lumaris$blue();

	@Accessor("alpha")
	float lumaris$alpha();

	@Invoker("getU0")
	float lumaris$u0();

	@Invoker("getU1")
	float lumaris$u1();

	@Invoker("getV0")
	float lumaris$v0();

	@Invoker("getV1")
	float lumaris$v1();

	@Invoker("getLayer")
	SingleQuadParticle.Layer lumaris$layer();
}
