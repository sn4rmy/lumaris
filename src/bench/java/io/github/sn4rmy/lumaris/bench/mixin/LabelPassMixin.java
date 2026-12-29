package io.github.sn4rmy.lumaris.bench.mixin;

import io.github.sn4rmy.lumaris.pack.PackDefinition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "io.github.sn4rmy.lumaris.vk.PassObjects", remap = false)
public interface LabelPassMixin {
	@Accessor("def")
	PackDefinition.Pass lumaris$def();
}
