package io.github.sn4rmy.lumaris.mixin;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import io.github.sn4rmy.lumaris.terrain.BlockIds;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The block id hook of {@link SectionBufferBuilderMixin} in the private {@code addQuad} that Fabric API's renderer (Indigo) adds and that
 * meshes all blocks when Indigo is active. Applied only then ({@link io.github.sn4rmy.lumaris.LumarisMixinPlugin}); the priority makes it
 * apply after Indigo, so the method exists by then. Not required: if a Fabric API update changes the method, the plugin sees the missing
 * hook and packs that need terrain refuse to load with a reason, instead of the game not starting or blocks getting random ids. A plain
 * redirect, not a wrap: MixinExtras applies wraps only after every mixin of the class, too late for the plugin to see.
 */
@Mixin(value = SectionBufferBuilder.class, priority = 1100)
abstract class IndigoSectionBufferBuilderMixin {
	@Redirect(
		method = "addQuad(Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadView;FFFIIJ)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;reserve(I)J"),
		require = 0
	)
	private long lumaris$writeBlockIdIndigo(ByteBufferBuilder buffer, int faceSize) {
		return BlockIds.writeInto(buffer.reserve(faceSize), faceSize);
	}
}
