package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sn4rmy.refract.terrain.BlockIds;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Tells {@link BlockIds} which block the section mesher is working on, so its faces get the block's id. */
@Mixin(SectionCompiler.class)
abstract class SectionCompilerMixin {
	@WrapOperation(
		method = "compile",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState refract$trackBlock(RenderSectionRegion region, BlockPos pos, Operation<BlockState> original) {
		BlockState state = original.call(region, pos);
		BlockIds.begin(state);
		return state;
	}

	@WrapOperation(
		method = "compile",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"
		)
	)
	private void refract$trackFluid(
		FluidRenderer renderer, BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output, BlockState blockState, FluidState fluidState,
		Operation<Void> original
	) {
		// a waterlogged block's fluid faces belong to the fluid
		BlockIds.begin(fluidState.createLegacyBlock());
		try {
			original.call(renderer, level, pos, output, blockState, fluidState);
		} finally {
			BlockIds.begin(blockState);
		}
	}
}
