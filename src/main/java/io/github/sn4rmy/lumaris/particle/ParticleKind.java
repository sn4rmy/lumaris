package io.github.sn4rmy.lumaris.particle;

import net.minecraft.core.particles.ParticleType;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/** What a particle was made as (mixin ParticleMixin): the game forgets it once the particle exists. */
public interface ParticleKind {
	/** Null for a particle that another mod added by itself. */
	@Nullable ParticleType<?> lumaris$type();

	/** The block it is a piece of. */
	@Nullable BlockState lumaris$block();

	void lumaris$type(ParticleType<?> type);

	void lumaris$block(BlockState block);
}
