package io.github.sn4rmy.lumaris.mixin;

import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FeatureRenderDispatcher.class)
public interface FeatureRenderDispatcherAccessor {
	@Accessor("preparedFrame")
	FeatureRenderDispatcher.PreparedFrame lumaris$preparedFrame();

	@Accessor("stagedVertexBuffer")
	StagedVertexBuffer lumaris$stagedVertexBuffer();
}
