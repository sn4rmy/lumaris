package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.vk.WorldVoxels;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Chunk meshes without the darker sides of blocks, for packs that light the faces themselves ({@code directional_shade}). */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	private static final CardinalLighting EVEN = new CardinalLighting(1.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F);

	@Inject(method = "setBlocksDirty", at = @At("HEAD"))
	private void lumaris$block(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
		WorldVoxels world = LumarisRenderer.voxels();
		if (world != null) {
			world.dirty(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
		}
	}

	@Inject(method = "onChunkLoaded", at = @At("TAIL"))
	private void lumaris$load(ChunkPos pos, CallbackInfo ci) {
		WorldVoxels world = LumarisRenderer.voxels();
		if (world != null) {
			world.column(pos.x(), pos.z());
		}
	}

	@Inject(method = "unload", at = @At("HEAD"))
	private void lumaris$unload(LevelChunk chunk, CallbackInfo ci) {
		WorldVoxels world = LumarisRenderer.voxels();
		if (world != null) {
			world.column(chunk.getPos().x(), chunk.getPos().z());
		}
	}

	@Inject(method = "cardinalLighting", at = @At("HEAD"), cancellable = true)
	private void lumaris$evenFaces(CallbackInfoReturnable<CardinalLighting> cir) {
		if (!LumarisRenderer.shadesFacesByDirection()) {
			cir.setReturnValue(EVEN);
		}
	}
}
