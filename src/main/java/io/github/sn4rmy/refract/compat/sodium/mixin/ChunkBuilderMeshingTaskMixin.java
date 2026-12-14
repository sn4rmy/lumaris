package io.github.sn4rmy.refract.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.refract.terrain.BlockIds;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.FluidRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Tells {@link BlockIds} which block Sodium's mesher is working on, so the extended vertices get the block's id. */
@Mixin(ChunkBuilderMeshingTask.class)
abstract class ChunkBuilderMeshingTaskMixin {
	@WrapOperation(
		method = "execute",
		at = @At(
			value = "INVOKE",
			target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderer;renderModel(Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V"
		)
	)
	private void refract$trackBlock(BlockRenderer renderer, BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin, Operation<Void> original) {
		BlockIds.begin(state);
		original.call(renderer, model, state, pos, origin);
	}

	@WrapOperation(
		method = "execute",
		at = @At(
			value = "INVOKE",
			target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/pipeline/FluidRenderer;render(Lnet/caffeinemc/mods/sodium/client/world/LevelSlice;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;Lnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/TranslucentGeometryCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V"
		)
	)
	private void refract$trackFluid(
		FluidRenderer renderer, LevelSlice level, BlockState blockState, FluidState fluidState, BlockPos pos, BlockPos offset,
		TranslucentGeometryCollector collector, ChunkBuildBuffers buffers, Operation<Void> original
	) {
		// a waterlogged block's fluid faces belong to the fluid
		BlockIds.begin(fluidState.createLegacyBlock());
		original.call(renderer, level, blockState, fluidState, pos, offset, collector, buffers);
	}
}
