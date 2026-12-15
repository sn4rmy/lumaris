package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.sn4rmy.refract.RefractRenderer;
import io.github.sn4rmy.refract.perf.GpuProfiler;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Skips the game's opaque and translucent terrain when the pack draws them this frame (world mode), and times the opaque one otherwise. */
@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsToRenderMixin {
	@Inject(method = "renderGroup", at = @At("HEAD"), cancellable = true)
	private void refract$opaque(
		ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, boolean wireframe, boolean hasWaterMask, CallbackInfo ci
	) {
		if (group == ChunkSectionLayerGroup.OPAQUE) {
			if (RefractRenderer.packDrewTerrain()) {
				ci.cancel();
				return;
			}
			GpuProfiler.markGame(renderPass, GpuProfiler.TERRAIN);
		} else if (group == ChunkSectionLayerGroup.TRANSLUCENT && RefractRenderer.packTakesTranslucentTerrain()) {
			ci.cancel();
		}
	}

	@Inject(method = "renderGroup", at = @At("RETURN"))
	private void refract$terrainDone(
		ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, boolean wireframe, boolean hasWaterMask, CallbackInfo ci
	) {
		if (group == ChunkSectionLayerGroup.OPAQUE) {
			GpuProfiler.markGame(renderPass, GpuProfiler.TERRAIN_END);
		}
	}
}
