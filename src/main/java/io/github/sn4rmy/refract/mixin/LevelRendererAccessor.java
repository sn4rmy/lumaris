package io.github.sn4rmy.refract.mixin;

import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LevelRenderer.class)
public interface LevelRendererAccessor {
	@Accessor("viewArea")
	@Nullable ViewArea refract$viewArea();

	@Accessor("sectionRenderDispatcher")
	@Nullable SectionRenderDispatcher refract$sectionRenderDispatcher();

	/** The sampler the game draws terrain with (filtering and anisotropy from the video options); created in the main pass. */
	@Accessor("chunkLayerSampler")
	@Nullable GpuSampler refract$chunkLayerSampler();

	/** Goes through Refract's own change of the result; see RefractRenderer#gameSkyVisible. */
	@Invoker("shouldRenderSky")
	boolean refract$shouldRenderSky();
}
