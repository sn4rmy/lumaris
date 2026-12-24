package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.particle.ParticleKind;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The crumbs of a block that is mined or broken do not go through {@code createParticle}. */
@Mixin(TerrainParticle.class)
abstract class TerrainParticleMixin {
	@Inject(method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;DDDDDDLnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V",
		at = @At("RETURN"))
	private void lumaris$crumb(ClientLevel level, double x, double y, double z, double xa, double ya, double za, BlockState block, BlockPos pos, CallbackInfo ci) {
		ParticleKind kind = (ParticleKind) this;
		kind.lumaris$type(ParticleTypes.BLOCK);
		kind.lumaris$block(block);
	}
}
