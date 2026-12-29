package io.github.sn4rmy.lumaris.bench;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** No benchmark mixin is applied without -Dlumaris.bench, those for {@link FrameTrace} only with -Dlumaris.bench.frames, names of passes only with -Dlumaris.bench.labels. */
public final class BenchMixinPlugin implements IMixinConfigPlugin {
	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return System.getProperty("lumaris.bench") != null && (FrameTrace.active() || !mixinClassName.contains(".Trace"))
			&& (Boolean.getBoolean("lumaris.bench.labels") || !mixinClassName.contains(".Label"));
	}

	@Override
	public void onLoad(String mixinPackage) {
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
