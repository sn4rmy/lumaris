package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Lets the vertices of models be copied out of the game's buffers: the hand's motion needs last frame's ({@code vk.HandMotion}). Where this
 * does not apply, the buffers lack the flag and the hand counts as standing still.
 */
@Mixin(StagedVertexBuffer.class)
abstract class StagedVertexBufferMixin {
	@ModifyExpressionValue(method = "<init>", at = @At(value = "CONSTANT", args = "intValue=40"), require = 0)
	private static int lumaris$copyableVertices(int usage) {
		return usage | GpuBuffer.USAGE_COPY_SRC;
	}
}
