package io.github.sn4rmy.lumaris.mixin;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionOcclusionGraph.class)
public interface SectionOcclusionGraphAccessor {
	/** Sections of loaded chunks with nothing but air. */
	@Accessor("emptySections")
	LongOpenHashSet lumaris$emptySections();

	/** Chunks whose sections may be drawn, by ChunkPos.pack. */
	@Accessor("loadedChunks")
	LongOpenHashSet lumaris$loadedChunks();
}
