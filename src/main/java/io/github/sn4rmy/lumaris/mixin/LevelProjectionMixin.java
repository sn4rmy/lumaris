package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Captures the level projection as actually used (with view bobbing and nausea applied) and applies the pack's jitter, if any. Sodium
 * wraps the same call to remember the matrix it draws terrain with; the priority puts this wrap outside, so Sodium sees the jitter.
 */
@Mixin(value = GameRenderer.class, priority = 1100)
abstract class LevelProjectionMixin {
	@WrapOperation(
		method = "renderLevel",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;")
	)
	private GpuBufferSlice lumaris$captureProjection(ProjectionMatrixBuffer buffer, Matrix4f projection, Operation<GpuBufferSlice> original) {
		return original.call(buffer, LumarisRenderer.captureProjection(projection));
	}
}
