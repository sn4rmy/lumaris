package io.github.sn4rmy.lumaris.compat.sodium.mixin;

import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sodium writes the vertices of models, a chest with cracks among them, in one go: the mark of the block has to be put in there too. */
@Mixin(value = SheetedDecalTextureGenerator.class, priority = 1100)
abstract class SheetedDecalTextureGeneratorMixin {
	@SuppressWarnings({"MixinAnnotationTarget", "UnresolvedMixinReference"}) // Sodium's mixin adds the method
	@Inject(method = "sodium$push", at = @At("HEAD"), remap = false)
	private void lumaris$markAll(MemoryStack stack, long vertices, int count, VertexFormat format, CallbackInfo ci) {
		int mark = ((BlockMark.Holder) this).lumaris$mark();
		VertexFormatElement light = mark != 0 && format.contains("UV2") ? format.getElement("UV2") : null;
		if (light != null) {
			for (int i = 0; i < count; i++) {
				MemoryUtil.memPutInt(vertices + (long) i * format.getVertexSize() + light.offset(), mark);
			}
		}
	}
}
