package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The block id hook of {@link SectionBufferBuilderMixin} in the private {@code addQuad} that Fabric API's renderer (Indigo) adds and that
 * meshes all blocks when Indigo is active. Applied only then ({@link io.github.sn4rmy.lumaris.LumarisMixinPlugin}); the priority makes it apply after Indigo, so the
 * method exists by then. Not required: if a Fabric API update changes the method, the plugin sees the missing hook and packs that need
 * terrain refuse to load with a reason, instead of the game not starting or blocks getting random ids.
 */
@Mixin(value = SectionBufferBuilder.class, priority = 1100)
abstract class IndigoSectionBufferBuilderMixin {
	@WrapOperation(
		method = "addQuad(Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadView;FFFIIJ)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;reserve(I)J"),
		require = 0
	)
	private long lumaris$writeBlockIdIndigo(ByteBufferBuilder buffer, int faceSize, Operation<Long> original) {
		return BlockIds.writeInto(original.call(buffer, faceSize), faceSize);
	}
}
