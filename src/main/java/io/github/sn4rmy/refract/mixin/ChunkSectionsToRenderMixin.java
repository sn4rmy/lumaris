package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.sn4rmy.refract.perf.GpuProfiler;
import io.github.sn4rmy.refract.terrain.TerrainCapture;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers the opaque terrain draw of the frame so a pack's terrain pass can draw the same sections. */
@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsToRenderMixin {
	@Inject(method = "renderGroup", at = @At("HEAD"))
	private void refract$capture(
		ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas,
		ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures, boolean wireframe, boolean hasWaterMask, CallbackInfo ci
	) {
		if (group == ChunkSectionLayerGroup.OPAQUE) {
			TerrainCapture.capture((ChunkSectionsToRender) (Object) this, sampler, atlas);
			GpuProfiler.markGame(renderPass, GpuProfiler.TERRAIN);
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
