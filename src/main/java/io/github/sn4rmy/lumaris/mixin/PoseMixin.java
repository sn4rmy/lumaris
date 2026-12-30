package io.github.sn4rmy.lumaris.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sn4rmy.lumaris.entity.BlockMark;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Cracks keep a copy of the pose of their block, from whoever submits them: it brings the block's mark to where their vertices are made. */
@Mixin(PoseStack.Pose.class)
abstract class PoseMixin implements BlockMark.Holder {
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

	@ModifyReturnValue(method = "copy", at = @At("RETURN"))
	private PoseStack.Pose lumaris$markCopy(PoseStack.Pose copy) {
		((BlockMark.Holder) (Object) copy).lumaris$mark(BlockMark.current());
		return copy;
	}
}
