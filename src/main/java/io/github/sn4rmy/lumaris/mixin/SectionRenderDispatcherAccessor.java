package io.github.sn4rmy.lumaris.mixin;

import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionRenderDispatcher.class)
public interface SectionRenderDispatcherAccessor {
	/** The values are {@link SectionUberBuffersAccessor}. */
	@Accessor("chunkUberBuffers")
	Map<ChunkSectionLayer, ?> lumaris$chunkUberBuffers();
}
