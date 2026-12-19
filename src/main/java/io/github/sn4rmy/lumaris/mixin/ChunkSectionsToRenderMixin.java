package io.github.sn4rmy.lumaris.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.perf.GpuProfiler;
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
	private void lumaris$opaque(
		ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, boolean wireframe, boolean hasWaterMask, CallbackInfo ci
	) {
		if (group == ChunkSectionLayerGroup.OPAQUE) {
			if (LumarisRenderer.packDrewTerrain()) {
				ci.cancel();
				return;
			}
			GpuProfiler.markGame(renderPass, GpuProfiler.TERRAIN);
		} else if (group == ChunkSectionLayerGroup.TRANSLUCENT && LumarisRenderer.packTakesTranslucentTerrain()) {
			ci.cancel();
		}
	}

	@Inject(method = "renderGroup", at = @At("RETURN"))
	private void lumaris$terrainDone(
		ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, boolean wireframe, boolean hasWaterMask, CallbackInfo ci
	) {
		if (group == ChunkSectionLayerGroup.OPAQUE) {
			GpuProfiler.markGame(renderPass, GpuProfiler.TERRAIN_END);
		}
	}
}
