package io.github.sn4rmy.lumaris.mixin;

import io.github.sn4rmy.lumaris.LumarisRenderer;
import io.github.sn4rmy.lumaris.vk.WorldVoxels;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientChunkCache.class)
abstract class ClientChunkCacheMixin {
	@Inject(method = "onLightUpdate", at = @At("HEAD"))
	private void lumaris$light(LightLayer layer, SectionPos pos, CallbackInfo ci) {
		WorldVoxels world = LumarisRenderer.voxels();
		if (world != null) {
			world.dirty(pos.x(), pos.y(), pos.z());
		}
	}
}
