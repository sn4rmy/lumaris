package io.github.sn4rmy.lumaris.mixin;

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
	@Nullable ViewArea lumaris$viewArea();

	@Accessor("sectionRenderDispatcher")
	@Nullable SectionRenderDispatcher lumaris$sectionRenderDispatcher();

	/** The sampler the game draws terrain with (filtering and anisotropy from the video options); created in the main pass. */
	@Accessor("chunkLayerSampler")
	@Nullable GpuSampler lumaris$chunkLayerSampler();

	/** Goes through Lumaris's own change of the result; see LumarisRenderer#gameSkyVisible. */
	@Invoker("shouldRenderSky")
	boolean lumaris$shouldRenderSky();
}
