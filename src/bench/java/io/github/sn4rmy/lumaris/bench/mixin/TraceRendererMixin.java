package io.github.sn4rmy.lumaris.bench.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.sn4rmy.lumaris.LumarisRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.util.profiling.Profiler;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = LumarisRenderer.class, remap = false)
abstract class TraceRendererMixin {
	@WrapMethod(method = "beforeLevelFeatures")
	private static void lumaris$features(LevelRenderer renderer, FeatureRenderDispatcher dispatcher, Operation<Void> original) {
		try (var zone = Profiler.get().zone("L:unseen models")) {
			original.call(renderer, dispatcher);
		}
	}

	@WrapMethod(method = "beforeMainPass")
	private static void lumaris$world(LevelRenderer renderer, Operation<Void> original) {
		try (var zone = Profiler.get().zone("L:world slot")) {
			original.call(renderer);
		}
	}

	@WrapMethod(method = "beforeHand")
	private static void lumaris$hand(FeatureRenderDispatcher.PreparedFrame features, Operation<Void> original) {
		try (var zone = Profiler.get().zone("L:hand slot")) {
			original.call(features);
		}
	}

	@WrapMethod(method = "renderFrame")
	private static void lumaris$post(GameRenderer renderer, Operation<Void> original) {
		try (var zone = Profiler.get().zone("L:post slot")) {
			original.call(renderer);
		}
	}
}
