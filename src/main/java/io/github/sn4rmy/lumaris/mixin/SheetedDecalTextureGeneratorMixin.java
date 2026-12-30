package io.github.sn4rmy.lumaris.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Puts the mark of the block under cracks into their vertices, where the light would be. */
@Mixin(SheetedDecalTextureGenerator.class)
abstract class SheetedDecalTextureGeneratorMixin implements BlockMark.Holder {
	@Unique
	private int lumaris$mark;

	@Override
	public int lumaris$mark() {
		return this.lumaris$mark;
	}

	@Override
	public void lumaris$mark(int mark) {
		this.lumaris$mark = mark;
	}

	@Inject(method = "<init>", at = @At("RETURN"))
	private void lumaris$takeMark(VertexConsumer delegate, PoseStack.Pose cameraPose, float textureScale, CallbackInfo ci) {
		this.lumaris$mark = ((BlockMark.Holder) (Object) cameraPose).lumaris$mark();
	}

	@ModifyVariable(method = "setUv2", at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private int lumaris$markLow(int u) {
		return this.lumaris$mark != 0 ? this.lumaris$mark & 0xFFFF : u;
	}

	@ModifyVariable(method = "setUv2", at = @At("HEAD"), argsOnly = true, ordinal = 1)
	private int lumaris$markHigh(int v) {
		return this.lumaris$mark != 0 ? this.lumaris$mark >>> 16 : v;
	}
}
