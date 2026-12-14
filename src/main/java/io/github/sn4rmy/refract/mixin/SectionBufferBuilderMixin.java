package io.github.sn4rmy.refract.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import io.github.sn4rmy.refract.terrain.BlockIds;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Writes the block id into bytes 24..27 of each 32-byte terrain face. The game leaves bytes 24..31 unused; its shaders never read them.
 * Hooks the face allocation in every {@code addQuad}: the game's own and the one Fabric API's renderer (Indigo) adds, which meshes
 * all blocks when it is present. The priority makes this apply after Indigo, so its method exists by then.
 */
@Mixin(value = SectionBufferBuilder.class, priority = 1100)
abstract class SectionBufferBuilderMixin {
	private static final int BLOCK_ID_OFFSET = 24;

	@WrapOperation(
		method = {
			"addQuad(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V",
			"addQuad(Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadView;FFFIIJ)V"
		},
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;reserve(I)J")
	)
	private long refract$writeBlockId(ByteBufferBuilder buffer, int faceSize, Operation<Long> original) {
		long face = original.call(buffer, faceSize);
		if (faceSize >= BLOCK_ID_OFFSET + 4) {
			MemoryUtil.memPutInt(face + BLOCK_ID_OFFSET, BlockIds.current());
		}
		return face;
	}
}
