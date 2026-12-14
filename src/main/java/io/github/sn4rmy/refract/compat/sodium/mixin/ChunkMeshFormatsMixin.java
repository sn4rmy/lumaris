package io.github.sn4rmy.refract.compat.sodium.mixin;

import io.github.sn4rmy.refract.compat.sodium.ExtendedChunkVertex;
import io.github.sn4rmy.refract.compat.sodium.SodiumTerrain;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sodium's chunk meshes carry Refract's extra vertex data while a pack draws terrain (see {@link ExtendedChunkVertex}). */
@Mixin(ChunkMeshFormats.class)
abstract class ChunkMeshFormatsMixin {
	@Inject(method = "getCurrent", at = @At("HEAD"), cancellable = true)
	private static void refract$extendedFormat(CallbackInfoReturnable<ChunkVertexType> cir) {
		if (SodiumTerrain.extendedLatched()) {
			cir.setReturnValue(ExtendedChunkVertex.INSTANCE);
		}
	}
}
