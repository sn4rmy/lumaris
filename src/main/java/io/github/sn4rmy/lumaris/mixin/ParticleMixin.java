package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.particle.ParticleKind;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Particle.class)
abstract class ParticleMixin implements ParticleKind {
	@Unique
	private @Nullable ParticleType<?> lumaris$type;
	@Unique
	private @Nullable BlockState lumaris$block;

	@Override
	public @Nullable ParticleType<?> lumaris$type() {
		return this.lumaris$type;
	}

	@Override
	public @Nullable BlockState lumaris$block() {
		return this.lumaris$block;
	}

	@Override
	public void lumaris$type(ParticleType<?> type) {
		this.lumaris$type = type;
	}

	@Override
	public void lumaris$block(BlockState block) {
		this.lumaris$block = block;
	}
}
