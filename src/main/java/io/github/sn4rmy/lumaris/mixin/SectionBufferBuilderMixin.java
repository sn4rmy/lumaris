package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Writes the block id into bytes 24..27 of each 32-byte terrain face. The game leaves bytes 24..31 unused; its shaders never read them.
 * Hooks the face allocation in the game's own {@code addQuad}: with Fabric API it meshes only fluids, Indigo's method the rest
 * ({@link IndigoSectionBufferBuilderMixin}).
 */
@Mixin(SectionBufferBuilder.class)
abstract class SectionBufferBuilderMixin {
	@WrapOperation(
		method = "addQuad(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;reserve(I)J")
	)
	private long lumaris$writeBlockId(ByteBufferBuilder buffer, int faceSize, Operation<Long> original) {
		return BlockIds.writeInto(original.call(buffer, faceSize), faceSize);
	}
}
