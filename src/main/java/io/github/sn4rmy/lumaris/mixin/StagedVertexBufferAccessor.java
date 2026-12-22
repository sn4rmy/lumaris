package io.github.sn4rmy.lumaris.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(StagedVertexBuffer.class)
public interface StagedVertexBufferAccessor {
	@Accessor("stagingBuffer")
	ByteBufferBuilder lumaris$stagingBuffer();

	@Accessor("lastBuildingDraw")
	void lumaris$setLastBuildingDraw(StagedVertexBuffer.@Nullable Draw draw);

	@Accessor("lastVertexBuilder")
	void lumaris$setLastVertexBuilder(@Nullable BufferBuilder builder);
}
