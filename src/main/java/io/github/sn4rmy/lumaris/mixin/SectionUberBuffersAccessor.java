package io.github.sn4rmy.lumaris.mixin;

import com.mojang.blaze3d.vertex.UberGpuBuffer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$SectionUberBuffers")
public interface SectionUberBuffersAccessor {
	@Accessor("vertexBuffer")
	UberGpuBuffer<SectionMesh> lumaris$vertexBuffer();

	@Accessor("indexBuffer")
	UberGpuBuffer<SectionMesh> lumaris$indexBuffer();
}
