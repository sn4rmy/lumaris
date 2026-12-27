package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Banner patterns, glowing eyes, armour trims and glint lie exactly on a model, and the game draws them where the depth is the same. With a
 * pack the model's depth comes from the pack's shader, and the GPU may round the same formula differently in two shaders unless both say
 * {@code invariant}: the layer then shows in some pixels only. Lumaris's headers say it, here the game's shaders of models do too.
 */
@Mixin(GlslCompiler.class)
abstract class GlslCompilerMixin {
	@Unique
	private static final Set<String> LUMARIS$MODELS = Set.of("minecraft:core/entity", "minecraft:core/item", "minecraft:core/block", "minecraft:core/glint");

	@ModifyVariable(method = "compileToSpv", at = @At("HEAD"), argsOnly = true, name = "source")
	private String lumaris$sameDepth(String source, @Local(argsOnly = true, name = "name") String name, @Local(argsOnly = true) ShaderType type,
		@Local(argsOnly = true) DeviceInfo device) {
		if (type != ShaderType.VERTEX || !LUMARIS$MODELS.contains(name) || !device.backendName().equals("Vulkan") || source.contains("invariant")) {
			return source;
		}
		return source.replace("void main(", "invariant gl_Position; void main(");
	}
}
