package io.github.sn4rmy.lumaris.bench.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.sn4rmy.lumaris.bench.FrameTrace;
import net.minecraft.client.Minecraft;
import net.minecraft.util.profiling.ProfilerFiller;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Minecraft.class)
abstract class TraceMinecraftMixin {
	@ModifyReturnValue(method = "constructProfiler", at = @At("RETURN"))
	private ProfilerFiller lumaris$trace(ProfilerFiller original) {
		return ProfilerFiller.combine(original, FrameTrace.INSTANCE);
	}
}
